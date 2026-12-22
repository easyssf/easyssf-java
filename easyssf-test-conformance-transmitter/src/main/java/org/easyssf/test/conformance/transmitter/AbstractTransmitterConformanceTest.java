package org.easyssf.test.conformance.transmitter;

import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.easyssf.test.conformance.ConformanceApiClient.Plan;
import org.easyssf.test.conformance.ConformanceApiClient.PlanModule;
import org.easyssf.test.conformance.ConformanceModuleResult;
import org.easyssf.test.conformance.ConformanceSettings;
import org.easyssf.test.conformance.ConformanceSuite;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.fail;

/**
 * Runs a {@link TransmitterConformancePlan plan} of the OpenID conformance suite against
 * a transmitter under test: the suite, which Testcontainers starts, plays the receiver,
 * and every module of the plan is one test.
 *
 * <p>
 * The test class of a transmitter extends it and serves the transmitter over https on
 * {@link #transmitterPort()}, where the suite reaches it under
 * {@link ConformanceSuite#systemUnderTestHost()}; the suite accepts any certificate. The
 * transmitter authenticates the suite by the {@link #accessToken() access token} it is
 * given ({@code ssf_auth_mode=static}) and, for push delivery, trusts
 * {@link ConformanceSuite#sslContext()}.
 *
 * <p>
 * The module {@value #CAEP_INTEROP_MODULE} asks for a verification event and then waits
 * for somebody to trigger CAEP events at the transmitter; the suite calls nothing for
 * that. The transmitter under test has to send them by itself, for example when the
 * verification request arrives: one of each of session-revoked, credential-change and
 * device-compliance-change its streams deliver, with a subject in {@code email} or
 * {@code iss_sub} format and a {@code reason_admin}.
 */
@Tag("conformance")
@TestInstance(Lifecycle.PER_CLASS)
public abstract class AbstractTransmitterConformanceTest {

    /**
     * The module of the CAEP Interoperability Profile that waits for events somebody
     * triggers at the transmitter.
     */
    public static final String CAEP_INTEROP_MODULE = "openid-ssf-transmitter-stream-caep-interop";

    /**
     * The module that asks for a second stream: a transmitter that answers 409, as it has
     * one stream per receiver, makes the suite end it as skipped.
     */
    public static final String POLL_ENDPOINT_PER_STREAM_MODULE = "openid-ssf-transmitter-poll-endpoint-url-unique-per-stream";

    private static final Logger logger = LoggerFactory.getLogger(AbstractTransmitterConformanceTest.class);

    private static final Duration MODULE_TIMEOUT = Duration.ofMinutes(8);

    private volatile ConformanceSuite suite;

    private volatile Plan plan;

    /**
     * @return the plan to run
     */
    protected abstract TransmitterConformancePlan plan();

    /**
     * @return the issuer of the transmitter under test as the suite reaches it, an https
     * URL with the host {@link ConformanceSuite#systemUnderTestHost()} and the port
     * {@link #transmitterPort()}; asked once, before the plan is created
     */
    protected abstract String issuer(ConformanceSuite suite);

    /**
     * @return the bearer token the suite authenticates with at the transmitter
     */
    protected abstract String accessToken();

    /**
     * Called before every module: the place to give the transmitter under test a state
     * without streams, so that what one module leaves behind does not reach the next.
     */
    protected void beforeModule(ConformanceSuite suite, PlanModule module) {
    }

    /**
     * @return what the module may end with; {@code PASSED} by default
     */
    protected Set<String> acceptedResults(PlanModule module) {
        return Set.of("PASSED");
    }

    /**
     * @return the port the transmitter under test listens on
     */
    public static int transmitterPort() {
        return ConformanceSettings.systemUnderTestPort();
    }

    @BeforeAll
    void createPlan() {
        createdPlan();
    }

    /**
     * The plan in the suite, created on first use by whichever instance of the test class
     * asks for it: a framework may run the lifecycle methods on another instance than the
     * one JUnit holds.
     */
    private synchronized Plan createdPlan() {
        if (this.plan == null) {
            this.suite = ConformanceSuite.instance();
            this.plan = this.suite.client().createPlan(plan().planName(), plan().variant(), suiteConfig());
            logger.info("Created plan {} {} with {} modules: {}", plan().planName(), plan().variant(),
                    this.plan.modules().size(), this.plan.url());
        }
        return this.plan;
    }

    Stream<PlanModule> modules() {
        return createdPlan().modules().stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("modules")
    void conformance(PlanModule module) {
        Plan plan = createdPlan();
        beforeModule(this.suite, module);
        String moduleId = this.suite.client().startModule(plan, module);
        logger.info("Module {} {} runs: {}", module, moduleId,
                this.suite.baseUri().resolve("/log-detail.html?log=" + moduleId));
        ConformanceModuleResult result = this.suite.client().awaitResult(plan, module, moduleId, MODULE_TIMEOUT);
        logger.info("Module {} ended with {} {}", module.name(), result.status(), result.result());
        if (acceptedResults(module).stream().noneMatch(result::finishedWith)) {
            logger.error("Full log of the failed module {}:\n{}", module, result.logs().toPrettyString());
            fail(result.summary());
        }
    }

    private JsonNode suiteConfig() {
        String alias = "easyssf-transmitter-" + plan().name().toLowerCase(Locale.ROOT).replace('_', '-');
        return JsonMapper.builder()
            .build()
            .valueToTree(Map.of("alias", alias, "description",
                    "transmitter under test: " + plan().planName() + ", " + plan().deliveryMethod() + " delivery",
                    "ssf", Map.of("transmitter", Map.of("issuer", issuer(this.suite), "access_token", accessToken()))));
    }

}
