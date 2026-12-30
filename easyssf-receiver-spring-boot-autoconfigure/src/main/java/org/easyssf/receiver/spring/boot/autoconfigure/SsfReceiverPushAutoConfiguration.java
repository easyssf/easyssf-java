package org.easyssf.receiver.spring.boot.autoconfigure;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.easyssf.core.SsfDeliveryMethod;
import org.easyssf.core.support.SsfUris;
import org.easyssf.receiver.metrics.SsfReceiverMetrics;
import org.easyssf.receiver.push.SsfPushHandler;
import org.easyssf.receiver.set.SsfSetProcessor;
import org.easyssf.receiver.spring.boot.SsfReceiverProperties;
import org.easyssf.receiver.spring.boot.SsfTransmitterProperties;
import org.easyssf.receiver.spring.boot.web.SsfPushEndpoint;
import org.easyssf.receiver.transmitter.SsfTransmitters;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureOrder;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyValueException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.Ordered;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.function.RequestPredicates;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * {@link AutoConfiguration Auto-configuration} for the endpoint that receives SETs
 * delivered using HTTP push (RFC 8935) in a Spring MVC application.
 */
@AutoConfiguration(after = SsfReceiverAutoConfiguration.class)
@AutoConfigureOrder(Ordered.LOWEST_PRECEDENCE)
@ConditionalOnWebApplication(type = Type.SERVLET)
@ConditionalOnClass({ DispatcherServlet.class, RouterFunction.class })
@ConditionalOnBean({ SsfSetProcessor.class, SsfTransmitters.class })
@ConditionalOnBooleanProperty(name = "easyssf.receiver.push.enabled", matchIfMissing = true)
@Conditional(SsfReceiverPushAutoConfiguration.AnyTransmitterPushesCondition.class)
public final class SsfReceiverPushAutoConfiguration {

