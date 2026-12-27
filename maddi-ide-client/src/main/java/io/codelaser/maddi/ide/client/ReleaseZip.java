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

import java.io.FileNotFoundException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.function.Function;
import java.util.function.LongConsumer;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * A zip of a maddi release, downloaded, held to its published checksum and unpacked: what {@link DaemonInstaller} and
 * {@link KotlinFrontEndInstaller} share.
 */
final class ReleaseZip {

    /** Where the distributions are published (release-cli.sh): one release per tag {@code v<version>}. */
    static final String RELEASE_BASE = "https://github.com/CodeLaser/maddi/releases/download";

    /** Written last into an installed directory: without it, the directory is not complete. */
    static final String COMPLETE_MARKER = ".complete";

    private ReleaseZip() {
    }

    static URI uri(String name, String version) {
        return uri(RELEASE_BASE, name, version);
    }

    static URI uri(String base, String name, String version) {
        return URI.create(base + "/v" + version + "/" + name + "-" + version + ".zip");
    }

    /**
     * The shared core: stream {@code zip}, keep the entries {@code target} maps to a relative path (never more than
     * {@code dir/name}, so nothing lands outside the staging directory), check the whole file against
     * {@code expected}, check the result with {@code valid}, and only then move it into place as {@code home}.
     */
    static Path extract(URI zip, String expected, Path home, Function<String, String> target, Predicate<Path> valid,
                         String marker, LongConsumer bytesRead, String what, String invalid) throws IOException {
        Path cacheRoot = home.toAbsolutePath().getParent();
        Files.createDirectories(cacheRoot);
        Path staging = Files.createTempDirectory(cacheRoot, home.getFileName() + "-");
        try {
            MessageDigest sha256 = sha256();
            try (InputStream raw = open(zip);
                 DigestInputStream digest = new DigestInputStream(raw, sha256);
                 ZipInputStream in = new ZipInputStream(new CountingInputStream(digest, bytesRead))) {
                ZipEntry entry;
                while ((entry = in.getNextEntry()) != null) {
                    if (entry.isDirectory()) continue;
                    String relative = target.apply(entry.getName());
                    if (relative == null) continue;
                    Path file = staging.resolve(relative);
                    Files.createDirectories(file.getParent());
                    Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
                }
                // the zip reader stops before the central directory; the checksum is over the whole file
                digest.transferTo(OutputStream.nullOutputStream());
            }
            String actual = HexFormat.of().formatHex(sha256.digest());
            if (!actual.equalsIgnoreCase(expected)) {
                throw new IOException(what + " does not match its published SHA-256 (expected " + expected + ", got "
                                      + actual + "); nothing was installed");
            }
            if (!valid.test(staging)) {
                throw new IOException(what + " " + invalid);
            }
            Files.writeString(staging.resolve(COMPLETE_MARKER), marker);
            deleteRecursively(home);
            Files.move(staging, home, StandardCopyOption.ATOMIC_MOVE);
            return home;
        } catch (FileNotFoundException e) {
            throw new IOException("no " + what.replaceFirst("^the ", ""), e);
        } finally {
            deleteRecursively(staging);
        }
    }

    static String sha256Of(Path file) throws IOException {
        MessageDigest sha256 = sha256();
        try (InputStream in = new DigestInputStream(Files.newInputStream(file), sha256)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(sha256.digest());
    }

    /** The hex digest in {@code <zip>.sha256}: its first token, as {@code sha256sum} writes it. */
    static String publishedChecksum(String version, URI zip, String what) throws IOException {
        URI checksum = URI.create(zip + ".sha256");
        String content;
        try (InputStream in = open(checksum)) {
            content = new String(in.readNBytes(4096), StandardCharsets.US_ASCII).trim();
        } catch (FileNotFoundException e) {
            throw new IOException("no maddi " + version + " " + what + " at " + zip
                                  + " (or no checksum published beside it)", e);
        }
        String hex = content.split("\\s+", 2)[0];
        if (!hex.matches("[0-9a-fA-F]{64}")) {
            throw new IOException("the checksum at " + checksum + " is not a SHA-256: " + content);
        }
        return hex;
    }

    static InputStream open(URI uri) throws IOException {
        URLConnection connection = uri.toURL().openConnection();
        connection.setConnectTimeout(30_000);
        connection.setReadTimeout(60_000);
        return connection.getInputStream();
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JDK has SHA-256", e);
        }
    }

    static boolean holdsJar(Path dir, String prefix) {
        if (!Files.isDirectory(dir)) return false;
        try (Stream<Path> files = Files.list(dir)) {
            return files.map(p -> p.getFileName().toString())
                    .anyMatch(n -> n.startsWith(prefix) && n.endsWith(".jar"));
        } catch (IOException e) {
            return false;
        }
    }

    private static void deleteRecursively(Path path) throws IOException {
        if (!Files.exists(path)) return;
        Files.walkFileTree(path, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static final class CountingInputStream extends FilterInputStream {
        private final LongConsumer bytesRead;
        private long count;

        CountingInputStream(InputStream in, LongConsumer bytesRead) {
            super(in);
            this.bytesRead = bytesRead;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) advance(1);
            return b;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int n = super.read(buffer, offset, length);
            if (n > 0) advance(n);
            return n;
        }

        private void advance(long n) {
            count += n;
            if (bytesRead != null) bytesRead.accept(count);
        }
    }
}
