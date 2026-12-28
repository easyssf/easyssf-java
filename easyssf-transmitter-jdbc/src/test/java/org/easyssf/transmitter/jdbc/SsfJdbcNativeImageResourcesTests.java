package org.easyssf.transmitter.jdbc;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The SQL scripts of the module are read as resources, which a GraalVM native image has
 * only if it is told: the resource configuration of the module names them all.
 */
class SsfJdbcNativeImageResourcesTests {

    private static final String PACKAGE = "org/easyssf/transmitter/jdbc/";

    @Test
    void everyScriptIsAResourceOfANativeImage() throws IOException, URISyntaxException {
        List<Pattern> included = new ArrayList<>();
        try (InputStream config = JdbcSsfTransmitterSchema.class
            .getResourceAsStream("/META-INF/native-image/org.easyssf/easyssf-transmitter-jdbc/resource-config.json")) {
            assertThat(config).as("resource-config.json").isNotNull();
            String json = new String(config.readAllBytes(), StandardCharsets.UTF_8);
            Matcher pattern = Pattern.compile("\"pattern\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
            while (pattern.find()) {
                // a JSON string: the backslash of the pattern is written twice
                included.add(Pattern.compile(pattern.group(1).replace("\\\\", "\\")));
            }
        }
        assertThat(included).isNotEmpty();

        Path scripts = Path.of(JdbcSsfTransmitterSchema.class.getResource("schema.sql").toURI()).getParent();
        List<String> names;
        try (Stream<Path> files = Files.walk(scripts)) {
            names = files.filter((file) -> file.toString().endsWith(".sql"))
                .map((file) -> PACKAGE + scripts.relativize(file).toString().replace('\\', '/'))
                .toList();
        }
        assertThat(names).hasSizeGreaterThan(1);
        assertThat(names)
            .allSatisfy((name) -> assertThat(included).as(name).anyMatch((pattern) -> pattern.matcher(name).matches()));
        // and nothing else of the module
        assertThat(included)
            .noneMatch((pattern) -> pattern.matcher(PACKAGE + "JdbcSsfTransmitterSchema.class").matches());
    }

}