    private static final Log logger = LogFactory.getLog(SsfReceiverPushAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean
    SsfPushHandler ssfPushHandler(SsfSetProcessor processor, SsfTransmitters transmitters,
            ObjectProvider<SsfReceiverMetrics> metrics) {
        // with one transmitter the header is checked before the SET is even parsed
        SsfPushHandler pushHandler = (transmitters.all().size() == 1)
                ? new SsfPushHandler(processor, transmitters.all().get(0).getPushAuthorizationHeader())
                : new SsfPushHandler(processor, transmitters::pushAuthorizationHeader);
        pushHandler.setMetrics(metrics.getIfAvailable(() -> SsfReceiverMetrics.NOOP));
        return pushHandler;
    }

    @Bean
    @ConditionalOnMissingBean
    SsfPushEndpoint ssfPushEndpoint(SsfPushHandler pushHandler, SsfTransmitters transmitters,
            SsfReceiverProperties properties) {
        Map<String, String> issuersByName = new LinkedHashMap<>();
        if (properties.getPush().getEndpoints().isPerTransmitter()) {
            String path = pushEndpointPath(properties);
            pushingTransmitters(properties).forEach((name, transmitter) -> {
                transmitters.get(name).ifPresent((pushing) -> issuersByName.put(name, pushing.getIssuer()));
                warnIfStreamNamesAnotherEndpoint(name, transmitter, path, properties.getPush().getEndpoints());
            });
        }
        return new SsfPushEndpoint(pushHandler, issuersByName);
    }

    @Bean
    RouterFunction<ServerResponse> ssfPushRouterFunction(SsfPushEndpoint endpoint, SsfReceiverProperties properties) {
        String path = pushEndpointPath(properties);
        SsfReceiverProperties.Push.Endpoints endpoints = properties.getPush().getEndpoints();
        RouterFunctions.Builder routes = RouterFunctions.route();
        if (endpoints.isShared()) {
            logger.info("Receiving SSF security events at " + path);
            routes.POST(path, endpoint::handle)
                .route(RequestPredicates.path(path), SsfReceiverPushAutoConfiguration::methodNotAllowed);
        }
        if (endpoints.isPerTransmitter()) {
            String transmitterPath = transmitterEndpointPath(path);
            logger.info("Receiving SSF security events at " + transmitterPath + " for the transmitters "
                    + pushingTransmitters(properties).keySet());
            routes.POST(transmitterPath, endpoint::handleForTransmitter)
                .route(RequestPredicates.path(transmitterPath), SsfReceiverPushAutoConfiguration::methodNotAllowed);
        }
        return routes.build();
    }

    private static ServerResponse methodNotAllowed(ServerRequest request) {
        return ServerResponse.status(HttpStatus.METHOD_NOT_ALLOWED).allow(HttpMethod.POST).build();
    }

    /**
     * The transmitters that deliver by PUSH, by their names.
     */
    private static Map<String, SsfTransmitterProperties> pushingTransmitters(SsfReceiverProperties properties) {
        Map<String, SsfTransmitterProperties> pushing = new LinkedHashMap<>();
        properties.getConfiguredTransmitters().forEach((name, transmitter) -> {
            if (transmitter.getDeliveryMethod() == SsfDeliveryMethod.PUSH) {
                pushing.put(name, transmitter);
            }
        });
        return pushing;
    }

    /**
     * A stream the receiver manages tells the transmitter where to push. Where only the
     * endpoints per transmitter exist, a URL that does not end with the path of the
     * transmitter is most likely the one of the shared endpoint, which answers with 404.
     * A warning and no error: a reverse proxy may map another path to this one.
     */
    private static void warnIfStreamNamesAnotherEndpoint(String name, SsfTransmitterProperties transmitter, String path,
            SsfReceiverProperties.Push.Endpoints endpoints) {
        URI deliveryEndpointUrl = transmitter.getPush().getDeliveryEndpointUrl();
        if (endpoints.isShared() || deliveryEndpointUrl == null || deliveryEndpointUrl.getPath() == null) {
            return;
        }
        String expected = path + "/" + name;
        if (!deliveryEndpointUrl.getPath().endsWith(expected)) {
            logger.warn("The push delivery endpoint URL of the SSF transmitter '" + name + "', "
                    + SsfUris.forMessage(deliveryEndpointUrl) + ", does not end with " + expected
                    + ", the path of the push endpoint of that transmitter. " + "The shared endpoint at " + path
                    + " is switched off (easyssf.receiver.push.endpoints).");
        }
    }

    /**
     * Matches when a transmitter delivers by PUSH, or none is configured (the error for
     * that is reported elsewhere).
     */
    static class AnyTransmitterPushesCondition extends SpringBootCondition {

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            SsfReceiverProperties properties = Binder.get(context.getEnvironment())
                .bind("easyssf.receiver", SsfReceiverProperties.class)
                .orElseGet(SsfReceiverProperties::new);
            Map<String, SsfTransmitterProperties> transmitters;
            try {
                transmitters = properties.getConfiguredTransmitters();
            }
            catch (IllegalStateException ex) {
                return ConditionOutcome.match("the transmitters are not configured consistently");
            }
            if (transmitters.isEmpty()) {
                return ConditionOutcome.match("no transmitter is configured");
            }
            List<String> pushing = transmitters.entrySet()
                .stream()
                .filter((entry) -> entry.getValue().getDeliveryMethod() == SsfDeliveryMethod.PUSH)
                .map(Map.Entry::getKey)
                .toList();
            return pushing.isEmpty() ? ConditionOutcome.noMatch("no transmitter delivers by push")
                    : ConditionOutcome.match("push delivery from " + pushing);
        }

    }

    static String pushEndpointPath(SsfReceiverProperties properties) {
        String path = properties.getPush().getEndpointPath();
        if (!StringUtils.hasText(path) || !path.startsWith("/")) {
            throw new InvalidConfigurationPropertyValueException("easyssf.receiver.push.endpoint-path", path,
                    "The path of the push endpoint must start with '/'");
        }
        // the paths of the endpoints per transmitter are derived from it
        return (path.length() > 1 && path.endsWith("/")) ? path.substring(0, path.length() - 1) : path;
    }

    /**
     * @return the path pattern of the push endpoints per transmitter: the path of the
     * shared endpoint followed by the name of the transmitter
     */
    static String transmitterEndpointPath(String pushEndpointPath) {
        return ("/".equals(pushEndpointPath) ? "" : pushEndpointPath) + "/{" + SsfPushEndpoint.TRANSMITTER_NAME + "}";
    }

}
