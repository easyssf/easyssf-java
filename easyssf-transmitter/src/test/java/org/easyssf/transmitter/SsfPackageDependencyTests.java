package org.easyssf.transmitter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The packages of the transmitter depend on each other in one direction only. The root
 * package builds a transmitter out of all the others, so none of them may reach back for
 * it but the ones that work with whole transmitters, {@code registry} and {@code http}.
 */
class SsfPackageDependencyTests {

    private static final String ROOT = "org.easyssf.transmitter";

    private static final Pattern PACKAGE = Pattern.compile("(?m)^package ([\\w.]+);");

    private static final Pattern IMPORT = Pattern
        .compile("(?m)^import (?:static )?(" + Pattern.quote(ROOT) + "(?:\\.[a-z]+)*)\\.[A-Z]");

    private static Map<String, Set<String>> dependencies() throws IOException {
        Map<String, Set<String>> dependencies = new TreeMap<>();
        try (Stream<Path> sources = Files.walk(Path.of("src/main/java"))) {
            for (Path source : sources.filter((path) -> path.toString().endsWith(".java")).toList()) {
                String text = Files.readString(source);
                Matcher declared = PACKAGE.matcher(text);
                if (!declared.find() || !declared.group(1).startsWith(ROOT)) {
                    continue;
                }
                Set<String> used = dependencies.computeIfAbsent(declared.group(1), (name) -> new TreeSet<>());
                Matcher imported = IMPORT.matcher(text);
                while (imported.find()) {
                    if (!imported.group(1).equals(declared.group(1))) {
                        used.add(imported.group(1));
                    }
                }
            }
        }
        return dependencies;
    }

    @Test
    void packagesDoNotDependOnEachOtherInACircle() throws IOException {
        Map<String, Set<String>> dependencies = dependencies();
        assertThat(dependencies).containsKeys(ROOT, ROOT + ".stream", ROOT + ".outbox");
        List<String> circles = new ArrayList<>();
        for (String start : dependencies.keySet()) {
            search(start, start, dependencies, new ArrayDeque<>(List.of(start)), new TreeSet<>(), circles);
        }
        assertThat(circles).isEmpty();
    }

    private static void search(String start, String current, Map<String, Set<String>> dependencies, Deque<String> path,
            Set<String> seen, List<String> circles) {
        for (String next : dependencies.getOrDefault(current, Set.of())) {
            if (next.equals(start)) {
                circles.add(String.join(" -> ", path) + " -> " + start);
            }
            else if (seen.add(next)) {
                path.addLast(next);
                search(start, next, dependencies, path, seen, circles);
                path.removeLast();
            }
        }
    }

    @Test
    void onlyWhatWorksWithWholeTransmittersUsesTheRootPackage() throws IOException {
        Map<String, Set<String>> dependencies = dependencies();
        List<String> users = dependencies.entrySet()
            .stream()
            .filter((entry) -> entry.getValue().contains(ROOT))
            .map(Map.Entry::getKey)
            .toList();
        assertThat(users).containsExactlyInAnyOrder(ROOT + ".http", ROOT + ".registry");
    }

}
