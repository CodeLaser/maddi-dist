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

import io.codelaser.maddi.ide.client.DaemonInstaller;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.dialogs.ProgressMonitorDialog;
import org.eclipse.jface.operation.IRunnableWithProgress;
import org.eclipse.jface.preference.FieldEditor;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.List;

/**
 * The maddi version on the preference page: the bundled one, the installed ones, and, once the user has asked for them
 * with the button, those to download. Storing a choice downloads it and starts it once, which can fail: the page
 * therefore calls {@link #storeChoice()} itself, and {@link #doStore()} does nothing.
 */
final class MaddiVersionField extends FieldEditor {
    private Combo combo;
    private Button find;
    private List<String> available = List.of();
    private List<DaemonInstaller.Offer> offers = List.of();

    MaddiVersionField(Composite parent) {
        init(MaddiPreferences.DAEMON_VERSION, "maddi version:");
        createControl(parent);
    }

    @Override
    public int getNumberOfControls() {
        return 3;
    }

    @Override
    protected void doFillIntoGrid(Composite parent, int numColumns) {
        getLabelControl(parent);
        combo = new Combo(parent, SWT.READ_ONLY);
        combo.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, numColumns - 2, 1));
        combo.setToolTipText("The analyzer to run: the one bundled with the plugin, or another release, downloaded (about"
                             + " 20 MB) when you apply. Another version can give other results for the same code.");
        find = new Button(parent, SWT.PUSH);
        find.setText("Find Versions");
        find.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, false, false));
        find.addListener(SWT.Selection, e -> findVersions());
    }

    @Override
    protected void adjustForNumColumns(int numColumns) {
        ((GridData) combo.getLayoutData()).horizontalSpan = numColumns - 2;
    }

    @Override
    protected void doLoad() {
        fill(stored());
    }

    @Override
    protected void doLoadDefault() {
        fill("");
    }

    @Override
    protected void doStore() {
        // storeChoice
    }

    private String stored() {
        return getPreferenceStore().getString(getPreferenceName()).trim();
    }

    private void fill(String selected) {
        offers = MaddiDaemonInstall.installer().offers(MaddiDaemonInstall.bundledVersion(), available, selected);
        combo.setItems(offers.stream().map(DaemonInstaller.Offer::label).toArray(String[]::new));
        select(selected);
    }

    List<DaemonInstaller.Offer> offers() {
        return offers;
    }

    void select(String version) {
        combo.select(offers.stream().map(DaemonInstaller.Offer::version).toList().indexOf(version));
    }

    void offer(List<String> versions) {
        available = versions;
        fill(selected());
    }

    private String selected() {
        int i = combo.getSelectionIndex();
        return i < 0 ? "" : offers.get(i).version();
    }

    /** Ask GitHub which versions there are: on the button only, as the page is otherwise offline. */
    private void findVersions() {
        List<String> found = new ArrayList<>();
        String problem = run(monitor -> {
            monitor.beginTask("Finding maddi versions", IProgressMonitor.UNKNOWN);
            try {
                found.addAll(MaddiDaemonInstall.installer().available());
            } catch (Exception e) {
                throw new InvocationTargetException(e);
            }
        });
        if (problem != null) {
            if (!problem.isEmpty()) MessageDialog.openError(combo.getShell(), "Could not find maddi versions", problem);
            return;
        }
        offer(found);
        if (offers.size() == 1) {
            MessageDialog.openInformation(combo.getShell(), "maddi versions", "There is no other version to download.");
        }
    }

    /**
     * Store the selected version, after downloading and starting it.
     *
     * @return why it cannot be used, the preference then being as it was; or null
     */
    String storeChoice() {
        String version = selected();
        if (version.equals(stored())) return null;
        if (!version.isEmpty()) {
            String jdkHome = MaddiPreferences.jdkHome();
            String problem = run(monitor -> {
                try {
                    MaddiDaemonInstall.prepare(version, jdkHome, monitor);
                } catch (IOException e) {
                    throw new InvocationTargetException(e);
                }
            });
            if (problem != null) {
                return problem.isEmpty() ? "Installing maddi " + version + " was cancelled."
                        : "maddi " + version + " cannot be used: " + problem;
            }
        }
        getPreferenceStore().setValue(getPreferenceName(), version);
        fill(version); // it is installed now
        return null;
    }

    /** With a progress dialog; null when it went well, empty when cancelled, else what went wrong. */
    private String run(IRunnableWithProgress work) {
        try {
            new ProgressMonitorDialog(combo.getShell()).run(true, true, work);
            return null;
        } catch (InterruptedException e) {
            return "";
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            return cause.getMessage() == null ? cause.toString() : cause.getMessage();
        }
    }
}
