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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The daemon as a download: made-up zips for the shapes, and the zip of this build, installed and started. No network. */
public class DaemonInstallerTest {

    private static final String LAUNCH = "main=x.Main\nlib=a.jar\nlib=b.jar\n";

    /* each entry "name" or "name=content"; the checksum is published beside the zip */
    private static Path zip(Path zip, String... entries) throws IOException {
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            for (String entry : entries) {
                int eq = entry.indexOf('=');
                out.putNextEntry(new ZipEntry(eq < 0 ? entry : entry.substring(0, eq)));
                out.write((eq < 0 ? entry : entry.substring(eq + 1)).getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        publishChecksum(zip);
        return zip;
    }

    private static void publishChecksum(Path zip) throws IOException {
        Files.writeString(zip.resolveSibling(zip.getFileName() + ".sha256"),
                ReleaseZip.sha256Of(zip) + "  " + zip.getFileName() + "\n");
    }

    private static Path complete(Path zip) throws IOException {
        return zip(zip, "d-1/bin/maddi-ide-daemon.launch=" + LAUNCH, "d-1/bin/maddi-ide-daemon", "d-1/lib/a.jar",
                "d-1/lib/b.jar", "d-1/LICENSE", "d-1/README.md", "d-1/lib/../../escape.jar", "d-1/lib/sub/c.jar");
    }

    private static List<String> files(Path dir) throws IOException {
        try (Stream<Path> files = Files.walk(dir)) {
            return files.filter(Files::isRegularFile).map(p -> dir.relativize(p).toString().replace('\\', '/'))
                    .sorted().toList();
        }
    }

    @Test
    public void keepsWhatTheLauncherNeeds(@TempDir Path tmp) throws Exception {
        DaemonInstaller installer = new DaemonInstaller(tmp.resolve("cache"));
        assertNull(installer.installed("1.2.3"));
        Path home = installer.install("1.2.3", complete(tmp.resolve("d.zip")).toUri(), null);
        assertEquals(home, installer.installed("1.2.3"));
        assertEquals(List.of(".complete", "LICENSE", "bin/maddi-ide-daemon.launch", "lib/a.jar", "lib/b.jar"),
                files(home));
        assertEquals(List.of("d.zip", "d.zip.sha256"), files(tmp).stream().filter(f -> !f.startsWith("cache/")).toList());
    }

    @Test
    public void versionsSideBySide(@TempDir Path tmp) throws Exception {
        DaemonInstaller installer = new DaemonInstaller(tmp.resolve("cache"));
        assertEquals(List.of(), installer.installedVersions());
        Path zip = complete(tmp.resolve("d.zip"));
        for (String version : List.of("0.9.10", "0.9.8", "0.9.8.1")) installer.install(version, zip.toUri(), null);
        Files.createDirectories(tmp.resolve("cache/daemon-0.9.9")); // not complete
        assertEquals(List.of("0.9.8", "0.9.8.1", "0.9.10"), installer.installedVersions());
        assertThrows(IllegalArgumentException.class, () -> installer.homeFor("../elsewhere"));
    }

    @Test
    public void refused(@TempDir Path tmp) throws Exception {
        DaemonInstaller installer = new DaemonInstaller(tmp.resolve("cache"));
        Path missingJar = zip(tmp.resolve("m.zip"), "d-1/bin/maddi-ide-daemon.launch=" + LAUNCH, "d-1/lib/a.jar");
        IOException shape = assertThrows(IOException.class, () -> installer.install("1", missingJar.toUri(), null));
        assertTrue(shape.getMessage().contains("is not a maddi daemon distribution"), shape.getMessage());

        Path changed = complete(tmp.resolve("c.zip"));
        Files.writeString(tmp.resolve("c.zip.sha256"), "0".repeat(64) + "  c.zip\n");
        IOException sum = assertThrows(IOException.class, () -> installer.install("1", changed.toUri(), null));
        assertTrue(sum.getMessage().contains("does not match its published SHA-256"), sum.getMessage());

        IOException absent = assertThrows(IOException.class,
                () -> installer.install("9.9.9", tmp.resolve("absent.zip").toUri(), null));
        assertTrue(absent.getMessage().contains("no maddi 9.9.9 daemon at"), absent.getMessage());
        assertEquals(List.of(), files(tmp.resolve("cache")));
    }

    private static String release(String version, boolean prerelease, String... assets) {
        return "{\"tag_name\":\"v" + version + "\",\"draft\":false,\"prerelease\":" + prerelease + ",\"assets\":["
               + String.join(",", Stream.of(assets).map(a -> "{\"name\":\"" + a + "\"}").toList()) + "]}";
    }

    @Test
    public void availableAndInstalledFromALocalCopy(@TempDir Path tmp) throws Exception {
        Path releases = Files.createDirectories(tmp.resolve("the releases")); // a space, as in a user's name
        DaemonInstaller installer = new DaemonInstaller(tmp.resolve("cache"), releases);
        IOException noList = assertThrows(IOException.class, installer::available);
        assertTrue(noList.getMessage().contains("cannot read the list of maddi releases"), noList.getMessage());

        Files.writeString(releases.resolve("releases.json"), "[" + String.join(",",
                release("0.9.9", false, "maddi-daemon-0.9.9.zip", "maddi-daemon-0.9.9.zip.sha256"),
                release("0.9.10", false, "maddi-daemon-0.9.10.zip", "maddi-daemon-0.9.10.zip.sha256"),
                release("0.9.11", true, "maddi-daemon-0.9.11.zip", "maddi-daemon-0.9.11.zip.sha256"),
                release("0.9.12", false, "maddi-daemon-0.9.12.zip"), // no checksum
                release("0.9.7", false, "maddi-0.9.7.zip", "maddi-0.9.7.zip.sha256")) + "]");
        assertEquals(List.of("0.9.10", "0.9.9"), installer.available());

        complete(Files.createDirectories(releases.resolve("v0.9.9")).resolve("maddi-daemon-0.9.9.zip"));
        assertEquals(installer.installed("0.9.9"), null);
        assertEquals(installer.install("0.9.9", null), installer.installed("0.9.9"));
    }

    @Test
    public void choice(@TempDir Path tmp) throws Exception {
        DaemonInstaller installer = new DaemonInstaller(tmp.resolve("cache"));
        Path bundled = Files.createDirectories(tmp.resolve("bundled"));
        Files.createFile(Files.createDirectories(bundled.resolve("lib")).resolve("maddi-ide-daemon-0.9.8.jar"));
        DaemonChoice own = DaemonChoice.of("", " ", bundled, installer);
        assertEquals(new DaemonChoice(bundled, DaemonChoice.Source.BUNDLED, "0.9.8", null), own);

        // never another daemon in its place
        DaemonChoice missing = DaemonChoice.of(null, "0.9.9", bundled, installer);
        assertEquals(DaemonChoice.Source.CHOSEN, missing.source());
        assertTrue(missing.problem().contains("0.9.9"), missing.problem());

        Path home = installer.install("0.9.9", complete(tmp.resolve("d.zip")).toUri(), null);
        assertEquals(new DaemonChoice(home, DaemonChoice.Source.CHOSEN, "0.9.9", null),
                DaemonChoice.of("", "0.9.9", bundled, installer));

        DaemonChoice override = DaemonChoice.of(tmp.toString(), "0.9.9", bundled, installer);
        assertEquals(DaemonChoice.Source.OVERRIDE, override.source());
        assertNotNull(DaemonChoice.of("", "", null, installer).problem());

        // the list: the plugin's own release is not offered again, and what is set shows even when it is gone
        assertEquals(List.of("Bundled (0.9.8)", "0.9.10 (to download)", "0.9.9 (installed)", "0.9.1 (not installed)"),
                installer.offers("0.9.8", List.of("0.9.10", "0.9.9", "0.9.8"), "0.9.1").stream()
                        .map(DaemonInstaller.Offer::label).toList());
        assertTrue(override.problem().contains("holds no maddi daemon"), override.problem());
        Files.createDirectories(tmp.resolve("bin"));
        assertNull(DaemonChoice.of(tmp.toString(), "0.9.9", bundled, installer).problem());
    }

    @Test
    public void releaseUrl() {
        assertEquals("https://github.com/CodeLaser/maddi/releases/download/v1.0.0/maddi-daemon-1.0.0.zip",
                DaemonInstaller.releaseZip("1.0.0").toString());
    }

    /* the zip that release-cli.sh publishes: installed from it, the daemon starts and answers */
    @Test
    public void thisBuildsZipStarts(@TempDir Path tmp) throws Exception {
        Path built = Path.of(System.getProperty("maddi.daemon.zip"));
        Path zip = Files.copy(built, tmp.resolve(built.getFileName()));
        publishChecksum(zip);
        Path home = new DaemonInstaller(tmp.resolve("cache")).install("0", zip.toUri(), null);
        assertTrue(files(home).containsAll(List.of("LICENSE", "NOTICE", "THIRD-PARTY.txt")), files(home)::toString);
        assertEquals(built.getFileName().toString(), "maddi-daemon-" + DaemonInstaller.versionOf(home) + ".zip");
        DaemonInstaller.tryOut(home, Path.of(System.getProperty("maddi.test.jdkHome")), tmp.resolve("try.log"));
        try (MaddiDaemonProcess daemon = new MaddiDaemonProcess()) {
            daemon.ensureStarted(home, Path.of(System.getProperty("maddi.test.jdkHome")), 0, null, List.of(),
                    tmp.resolve("daemon.log"));
            assertNotEquals("unknown", daemon.buildStamp());
        }
    }
}
