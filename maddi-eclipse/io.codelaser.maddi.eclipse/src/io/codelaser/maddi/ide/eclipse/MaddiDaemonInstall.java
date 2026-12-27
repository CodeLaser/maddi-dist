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

package io.codelaser.maddi.ide.eclipse;

import io.codelaser.maddi.ide.client.DaemonChoice;
import io.codelaser.maddi.ide.client.DaemonInstaller;
import org.eclipse.core.runtime.FileLocator;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.nio.file.Path;

/**
 * The daemon the plugin runs: the directory in the preferences, else the maddi version chosen there, downloaded into
 * the plugin's state directory (CodeLaser/maddi-dist#8), else the copy bundled inside this plugin under
 * {@code daemon/}. The bundle declares {@code Eclipse-BundleShape: dir} so it is installed unpacked and the
 * daemon can be launched directly from disk.
 */
public final class MaddiDaemonInstall {

    private MaddiDaemonInstall() {
    }

    /** The daemon the preferences ask for. */
    public static DaemonChoice choice() throws IOException {
        return DaemonChoice.of(MaddiPreferences.daemonInstall(), MaddiPreferences.daemonVersion(), bundled(),
                installer());
    }

    /** The plugin's own daemon, or a dev launch's; null in a dev build without the copy step. */
    static Path bundled() throws IOException {
        String dev = MaddiPreferences.devDaemonInstall();
        if (dev != null) return Path.of(dev);

        Bundle bundle = FrameworkUtil.getBundle(MaddiDaemonInstall.class);
        if (bundle == null) return null;
        URL entry = FileLocator.find(bundle, IPath.fromOSString("daemon"), null);
        if (entry == null) return null; // daemon not bundled (dev build without the copy step)
        URL fileUrl = FileLocator.toFileURL(entry);
        return new File(fileUrl.getPath()).toPath();
    }

    /** The version of the plugin's own daemon, or null. */
    static String bundledVersion() {
        try {
            Path bundled = bundled();
            return bundled == null ? null : DaemonInstaller.versionOf(bundled);
        } catch (IOException e) {
            return null;
        }
    }

    public static DaemonInstaller installer() {
        Path cache = MaddiEclipsePlugin.get().getStateLocation().append("daemon").toPath();
        // to try a release before it is published: a directory laid out as DaemonInstaller says
        String local = System.getProperty("maddi.releases", "").trim();
        return local.isEmpty() ? new DaemonInstaller(cache) : new DaemonInstaller(cache, Path.of(local));
    }

    /**
     * Download {@code version} unless it is there, and see that it runs with this plugin.
     *
     * @param jdkHome the JDK to run it on; null: none is known, and the first analysis will tell
     * @throws IOException with a message fit for the user; the preference should then stay as it is
     */
    static void prepare(String version, String jdkHome, IProgressMonitor monitor) throws IOException {
        monitor.beginTask("Installing maddi " + version, IProgressMonitor.UNKNOWN);
        DaemonInstaller installer = installer();
        Path home = installer.installed(version);
        if (home == null) {
            home = installer.install(version, bytes -> {
                if (monitor.isCanceled()) throw new OperationCanceledException(); // the installer cleans up
                monitor.subTask("Downloading: " + (bytes >> 20) + " MB");
            });
        }
        if (jdkHome == null) return;
        if (monitor.isCanceled()) throw new OperationCanceledException();
        monitor.subTask("Starting it");
        DaemonInstaller.tryOut(home, Path.of(jdkHome), null);
    }
}
