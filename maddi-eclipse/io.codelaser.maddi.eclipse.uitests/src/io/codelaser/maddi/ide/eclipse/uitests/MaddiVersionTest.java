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

package io.codelaser.maddi.ide.eclipse.uitests;

import io.codelaser.maddi.ide.eclipse.MaddiEclipsePlugin;
import io.codelaser.maddi.ide.eclipse.MaddiPreferencePage;
import io.codelaser.maddi.ide.eclipse.MaddiPreferences;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.preference.PreferenceDialog;
import org.eclipse.jface.preference.PreferenceManager;
import org.eclipse.jface.preference.PreferenceNode;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Event;
import org.eclipse.ui.PlatformUI;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static io.codelaser.maddi.ide.eclipse.uitests.Workbench.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Another maddi version than the bundled one (CodeLaser/maddi-dist#8), chosen on the preference page: found and
 * downloaded from a local copy of the releases, whose daemon is this build's, and then the one an analysis runs on.
 */
public class MaddiVersionTest {
    private static final String GOOD = "9.9.1", BROKEN = "9.9.2";

    @TempDir
    Path releases;

    @BeforeEach
    public void publish() throws Exception {
        demoProject();
        configure(false);
        ui(() -> {
            store().setValue(MaddiPreferences.DAEMON_INSTALL, "");
            return null;
        });
        System.setProperty("maddi.releases", releases.toString());
        publish(GOOD, false);
        publish(BROKEN, true);
        Files.writeString(releases.resolve("releases.json"), "[" + release(GOOD) + "," + release(BROKEN) + "]");
    }

    @AfterEach
    public void restore() throws Exception {
        System.clearProperty("maddi.releases");
        ui(() -> {
            store().setToDefault(MaddiPreferences.DAEMON_VERSION);
            return null;
        });
        configure(false);
    }

    private static IPreferenceStore store() {
        return MaddiEclipsePlugin.get().getPreferenceStore();
    }

    private static String release(String version) {
        String zip = "maddi-daemon-" + version + ".zip";
        return "{\"tag_name\":\"v" + version + "\",\"assets\":[{\"name\":\"" + zip + "\"},{\"name\":\"" + zip
               + ".sha256\"}]}";
    }

    /* `broken`: its main class does not exist */
    private void publish(String version, boolean broken) throws Exception {
        Path install = Path.of(daemonInstall());
        Path zip = Files.createDirectories(releases.resolve("v" + version)).resolve("maddi-daemon-" + version + ".zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip));
             Stream<Path> files = Files.walk(install)) {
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
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(zip));
        Files.writeString(zip.resolveSibling(zip.getFileName() + ".sha256"), HexFormat.of().formatHex(digest));
    }

    private static <T extends Control> T find(Composite in, Class<T> type, Predicate<T> which) {
        for (Control child : in.getChildren()) {
            if (type.isInstance(child) && which.test(type.cast(child))) return type.cast(child);
            if (child instanceof Composite composite) {
                T found = find(composite, type, which);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static Combo versions(PreferenceDialog dialog) {
        return find(dialog.getShell(), Combo.class, c -> c.getItemCount() > 0 && c.getItem(0).startsWith("Bundled"));
    }

    private static PreferenceDialog open(MaddiPreferencePage page) {
        PreferenceManager manager = new PreferenceManager();
        page.setTitle("maddi");
        page.init(PlatformUI.getWorkbench());
        manager.addToRoot(new PreferenceNode("maddi", page));
        PreferenceDialog dialog = new PreferenceDialog(PlatformUI.getWorkbench().getActiveWorkbenchWindow().getShell(),
                manager);
        dialog.setBlockOnOpen(false);
        dialog.create();
        dialog.open();
        return dialog;
    }

    @Test
    @DisplayName("found, chosen, and run; a version that does not start is refused")
    public void chooseAndRun() throws Exception {
        ui(() -> {
            MaddiPreferencePage page = new MaddiPreferencePage();
            PreferenceDialog dialog = open(page);
            try {
                assertEquals(1, versions(dialog).getItemCount(), "nothing is looked up before the user asks");
                find(dialog.getShell(), Button.class, b -> b.getText().equals("Find Versions"))
                        .notifyListeners(SWT.Selection, new Event());
                assertEquals(List.of(BROKEN + " (to download)", GOOD + " (to download)"),
                        List.of(versions(dialog).getItems()).subList(1, 3));

                versions(dialog).select(1);
                assertFalse(page.performOk());
                assertTrue(page.getErrorMessage().contains("maddi " + BROKEN + " cannot be used"), page.getErrorMessage());
                assertEquals("", store().getString(MaddiPreferences.DAEMON_VERSION));

                versions(dialog).select(2);
                assertTrue(page.performOk(), page.getErrorMessage());
                assertEquals(GOOD, store().getString(MaddiPreferences.DAEMON_VERSION));
                assertEquals(GOOD + " (installed)", versions(dialog).getItem(2));
            } finally {
                dialog.close();
            }
            return null;
        });
        Run run = Workbench.analyze(Workbench.open("Point.java"));
        assertTrue(run.state().daemonInstall().endsWith("daemon-" + GOOD), run.state().daemonInstall());
    }
}
