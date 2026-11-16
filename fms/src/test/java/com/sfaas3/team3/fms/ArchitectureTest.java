package com.sfaas3.team3.fms;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * 핵심 규칙(T3-10 §3): 도메인은 Spring·MQTT 클라이언트 없이 테스트되는 순수 Java 여야 한다.
 * 소스 import 를 검사한다(`mqtt/adapter` 와 `FmsApplication` 은 예외).
 */
class ArchitectureTest {
    private static final Path ROOT = Path.of("src", "main", "java", "com", "sfaas3", "team3", "fms");
    private static final List<String> FORBIDDEN = List.of("org.springframework", "org.eclipse.paho", "io.moquette");

    private static List<Path> pureSources() throws IOException {
        try (Stream<Path> s = Files.walk(ROOT)) {
            return s.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !p.toString().replace('\\', '/').contains("/mqtt/adapter/"))
                    .filter(p -> !p.getFileName().toString().equals("FmsApplication.java"))
                    .toList();
        }
    }

    @Test
    void domainAndMqttHandlerDoNotDependOnSpringOrMqttClients() throws IOException {
        List<String> violations = new ArrayList<>();
        List<Path> sources = pureSources();
        assertTrue(sources.size() > 20, "검사 대상이 비어 있다: " + sources.size());
        for (Path p : sources) {
            for (String line : Files.readAllLines(p, StandardCharsets.UTF_8)) {
                if (line.startsWith("import ") && FORBIDDEN.stream().anyMatch(line::contains)) {
                    violations.add(p.getFileName() + ": " + line);
                }
            }
        }
        assertEquals(List.of(), violations);
    }

    @Test
    void everyFeaturePackageNamedInThePlanExists() {
        for (String feature : List.of("masterdata", "route", "cell", "task", "fleet", "dispatch", "mqtt")) {
            assertTrue(Files.isDirectory(ROOT.resolve(feature)), feature + " 패키지가 없다");
        }
    }

    @Test
    void domainPackagesDoNotDependOnEachOtherInTheWrongDirection() throws IOException {
        // masterdata·route·cell 은 task/fleet/dispatch/mqtt 를 몰라야 한다(아래 계층)
        for (String low : List.of("masterdata", "route", "cell")) {
            try (Stream<Path> s = Files.walk(ROOT.resolve(low))) {
                for (Path p : s.filter(x -> x.toString().endsWith(".java")).toList()) {
                    for (String line : Files.readAllLines(p, StandardCharsets.UTF_8)) {
                        assertFalse(line.startsWith("import com.sfaas3.team3.fms.task")
                                || line.startsWith("import com.sfaas3.team3.fms.fleet")
                                || line.startsWith("import com.sfaas3.team3.fms.dispatch")
                                || line.startsWith("import com.sfaas3.team3.fms.mqtt"), p + ": " + line);
                    }
                }
            }
        }
    }
}
