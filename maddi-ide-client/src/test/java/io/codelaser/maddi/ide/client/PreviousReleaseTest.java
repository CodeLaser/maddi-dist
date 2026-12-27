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

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;

/*
 A plugin and a daemon of different releases, which a daemon downloaded apart from the plugin makes ordinary
 (CodeLaser/maddi-dist#8). They accept each other when they speak the same protocol version, so within one version each
 must really understand the other. The earlier release comes from GitHub, as its MCP server: that zip holds both its
 daemon and its client. When the protocol version goes up, EARLIER becomes the first release of the new version, and
 this test has nothing to compare until the next.
 */
@Tag("slow")
public class PreviousReleaseTest {
    private static final String EARLIER = "0.9.7"; // the first whose daemon the launcher can start

    private static Path release; // unpacked: daemon/ and lib/

    @BeforeAll
    public static void download() throws IOException {
        Path releases = Files.createDirectories(Path.of("build", "releases").toAbsolutePath());
        release = releases.resolve("maddi-mcp-" + EARLIER);
        if (Files.isDirectory(release)) return;
        URI uri = ReleaseZip.uri("maddi-mcp", EARLIER);
        Path zip = releases.resolve("maddi-mcp-" + EARLIER + ".zip");
        String expected;
        try (InputStream in = uri.toURL().openStream()) {
            expected = ReleaseZip.publishedChecksum(EARLIER, uri, "MCP server");
            Files.copy(in, zip, StandardCopyOption.REPLACE_EXISTING);
        } catch (java.net.UnknownHostException | java.net.ConnectException e) {
            Assumptions.abort("no network, so no " + uri + ": " + e);
            return;
        }
        assertEquals(expected, ReleaseZip.sha256Of(zip));
        Path staging = Files.createTempDirectory(releases, "unpack-");
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip))) {
            for (ZipEntry entry; (entry = in.getNextEntry()) != null; ) {
                Path file = staging.resolve(entry.getName()).normalize();
                if (entry.isDirectory() || !file.startsWith(staging)) continue;
                Files.createDirectories(file.getParent());
                Files.copy(in, file);
            }
        }
        Files.move(staging.resolve("maddi-mcp-" + EARLIER), release);
        Files.delete(staging);
    }

    private static Path jdk() {
        return Path.of(System.getProperty("maddi.test.jdkHome"));
    }

    private static Map<String, Object> project(Path dir) throws IOException {
        Files.createDirectories(dir.resolve("src/x"));
        Files.writeString(dir.resolve("src/x/Counter.java"),
                "package x; public class Counter { private int n; public void inc() { n++; } public int get() { return n; } }\n");
        return Map.of("workingDirectory", dir.toString(), "sdkHome", jdk().toString(), "sourceEncoding", "UTF-8",
                "jmods", List.of("java.base"), "sources", List.of(Map.of("name", "main", "path", "src", "test", false)),
                "classpath", List.of(), "restrictToPackages", List.of());
    }

    private static void assertCounter(AnalysisModel.Result result) {
        assertEquals(0, result.parseErrorCount());
        assertTrue(result.elementAnnotations().stream().anyMatch(e -> "x.Counter.inc()".equals(e.fqn())
                && e.displayAnnotations().contains("@Modified")), () -> result.elementAnnotations().toString());
    }

    @Test
    public void thisClientWithTheEarlierDaemon(@TempDir Path tmp) throws Exception {
        assertTrue(DaemonInstaller.holdsDaemon(release.resolve("daemon")));
        try (MaddiDaemonProcess daemon = new MaddiDaemonProcess()) {
            daemon.ensureStarted(release.resolve("daemon"), jdk(), 0, null, List.of(), tmp.resolve("daemon.log"));
            List<AnalysisModel.PartialResult> streamed = new ArrayList<>();
            JsonNode end = daemon.analyze("r", project(tmp), frame -> {
                if (!AnalysisModel.PARTIAL_RESULT.equals(frame.path("type").asText())) return;
                streamed.add(daemon.client().objectMapper().convertValue(frame, AnalysisModel.PartialResult.class));
            });
            assertEquals("result", end.path("type").asText(), end::toString);
            assertCounter(daemon.client().objectMapper().treeToValue(end, AnalysisModel.Result.class));
            assertFalse(streamed.isEmpty());
        }
    }

    /* the earlier client in a class loader of its own, on the jars it was released with */
    @Test
    public void theEarlierClientWithThisDaemon(@TempDir Path tmp) throws Exception {
        List<URL> jars = new ArrayList<>();
        try (Stream<Path> lib = Files.list(release.resolve("lib"))) {
            for (Path jar : lib.filter(p -> p.toString().endsWith(".jar")).toList()) jars.add(jar.toUri().toURL());
        }
        try (URLClassLoader loader = new URLClassLoader(jars.toArray(URL[]::new), ClassLoader.getPlatformClassLoader())) {
            Class<?> type = loader.loadClass(MaddiDaemonProcess.class.getName());
            assertNotSame(MaddiDaemonProcess.class, type);
            try (AutoCloseable daemon = (AutoCloseable) type.getConstructor().newInstance()) {
                type.getMethod("ensureStarted", Path.class, Path.class, int.class, Path.class, List.class, Path.class)
                        .invoke(daemon, Path.of(System.getProperty("maddi.daemon.install")), jdk(), 0, null, List.of(),
                                tmp.resolve("daemon.log"));
                Consumer<Object> frames = frame -> {
                };
                Object end = type.getMethod("analyze", String.class, Object.class, Consumer.class)
                        .invoke(daemon, "r", project(tmp), frames);
                // read by the earlier client's own classes, then compared as text
                Class<?> mapper = loader.loadClass("com.fasterxml.jackson.databind.ObjectMapper");
                Object earlier = mapper.getMethod("readValue", String.class, Class.class).invoke(
                        lenient(loader, mapper), end.toString(),
                        loader.loadClass(AnalysisModel.Result.class.getName()));
                assertTrue(earlier.toString().contains("fqn=x.Counter.inc()"), earlier::toString);
                assertTrue(earlier.toString().contains("@Modified"), earlier::toString);
            }
        }
    }

    /* the mapper the earlier client uses itself */
    private static Object lenient(ClassLoader loader, Class<?> mapper) throws Exception {
        Class<?> feature = loader.loadClass("com.fasterxml.jackson.databind.DeserializationFeature");
        Object unknown = feature.getField("FAIL_ON_UNKNOWN_PROPERTIES").get(null);
        return mapper.getMethod("configure", feature, boolean.class).invoke(mapper.getConstructor().newInstance(),
                unknown, false);
    }
}
