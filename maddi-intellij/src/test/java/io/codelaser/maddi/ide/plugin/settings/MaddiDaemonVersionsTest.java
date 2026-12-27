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
package io.codelaser.maddi.ide.plugin.settings;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;

import io.codelaser.maddi.ide.client.DaemonChoice;
import io.codelaser.maddi.ide.client.DaemonInstaller;

/**
 * Another maddi version than the bundled one, chosen on the settings page (CodeLaser/maddi-dist#8): downloaded from a
 * local copy of the releases, and started once before the setting is stored. The daemon in them is this build's.
 */
public class MaddiDaemonVersionsTest extends BasePlatformTestCase {

    private MaddiSettings.State state;
    private String savedJdk;
    private Path releases;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        state = MaddiSettings.getInstance().getState();
        savedJdk = state.jdkHome;
        state.jdkHome = System.getProperty("maddi.test.jdkHome");
        state.daemonVersion = "";
        releases = Files.createTempDirectory("maddi-releases");
        System.setProperty("maddi.releases", releases.toString());
        for (String version : List.of("9.9.1", "9.9.2")) removeInstalled(version);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            state.jdkHome = savedJdk;
            state.daemonVersion = "";
            System.clearProperty("maddi.releases");
            FileUtil.delete(releases.toFile());
            for (String version : List.of("9.9.1", "9.9.2")) removeInstalled(version);
        } finally {
            super.tearDown();
        }
    }

    private static void removeInstalled(String version) {
        FileUtil.delete(MaddiDaemonVersions.installer().homeFor(version).toFile());
    }

    /* this build's daemon as release `version`; `broken`: its main class does not exist */
    private void publish(String version, boolean broken) throws Exception {
        Path install = Path.of(System.getProperty("maddi.daemon.install"));
        Path zip = Files.createDirectories(releases.resolve("v" + version)).resolve("maddi-daemon-" + version + ".zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip)); Stream<Path> files = Files.walk(install)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                out.putNextEntry(new ZipEntry("d/" + install.relativize(file).toString().replace('\\', '/')));
                if (broken && file.toString().endsWith(".launch")) {
                    out.write(Files.readString(file).replaceFirst("main=.*", "main=no.such.Daemon")
                            .getBytes(StandardCharsets.UTF_8));
                } else {
                    Files.copy(file, out);
                }
                out.closeEntry();
            }
        }
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(zip); OutputStream none = OutputStream.nullOutputStream()) {
            in.transferTo(new java.security.DigestOutputStream(none, digest));
        }
        Files.writeString(zip.resolveSibling(zip.getFileName() + ".sha256"), HexFormat.of().formatHex(digest.digest()));
    }

    private static MaddiConfigurable page() {
        MaddiConfigurable page = new MaddiConfigurable();
        page.createComponent();
        return page;
    }

    public void testChooseAnotherVersionAndGoBack() throws Exception {
        publish("9.9.1", false);
        MaddiConfigurable page = page();
        try {
            assertEquals(1, page.versions().size());
            assertTrue(page.versions().getFirst().label(), page.versions().getFirst().label().startsWith("Bundled ("));

            page.offer(List.of("9.9.1"));
            assertEquals("9.9.1 (to download)", page.versions().get(1).label());
            assertFalse("offering is not choosing", page.isModified());
            page.select("9.9.1");
            assertTrue(page.isModified());
            page.apply();

            assertEquals("9.9.1", state.daemonVersion);
            assertFalse(page.isModified());
            assertEquals("9.9.1 (installed)", page.versions().get(1).label());
            DaemonChoice choice = MaddiDaemonVersions.choice(state);
            assertEquals(DaemonChoice.Source.CHOSEN, choice.source());
            assertNull(choice.problem());
            assertTrue(DaemonInstaller.holdsDaemon(choice.installDir()));

            // gone, as when the IDE's caches are deleted: said, and still what the settings show
            removeInstalled("9.9.1");
            assertNotNull(MaddiDaemonVersions.choice(state).problem());
            page.offer(List.of());
            assertEquals("9.9.1 (not installed)", page.versions().get(1).label());

            page.select("");
            page.apply();
            assertEquals(DaemonChoice.Source.BUNDLED, MaddiDaemonVersions.choice(state).source());
        } finally {
            page.disposeUIResources();
        }
    }

    public void testAVersionThatDoesNotRunIsRefused() throws Exception {
        publish("9.9.2", true);
        for (String version : List.of("9.9.2", "9.9.1")) { // does not start; does not exist
            MaddiConfigurable page = page();
            try {
                page.offer(List.of(version));
                page.select(version);
                try {
                    page.apply();
                    fail("accepted " + version);
                } catch (ConfigurationException e) {
                    assertTrue(e.getMessage(), e.getMessage().contains("maddi " + version + " cannot be used"));
                }
                assertEquals("", state.daemonVersion);
                assertTrue("still to be applied, or undone", page.isModified());
            } finally {
                page.disposeUIResources();
            }
        }
    }
}
