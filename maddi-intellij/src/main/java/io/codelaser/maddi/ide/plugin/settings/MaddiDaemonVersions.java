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
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.security.CodeSource;

import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;

import io.codelaser.maddi.ide.client.DaemonChoice;
import io.codelaser.maddi.ide.client.DaemonInstaller;

/**
 * The daemon the plugin runs: the one it bundles, or another maddi version, downloaded into the IDE's system directory
 * when the user chooses it on the settings page (CodeLaser/maddi-dist#8).
 */
public final class MaddiDaemonVersions {
    private static final Logger LOG = Logger.getInstance(MaddiDaemonVersions.class);

    private MaddiDaemonVersions() {
    }

    public static DaemonInstaller installer() {
        Path cache = Path.of(PathManager.getSystemPath(), "maddi", "daemon");
        // to try a release before it is published: a directory laid out as DaemonInstaller says
        String local = System.getProperty("maddi.releases", "").trim();
        return local.isEmpty() ? new DaemonInstaller(cache) : new DaemonInstaller(cache, Path.of(local));
    }

    /** The daemon the settings ask for. */
    public static DaemonChoice choice(MaddiSettings.State settings) {
        return DaemonChoice.of(settings.daemonInstallDir, settings.daemonVersion, bundled(), installer());
    }

    /** The plugin's own daemon, or the build's (runIde and the tests name it). */
    public static Path bundled() {
        String dev = System.getProperty("maddi.daemon.install", "");
        return dev.isBlank() ? bundledDaemonDir() : Path.of(dev);
    }

    /**
     * Download {@code version} unless it is there, and see that it runs with this plugin.
     *
     * @param jdkHome the JDK to run it on; empty: none is known, and the first analysis will tell
     * @throws IOException with a message fit for the user; the settings should then stay as they are
     */
    static void prepare(String version, String jdkHome, ProgressIndicator indicator) throws IOException {
        DaemonInstaller installer = installer();
        Path home = installer.installed(version);
        if (home == null) {
            indicator.setText("Downloading maddi " + version);
            home = installer.install(version, bytes -> {
                indicator.checkCanceled(); // cancels by throwing; the installer cleans up
                indicator.setText2((bytes >> 20) + " MB");
            });
            LOG.info("maddi: daemon " + version + " installed at " + home);
        }
        if (jdkHome.isEmpty()) return;
        if (indicator.isCanceled()) throw new ProcessCanceledException();
        indicator.setText("Starting maddi " + version);
        indicator.setText2("");
        DaemonInstaller.tryOut(home, Path.of(jdkHome), null);
    }

    /**
     * Where the daemon bundled inside this plugin lives, {@code <plugin>/daemon} (M4 packaging).
     * <p>
     * ⛔ DELIBERATELY NO PLATFORM API. The obvious calls — {@code PluginManagerCore.getPlugin(PluginId)},
     * {@code PluginManager.getPluginByClass} and in fact every descriptor lookup on {@code PluginManager} —
     * are all {@code @ApiStatus.Internal} as of 2026.2, and the plugin verifier reports each one; the
     * Marketplace approval guidelines say a plugin may not violate internal APIs. Our own class file is
     * loaded from {@code <plugin>/lib/maddi-intellij-<version>.jar}, so the plugin directory is two levels
     * up, and reading that is plain JDK.
     * <p>
     * The fallback covers a null code source (possible under a different class loader): the plugin
     * directory name is fixed by {@code intellijPlatform.projectName = "maddi"} in the build.
     */
    private static Path bundledDaemonDir() {
        try {
            CodeSource codeSource = MaddiDaemonVersions.class.getProtectionDomain().getCodeSource();
            if (codeSource != null && codeSource.getLocation() != null) {
                Path jar = Path.of(codeSource.getLocation().toURI());
                Path lib = jar.getParent();
                if (lib != null && lib.getParent() != null) return lib.getParent().resolve("daemon");
            }
        } catch (URISyntaxException | IllegalArgumentException e) {
            LOG.warn("maddi: cannot read own code source, falling back to the plugins path", e);
        }
        return Path.of(PathManager.getPluginsPath(), "maddi", "daemon");
    }
}
