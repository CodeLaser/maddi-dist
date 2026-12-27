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

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Which daemon a plugin runs (CodeLaser/maddi-dist#8): the directory the user names, else the version the user chose,
 * else the one bundled with the plugin. A choice that cannot be honoured is a {@link #problem}, never silently another
 * daemon: that could give other verdicts for the same code.
 *
 * @param installDir where the daemon is, or should be
 * @param source     which of the three it is
 * @param version    the daemon's version; {@code null} when unknown
 * @param problem    why it cannot run, or {@code null}
 */
public record DaemonChoice(Path installDir, Source source, String version, String problem) {

    public enum Source {OVERRIDE, CHOSEN, BUNDLED}

    /**
     * @param override  the directory in the settings; blank or {@code null}: none
     * @param chosen    the version in the settings; blank or {@code null}: the bundled one
     * @param bundled   the plugin's own daemon; {@code null} when it has none
     * @param installer where the downloaded versions are
     */
    public static DaemonChoice of(String override, String chosen, Path bundled, DaemonInstaller installer) {
        if (override != null && !override.isBlank()) {
            Path dir = Path.of(override.trim());
            return new DaemonChoice(dir, Source.OVERRIDE, DaemonInstaller.versionOf(dir),
                    Files.isDirectory(dir.resolve("bin")) ? null
                            : "the daemon install override names " + dir + ", which holds no maddi daemon");
        }
        if (chosen != null && !chosen.isBlank()) {
            String version = chosen.trim();
            Path installed = installer.installed(version);
            return new DaemonChoice(installed == null ? installer.homeFor(version) : installed, Source.CHOSEN, version,
                    installed == null ? "maddi " + version + " is chosen in the settings, but is not installed" : null);
        }
        if (bundled == null) {
            return new DaemonChoice(null, Source.BUNDLED, null, "this build of the plugin has no daemon bundled");
        }
        return new DaemonChoice(bundled, Source.BUNDLED, DaemonInstaller.versionOf(bundled), null);
    }
}
