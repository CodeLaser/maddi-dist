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

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.LongConsumer;
import java.util.stream.Stream;

/**
 * Downloads the maddi daemon of a release, so that a plugin need not carry the analyzer (CodeLaser/maddi-dist#8). The
 * release publishes it as {@code maddi-daemon-<version>.zip}, apart from the {@code maddi-kotlin} zip, which is five
 * times its size: the Kotlin front end is still fetched only for a project with Kotlin sources
 * ({@link KotlinFrontEndInstaller}).
 * <p>
 * Each version has a directory of its own, and stays there: which one runs is the caller's choice, and never the
 * latest without asking, as another analyzer can give other verdicts for the same code. Any daemon that speaks the
 * client's protocol version will do; {@link MaddiDaemonProcess} checks that when it starts one.
 */
public final class DaemonInstaller {

    private static final String PREFIX = "daemon-";
    private static final String SHAPE = "is not a maddi daemon distribution (it needs bin/" + DaemonLauncher.LAUNCH_FILE
                                        + " and the jars that file names, under lib/)";
    // the texts we must hand on with the libraries
    private static final List<String> NOTICES = List.of("LICENSE", "NOTICE", "THIRD-PARTY.txt");

    private final Path cacheRoot;

    /** @param cacheRoot a directory the installer owns; each version gets {@code daemon-<version>/} inside it */
    public DaemonInstaller(Path cacheRoot) {
        this.cacheRoot = cacheRoot;
    }

    /** The published daemon zip of a release; the first release that has one is 0.9.8. */
    public static URI releaseZip(String version) {
        return ReleaseZip.uri("maddi-daemon", version);
    }

    /** The directory for a version, whether or not it is installed. */
    public Path homeFor(String version) {
        if (!version.matches("[0-9A-Za-z][0-9A-Za-z.+-]*")) {
            throw new IllegalArgumentException("not a maddi version: " + version);
        }
        return cacheRoot.resolve(PREFIX + version);
    }

    /**
     * The installed daemon of {@code version}, to be given to {@link MaddiDaemonProcess#ensureStarted}, or
     * {@code null} when it is not (completely) there.
     */
    public Path installed(String version) {
        Path home = homeFor(version);
        return Files.isRegularFile(home.resolve(ReleaseZip.COMPLETE_MARKER)) && holdsDaemon(home) ? home : null;
    }

    /** The versions installed, oldest first. */
    public List<String> installedVersions() {
        if (!Files.isDirectory(cacheRoot)) return List.of();
        try (Stream<Path> files = Files.list(cacheRoot)) {
            return files.map(p -> p.getFileName().toString())
                    .filter(n -> n.matches(PREFIX + "[0-9][0-9A-Za-z.+]*")) // not a staging directory
                    .map(n -> n.substring(PREFIX.length()))
                    .filter(v -> installed(v) != null)
                    .sorted(VERSIONS)
                    .toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    /** By number, part by part: 0.9.10 comes after 0.9.9. */
    static final Comparator<String> VERSIONS = (a, b) -> {
        String[] as = a.split("[.+-]");
        String[] bs = b.split("[.+-]");
        for (int i = 0; i < Math.min(as.length, bs.length); i++) {
            boolean numbers = as[i].matches("\\d{1,9}") && bs[i].matches("\\d{1,9}");
            int c = numbers ? Integer.compare(Integer.parseInt(as[i]), Integer.parseInt(bs[i])) : as[i].compareTo(bs[i]);
            if (c != 0) return c;
        }
        return Integer.compare(as.length, bs.length);
    };

    /** Download and install the daemon of release {@code version}; see {@link #install(String, URI, LongConsumer)}. */
    public Path install(String version, LongConsumer bytesRead) throws IOException {
        return install(version, releaseZip(version), bytesRead);
    }

    /**
     * Install the daemon distribution at {@code zip}, which must match the SHA-256 published beside it as
     * {@code <zip>.sha256}. Kept are the launch description, the jars of {@code lib/} and the licence texts, each under
     * its own name, so no entry can write outside the target; the target appears only when it is complete.
     *
     * @param bytesRead progress, in bytes of the zip read so far; may be {@code null}
     * @return the installed directory
     * @throws IOException with a message fit for the user
     */
    public Path install(String version, URI zip, LongConsumer bytesRead) throws IOException {
        Path home = homeFor(version);
        String expected = ReleaseZip.publishedChecksum(version, zip, "daemon");
        return ReleaseZip.extract(zip, expected, home, DaemonInstaller::entry, DaemonInstaller::holdsDaemon,
                version + "\n", bytesRead, "the maddi " + version + " daemon at " + zip, SHAPE);
    }

    /** {@code <top>/bin/<launch file>}, {@code <top>/lib/X.jar} and {@code <top>/LICENSE}, without the top directory. */
    private static String entry(String name) {
        String[] segments = name.split("/");
        if (name.contains("\\") || segments.length < 2 || segments.length > 3) return null;
        String fileName = segments[segments.length - 1];
        if (segments.length == 2) return NOTICES.contains(fileName) ? fileName : null;
        boolean wanted = switch (segments[1]) {
            case "bin" -> DaemonLauncher.LAUNCH_FILE.equals(fileName);
            case "lib" -> fileName.endsWith(".jar");
            default -> false;
        };
        return wanted ? segments[1] + "/" + fileName : null;
    }

    /** Whether a daemon can be started from {@code home}; also the check on a directory the user points at. */
    public static boolean holdsDaemon(Path home) {
        try {
            List<String> missing = new ArrayList<>(DaemonLauncher.LaunchFile.read(home).jars());
            missing.removeIf(jar -> Files.isRegularFile(home.resolve("lib").resolve(jar)));
            return missing.isEmpty();
        } catch (IOException e) {
            return false;
        }
    }
}
