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

package io.codelaser.maddi.mcp;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.codelaser.maddi.project.config.CaptureSpec;
import io.codelaser.maddi.project.config.ProjectConfigurator;

/*
 A captured build that fails after compiling part of the project, as openmrs' does (CodeLaser/maddi-dist#13): the
 first time, what it compiled is configured and analysed, and every run says what is missing; made again after a change
 to the build, it is refused. The build is a script, build.sh, which is its own build file.
 */
public class PartlyFailedBuildTest {
    private static final String FAILURE = "[ERROR] Failed to execute goal g:a:1:unpack (unpack) on project web: no";

    private static MaddiService.DaemonSettings settings(Path dir) {
        String install = System.getProperty("maddi.daemon.install");
        assertTrue(install != null && !install.isBlank(), "maddi.daemon.install must be set by the test task");
        Path jdk = Path.of(System.getProperty("maddi.test.jdkHome", System.getProperty("java.home")));
        return new MaddiService.DaemonSettings(Path.of(install), jdk, 0, dir.resolve("daemon.log"));
    }

    private static Path project(Path dir) throws Exception {
        Path root = Files.createDirectories(dir.resolve("p"));
        Path x = Files.createDirectories(root.resolve("src/main/java/x"));
        Files.writeString(x.resolve("A.java"), "package x; public class A { int i; void inc() { i++; } }\n");
        return root;
    }

    /* it "compiles" x.A by printing the javac line, then runs the rest */
    private static void build(Path root, String rest) throws Exception {
        Files.writeString(root.resolve("build.sh"), "echo 'javac -d " + root.resolve("build/classes/java/main") + " "
                                                    + root.resolve("src/main/java/x/A.java") + "'\n" + rest + "\n");
    }

    private static final String FAILS = "echo '[INFO] Reactor Summary for p 1:'\necho '[INFO] web ..... FAILURE [ 1 s]'\n"
                                        + "echo '[INFO] performance ..... SKIPPED'\necho '" + FAILURE + "'\nexit 1";

    private static ProjectConfigurator.Way capture(Path root) {
        return new ProjectConfigurator.FromCapture(CaptureSpec.compileLog(root, List.of("sh", "build.sh"), null, null,
                List.of("build.sh")));
    }

    private static AnalysisRun run(MaddiService service, boolean configureOnly) throws Exception {
        return service.await(service.analyze("p", List.of(), List.of(), false, configureOnly).id(), 300, null);
    }

    private static void assertPartial(Map<String, Object> described) {
        Map<?, ?> failure = (Map<?, ?>) described.get("buildFailure");
        assertNotNull(failure, described::toString);
        assertEquals(1, failure.get("exitCode"));
        assertEquals(List.of("web: " + FAILURE.substring("[ERROR] ".length())), failure.get("failedModules"));
        assertEquals(List.of("performance"), failure.get("skippedModules"));
        assertTrue(failure.get("buildLog").toString().endsWith("build.log"), failure::toString);
    }

    @Test
    public void acceptedFirstRefusedLater(@TempDir Path dir) throws Exception {
        Path root = project(dir);
        build(root, FAILS);
        Path store = dir.resolve("store");
        Path stored;
        String before;
        try (MaddiService service = new MaddiService(settings(dir), store)) {
            service.configure("p", capture(root), null);
            AnalysisRun first = run(service, false);
            assertEquals(AnalysisRun.State.FINISHED, first.state(), () -> first.describe().toString());
            assertEquals("made, for the first time", first.describe().get("configuration"));
            assertPartial(first.describe());
            assertTrue(first.result().elementAnnotations().stream().anyMatch(e -> "x.A.inc()".equals(e.fqn())));
            stored = Path.of(service.projects().getFirst().get("from").toString());
            before = Files.readString(stored);
        }

        // after a restart, in a session that did not see the first run: still said, by the project and by each run
        try (MaddiService service = new MaddiService(settings(dir), store)) {
            assertPartial(service.projects().getFirst());
            assertPartial(service.resultsOf("p").describe());
            AnalysisRun next = run(service, true);
            assertEquals("stored, build files unchanged", next.describe().get("configuration"));
            assertPartial(next.describe());

            // the build changed, and still fails: refused, as it might replace a complete configuration
            build(root, "# a change\n" + FAILS);
            for (int i = 0; i < 2; i++) {
                AnalysisRun refused = run(service, true);
                assertEquals(AnalysisRun.State.FAILED, refused.state(), () -> refused.describe().toString());
                String error = refused.describe().get("error").toString();
                assertTrue(error.contains("exit 1") && error.contains("configure_project again"), error);
                assertEquals(before, Files.readString(stored));
            }
            assertPartial(service.projects().getFirst());

            // the build passes: complete
            build(root, "exit 0");
            AnalysisRun passed = run(service, true);
            assertEquals(AnalysisRun.State.FINISHED, passed.state(), () -> passed.describe().toString());
            assertNull(passed.describe().get("buildFailure"));
            assertNull(service.projects().getFirst().get("buildFailure"));
        }
    }

    /* configure asks for a new configuration: the file an earlier one left does not make a failed build refused */
    @Test
    public void configuredAgain(@TempDir Path dir) throws Exception {
        Path root = project(dir);
        build(root, "exit 0");
        try (MaddiService service = new MaddiService(settings(dir), dir.resolve("store"))) {
            service.configure("p", capture(root), null);
            AnalysisRun complete = run(service, true);
            assertEquals(AnalysisRun.State.FINISHED, complete.state(), () -> complete.describe().toString());
            assertNull(complete.describe().get("buildFailure"));

            build(root, FAILS);
            assertEquals(AnalysisRun.State.FAILED, run(service, true).state());
            service.configure("p", capture(root), null);
            AnalysisRun partial = run(service, true);
            assertEquals(AnalysisRun.State.FINISHED, partial.state(), () -> partial.describe().toString());
            assertPartial(partial.describe());
        }
    }

    /* nothing compiled: there is no part to configure */
    @Test
    public void compiledNothing(@TempDir Path dir) throws Exception {
        Path root = project(dir);
        Files.writeString(root.resolve("build.sh"), "echo '" + FAILURE + "'\nexit 1\n");
        try (MaddiService service = new MaddiService(settings(dir), dir.resolve("store"))) {
            service.configure("p", capture(root), null);
            AnalysisRun failed = run(service, true);
            assertEquals(AnalysisRun.State.FAILED, failed.state());
            assertTrue(failed.describe().get("error").toString().contains("exit 1"), failed.describe()::toString);
        }
    }
}
