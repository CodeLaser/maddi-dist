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

package io.codelaser.maddi.ide.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import javax.tools.ToolProvider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * M2 end-to-end (plugin ↔ daemon): launch the real daemon, send an {@code analyzeProject} for a small
 * on-disk {@code @Container} violation, and map the JSON {@code result} back into the plugin's DTOs —
 * exactly the round-trip {@code MaddiAnalysisService} performs, but without a live IDE {@code Project}.
 * The e2immu annotations come from the daemon distribution's own {@code lib/} (its "hot class files").
 */
public class DaemonAnalyzeRoundTripTest {

    /** Two modules, as the plugins send them, below a directory with a space and a # in its name. */
    @Test
    public void modulesBelowAnAwkwardPath(@TempDir Path tempDir) throws Exception {
        Path installDir = Path.of(System.getProperty("maddi.daemon.install"));
        String jdkHome = System.getProperty("maddi.test.jdkHome", System.getProperty("java.home"));
        Path projectDir = Files.createDirectories(tempDir.toRealPath().resolve("C# demo"));
        Path a = Files.createDirectories(projectDir.resolve("a/src/a")).resolve("A.java");
        Path b = Files.createDirectories(projectDir.resolve("b/src/b")).resolve("B.java");
        Files.writeString(a, "package a; public record A(int value) { }");
        Files.writeString(b, "package b; public class B { private final a.A a = new a.A(3); int get() { return a.value(); } }");
        // b reads a through its class files, as the IDE's compiler leaves them
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "--release", "21", "-d", projectDir.resolve("a/bin").toString(), a.toString()));

        AnalysisModel.AnalyzeConfig config = new AnalysisModel.AnalyzeConfig(projectDir.toString(), jdkHome, "UTF-8",
                List.of("java.base"), List.of(), List.of(), List.of(), false, false, List.of(
                module(projectDir, "a", List.of()), module(projectDir, "b", List.of("a"))), null, null);
        try (DaemonLauncher.Handle handle = new DaemonLauncher().launch(installDir, Path.of(jdkHome), List.of(), 30_000,
                tempDir.resolve("daemon.log"));
             DaemonClient client = new DaemonClient(handle.port(), 120_000)) {
            client.handshake(MaddiDaemonProcess.PROTOCOL_VERSION);
            JsonNode node = client.analyze("req-1", config, frame -> { });
            assertEquals("result", node.path("type").asText(), node.toString());
            AnalysisModel.Result result = client.objectMapper().treeToValue(node, AnalysisModel.Result.class);
            assertEquals(0, result.parseErrorCount(), "unexpected parse errors");
            // the editor finds the annotations by this path
            assertEquals(List.of(a.toString().replace('\\', '/'), b.toString().replace('\\', '/')),
                    result.elementAnnotations().stream().map(e -> SourcePath.of(e.uri())).distinct().sorted().toList());
            client.shutdown();
        }
    }

    private static AnalysisModel.ModuleSourceSet module(Path projectDir, String name, List<String> dependencies) {
        Path module = projectDir.resolve(name);
        return new AnalysisModel.ModuleSourceSet(name, List.of(module.resolve("src").toString()),
                module.resolve("bin").toString(), false, 21, dependencies, List.of());
    }

    @Test
    public void analyzeContainerViolationOverSocket(@TempDir Path projectDir) throws Exception {
        String install = System.getProperty("maddi.daemon.install");
        assertTrue(install != null && !install.isBlank(), "maddi.daemon.install must be set by the test task");
        Path installDir = Path.of(install);
        // A JDK 25+ home for the daemon to run on and to read java.base from (the test JVM itself is JBR 21).
        String jdkHome = System.getProperty("maddi.test.jdkHome", System.getProperty("java.home"));

        Path pkg = Files.createDirectories(projectDir.resolve("src/x"));
        Files.writeString(pkg.resolve("Example.java"), """
                package x;
                import io.codelaser.maddi.annotation.Container;

                class Mutable {
                    private int value;
                    void set(int v) { this.value = v; }
                    int get() { return value; }
                }

                @Container
                interface HasAdd {
                    void add(Mutable m);
                }

                class BadImpl implements HasAdd {
                    @Override
                    public void add(Mutable m) { m.set(3); } // violates @Container
                }

                // a list every caller hands over to a public constructor: @Owned only when closedWorld crosses the wire
                class Palette {
                    private final java.util.List<String> colors;
                    public Palette(java.util.List<String> colors) { this.colors = colors; }
                    static Palette of(String s) {
                        java.util.List<String> list = new java.util.ArrayList<>();
                        list.add(s);
                        return new Palette(list);
                    }
                    String color(int i) { return colors.get(i); }
                }

                // one modifying slot short of @Container: only reported when warnNearMisses crosses the wire
                class Surface {
                    public int read0(StringBuilder sb) { return sb.length(); }
                    public int read1(StringBuilder sb) { return sb.length(); }
                    public int read2(StringBuilder sb) { return sb.length(); }
                    public int read3(StringBuilder sb) { return sb.length(); }
                    public int read4(StringBuilder sb) { return sb.length(); }
                    public int read5(StringBuilder sb) { return sb.length(); }
                    public int read6(StringBuilder sb) { return sb.length(); }
                    public void bang(StringBuilder sb) { sb.append('!'); }
                }
                """);

        AnalysisModel.AnalyzeConfig config = new AnalysisModel.AnalyzeConfig(
                projectDir.toAbsolutePath().toString(),
                jdkHome,
                "UTF-8",
                List.of("java.base"),
                List.of(new AnalysisModel.SourceRoot("main", "src", false)),
                List.of(), // no user classpath: the e2immu annotations come from the daemon's own classpath
                List.of(),
                false,
                true) // warnNearMisses: the client and daemon declare AnalyzeConfig separately, matched only
                       // by field name over JSON, so a skew here would silently drop the flag
                .withClosedWorld(true); // the same for the ownership pass's closed world

        DaemonLauncher launcher = new DaemonLauncher();
        Path logFile = projectDir.resolve("daemon.log");
        try (DaemonLauncher.Handle handle = launcher.launch(installDir, Path.of(jdkHome), List.of(), 30_000, logFile);
             DaemonClient client = new DaemonClient(handle.port(), 120_000)) {

            assertEquals("handshakeAck", client.handshake(MaddiDaemonProcess.PROTOCOL_VERSION).path("type").asText());

            // partialResult frames are non-terminal, so they reach the client through this consumer, exactly
            // as an IDE sees them
            List<AnalysisModel.PartialResult> streamed = new ArrayList<>();
            JsonNode resultNode = client.analyze("req-1", config, frame -> {
                if (AnalysisModel.PARTIAL_RESULT.equals(frame.path("type").asText())) {
                    try {
                        streamed.add(client.objectMapper().treeToValue(frame, AnalysisModel.PartialResult.class));
                    } catch (Exception e) {
                        throw new AssertionError("a streamed frame did not map onto PartialResult: " + frame, e);
                    }
                } else {
                    System.out.println("status: " + frame.path("phase").asText());
                }
            });
            assertEquals("result", resultNode.path("type").asText(),
                    "expected a result, got: " + resultNode);

            AnalysisModel.Result result = client.objectMapper().treeToValue(resultNode, AnalysisModel.Result.class);
            assertEquals(0, result.parseErrorCount(), "unexpected parse errors");

            AnalysisModel.Finding violation = result.findings().stream()
                    .filter(f -> "contract-violation".equals(f.category()))
                    .findFirst().orElse(null);
            assertNotNull(violation, "expected a contract-violation over the wire");
            assertEquals("ERROR", violation.severity());
            assertNotNull(violation.uri());
            assertNotNull(violation.beginLine());
            assertFalse(violation.causes() == null || violation.causes().isEmpty(), "expected a why-chain");

            // proves closedWorld survived the JSON hop: only in a closed world is the constructor's list owned
            assertTrue(result.elementAnnotations().stream()
                            .filter(e -> e.fqn() != null && e.fqn().endsWith("Palette.colors"))
                            .flatMap(e -> e.annotations().stream())
                            .anyMatch(a -> a.text().startsWith("@Owned")),
                    "expected @Owned on Palette.colors: the closedWorld flag must cross the wire");

            // proves warnNearMisses survived the JSON hop into the daemon's analyzer configuration
            AnalysisModel.Finding nearMiss = result.findings().stream()
                    .filter(f -> "near-miss-container".equals(f.category()))
                    .findFirst().orElse(null);
            assertNotNull(nearMiss, "expected a near-miss-container: the warnNearMisses flag must cross the wire");
            assertEquals("WARN", nearMiss.severity());

            // values were streamed while the run was in progress, and merging them gives a view the IDE could
            // have shown before the terminal frame arrived
            assertFalse(streamed.isEmpty(), "expected partialResult frames over the socket");
            AnalysisModel.Result progressive = null;
            for (AnalysisModel.PartialResult partial : streamed) {
                progressive = AnalysisModel.merge(progressive, partial);
            }
            assertNotNull(progressive);
            assertFalse(progressive.elementAnnotations().isEmpty(),
                    "the streamed frames should have carried annotations to display");

            boolean containerShown = result.elementAnnotations().stream()
                    .flatMap(e -> e.displayAnnotations().stream())
                    .anyMatch(a -> a.contains("@Container"));
            assertTrue(containerShown, "expected a @Container element annotation");

            client.shutdown();
        }

        // the daemon's stdout/stderr was teed to the log file
        assertTrue(Files.exists(logFile) && Files.size(logFile) > 0, "daemon log file should be written");
    }
}
