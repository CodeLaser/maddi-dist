/*
 * maddi: a modification analyzer for duplication detection and immutability.
 * Copyright 2020-2026, CodeLaser BV, https://github.com/CodeLaser/maddi
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.codelaser.maddi.ide.daemon;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Not a test: writes the raw verdicts of the daemon's analysis over a demo project's sources, one line per
 * element, to {@code DEMO_OUT}. The demos' {@code EXPECTED-HINTS.md} is made from it.
 * <pre>
 * DEMO_DIR=&lt;dir with src/main/java or src/main/kotlin&gt; DEMO_OUT=&lt;file&gt; \
 *     ./gradlew :maddi-ide-daemon:test --tests '*GenerateExpectedHints*' --rerun
 * </pre>
 * Runs only when {@code DEMO_DIR} is set (an environment variable: the test JVM inherits it).
 */
@EnabledIfEnvironmentVariable(named = "DEMO_DIR", matches = ".+")
public class GenerateExpectedHints {

    @Test
    public void generate() throws Exception {
        Path demo = Path.of(System.getenv("DEMO_DIR")).toAbsolutePath();
        Path out = Path.of(System.getenv("DEMO_OUT"));
        Path java = demo.resolve("src/main/java");
        Path kotlin = demo.resolve("src/main/kotlin");
        boolean isKotlin = Files.isDirectory(kotlin);
        String annotations = jarOf("io.codelaser.maddi.annotation.Immutable");
        List<String> classPath = isKotlin ? List.of(annotations, jarOf("kotlin.Unit")) : List.of(annotations);
        DaemonProtocol.ModuleSourceSet set = new DaemonProtocol.ModuleSourceSet("main",
                List.of((isKotlin ? kotlin : java).toString()), null, false, 0, List.of(), classPath);
        DaemonProtocol.AnalyzeConfig config = new DaemonProtocol.AnalyzeConfig(demo.toString(),
                System.getProperty("java.home"), "UTF-8", List.of("java.base"), List.of(), List.of(), List.of(),
                false, false, List.of(set), null, null);
        DaemonProtocol.Result result = new WarmAnalysisService()
                .analyze(new DaemonProtocol.AnalyzeProject("demo", config), status -> { });
        String lines = result.elementAnnotations().stream()
                .filter(e -> !e.annotations().isEmpty())
                .map(e -> e.kind() + "\t" + e.fqn() + "\t" + e.owner() + "\t" + e.signature() + "\t" + e.beginLine()
                          + "\t" + e.annotations().stream()
                                  .map(a -> a.text() + (a.contextDefault() ? " [hidden]" : ""))
                                  .collect(Collectors.joining(", ")))
                .collect(Collectors.joining("\n", "", "\n"));
        String findings = result.findings().stream()
                .map(f -> "FINDING\t" + f.uri() + "\t" + f.beginLine() + "\t" + f.category() + "\t" + f.message())
                .collect(Collectors.joining("\n", "", result.findings().isEmpty() ? "" : "\n"));
        Files.writeString(out, "outcome\t" + result.outcome() + "\tparseErrors\t" + result.parseErrorCount()
                                + "\tproblems\t" + result.initializationProblems() + "\n" + lines + findings);
    }

    private static String jarOf(String className) throws Exception {
        return Path.of(Class.forName(className).getProtectionDomain().getCodeSource().getLocation().toURI())
                .toString();
    }
}
