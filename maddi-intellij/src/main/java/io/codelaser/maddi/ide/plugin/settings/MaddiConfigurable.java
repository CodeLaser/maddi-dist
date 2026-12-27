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

import java.awt.BorderLayout;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;

import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.Nullable;

import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.projectRoots.JavaSdk;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.roots.ui.configuration.SdkComboBox;
import com.intellij.openapi.roots.ui.configuration.SdkComboBoxModel;
import com.intellij.openapi.roots.ui.configuration.SdkListItem;
import com.intellij.openapi.roots.ui.configuration.projectRoot.ProjectSdksModel;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.TextFieldWithBrowseButton;
import com.intellij.ui.JBIntSpinner;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.JBUI;
import java.util.Objects;

import io.codelaser.maddi.ide.client.DaemonInstaller;

/** Settings → Tools → maddi. Configures the maddi JDK (25+), the daemon, and the display surfaces. */
public class MaddiConfigurable implements Configurable {

    /** A maddi version in the list; the empty one is the plugin's own. */
    record VersionItem(String version, String label) {
        @Override
        public String toString() {
            return label;
        }
    }

    // the JDK chooser of Project Structure: the IDE's registered JDKs (25+ only), plus Add / Download JDK
    private ProjectSdksModel sdksModel;
    private SdkComboBox jdkCombo;
    // a JDK home in the settings that is not registered in the IDE (typed in before this chooser existed): shown as
    // a reference item, so that it is kept unless the user picks another
    private SdkListItem unregisteredItem;
    private String unregisteredHome;
    private ComboBox<VersionItem> daemonVersion;
    // what GitHub offered when last asked; empty until the user asks
    private List<String> availableVersions = List.of();
    private TextFieldWithBrowseButton daemonInstallField;
    private TextFieldWithBrowseButton kotlinFrontEndField;
    private JBCheckBox offerKotlinDownload;
    private JBIntSpinner xmxSpinner;
    private JBCheckBox autoAnalyzeOnBuild;
    private JBCheckBox showGuardFindings;
    private ComboBox<InlineHintsMode> inlineHintsMode;
    private ComboBox<HintPlacement> hintPlacement;
    private JBCheckBox showGutterIcons;
    private JBCheckBox warnNearMisses;
    private JBCheckBox incrementalReanalysis;

    @Override
    public @Nls String getDisplayName() {
        return "maddi";
    }

    @Override
    public @Nullable JComponent createComponent() {
        // application-level settings have no project: the default project's, as File → New Projects Setup uses
        Project project = ProjectManager.getInstance().getDefaultProject();
        sdksModel = new ProjectSdksModel();
        sdksModel.reset(project);
        jdkCombo = new SdkComboBox(SdkComboBoxModel.createJdkComboBoxModel(project, sdksModel,
                type -> type instanceof JavaSdk, type -> type instanceof JavaSdk, MaddiJdks::suitable));

        daemonVersion = new ComboBox<>();
        JButton findVersions = new JButton("Find Versions");
        findVersions.addActionListener(e -> findVersions());
        JPanel versionPanel = new JPanel(new BorderLayout(JBUI.scale(6), 0));
        versionPanel.add(daemonVersion, BorderLayout.CENTER);
        versionPanel.add(findVersions, BorderLayout.EAST);

        daemonInstallField = new TextFieldWithBrowseButton();
        daemonInstallField.addBrowseFolderListener(null,
                FileChooserDescriptorFactory.createSingleFolderDescriptor()
                        .withTitle("Daemon distribution directory (optional override)"));

        kotlinFrontEndField = new TextFieldWithBrowseButton();
        kotlinFrontEndField.addBrowseFolderListener(null,
                FileChooserDescriptorFactory.createSingleFolderDescriptor()
                        .withTitle("Kotlin front end: a directory of K2 jars (optional override)"));
        offerKotlinDownload = new JBCheckBox("Offer to download Kotlin support when a project has Kotlin sources");

        xmxSpinner = new JBIntSpinner(4096, 512, 131072, 512);
        autoAnalyzeOnBuild = new JBCheckBox("Re-analyze automatically after each successful build");
        showGuardFindings = new JBCheckBox("Mark guard contract violations");
        inlineHintsMode = new ComboBox<>(InlineHintsMode.values());
        hintPlacement = new ComboBox<>(HintPlacement.values());
        showGutterIcons = new JBCheckBox("Show gutter icons on analyzed declarations");
        warnNearMisses = new JBCheckBox("Warn about near misses");
        incrementalReanalysis = new JBCheckBox("Incremental re-analysis (experimental)");

        JPanel panel = FormBuilder.createFormBuilder()
                .addLabeledComponent("maddi JDK (25+):", jdkCombo, 1, false)
                .addTooltip("maddi runs on this JDK and reads java.base from it. NOT the analyzed project's SDK."
                        + " None listed? Add or download one from the list.")
                .addLabeledComponent("maddi version:", versionPanel, 1, false)
                .addTooltip("The analyzer to run: the one bundled with the plugin, or another release, downloaded"
                        + " (about 20 MB) when you apply. Another version can give other results for the same code.")
                .addLabeledComponent("Daemon install override:", daemonInstallField, 1, false)
                .addTooltip("A daemon distribution's directory, used instead of the version above.")
                .addLabeledComponent("Daemon max heap (MB):", xmxSpinner, 1, false)
                .addLabeledComponent("Kotlin front end override:", kotlinFrontEndField, 1, false)
                .addTooltip("The lib-k2 directory of a maddi-kotlin distribution of the daemon's version. Empty:"
                        + " downloaded on demand.")
                .addComponent(offerKotlinDownload)
                .addComponent(autoAnalyzeOnBuild)
                .addComponent(showGuardFindings)
                .addLabeledComponent("Inline hints:", inlineHintsMode, 1, false)
                .addTooltip("Which computed annotations appear inline. The gutter always shows the full set.")
                .addLabeledComponent("Hint placement:", hintPlacement, 1, false)
                .addTooltip("Where a declaration's annotations are drawn. Parameters are always inline.")
                .addComponent(showGutterIcons)
                .addComponent(warnNearMisses)
                .addTooltip("Flags types and methods that narrowly miss a property, e.g. one modifying method"
                        + " away from @Container. Advisory warnings; expect noise on uncurated code.")
                .addComponent(incrementalReanalysis)
                .addTooltip("After an edit, re-analyze only the changed types and what depends on them, on the"
                        + " state the previous run left. Faster, but never certified; turn off for a full run."
                        + " A change restarts the daemon.")
                .addComponentFillVertically(new JPanel(), 0)
                .getPanel();
        reset();
        return panel;
    }

    @Override
    public boolean isModified() {
        MaddiSettings.State s = state();
        return !selectedJdkHome().equals(nullToEmpty(s.jdkHome))
                || sdksModel.isModified()
                || !selectedVersion().equals(nullToEmpty(s.daemonVersion))
                || !daemonInstallField.getText().equals(nullToEmpty(s.daemonInstallDir))
                || xmxSpinner.getNumber() != s.daemonXmxMb
                || !kotlinFrontEndField.getText().equals(nullToEmpty(s.kotlinFrontEndDir))
                || offerKotlinDownload.isSelected() != s.offerKotlinDownload
                || autoAnalyzeOnBuild.isSelected() != s.autoAnalyzeOnBuild
                || showGuardFindings.isSelected() != s.showGuardFindings
                || inlineHintsMode.getSelectedItem() != s.inlineHintsMode
                || hintPlacement.getSelectedItem() != s.hintPlacement
                || showGutterIcons.isSelected() != s.showGutterIcons
                || warnNearMisses.isSelected() != s.warnNearMisses
                || incrementalReanalysis.isSelected() != s.incrementalReanalysis;
    }

    @Override
    public void apply() throws ConfigurationException {
        // a JDK added or downloaded from the list is registered in the IDE, as Project Structure does
        if (sdksModel.isModified()) sdksModel.apply();
        MaddiSettings.State s = state();
        s.jdkHome = selectedJdkHome();
        String version = selectedVersion();
        if (!version.equals(nullToEmpty(s.daemonVersion))) {
            if (!version.isEmpty()) prepare(version, MaddiJdks.effectiveHome(s)); // or refuse: nothing below is stored
            s.daemonVersion = version;
            fillVersions(version); // it is installed now
        }
        s.daemonInstallDir = daemonInstallField.getText().trim();
        s.daemonXmxMb = xmxSpinner.getNumber();
        s.kotlinFrontEndDir = kotlinFrontEndField.getText().trim();
        s.offerKotlinDownload = offerKotlinDownload.isSelected();
        s.autoAnalyzeOnBuild = autoAnalyzeOnBuild.isSelected();
        s.showGuardFindings = showGuardFindings.isSelected();
        s.inlineHintsMode = (InlineHintsMode) inlineHintsMode.getSelectedItem();
        s.hintPlacement = (HintPlacement) hintPlacement.getSelectedItem();
        s.showGutterIcons = showGutterIcons.isSelected();
        s.warnNearMisses = warnNearMisses.isSelected();
        s.incrementalReanalysis = incrementalReanalysis.isSelected();
    }

    @Override
    public void reset() {
        MaddiSettings.State s = state();
        resetJdk(nullToEmpty(s.jdkHome).trim());
        fillVersions(nullToEmpty(s.daemonVersion));
        daemonInstallField.setText(nullToEmpty(s.daemonInstallDir));
        xmxSpinner.setNumber(s.daemonXmxMb);
        kotlinFrontEndField.setText(nullToEmpty(s.kotlinFrontEndDir));
        offerKotlinDownload.setSelected(s.offerKotlinDownload);
        autoAnalyzeOnBuild.setSelected(s.autoAnalyzeOnBuild);
        showGuardFindings.setSelected(s.showGuardFindings);
        inlineHintsMode.setSelectedItem(s.inlineHintsMode);
        hintPlacement.setSelectedItem(s.hintPlacement);
        showGutterIcons.setSelected(s.showGutterIcons);
        warnNearMisses.setSelected(s.warnNearMisses);
        incrementalReanalysis.setSelected(s.incrementalReanalysis);
    }

    /**
     * Select the settings' JDK; when they name none, the default JDK ({@link MaddiJdks#defaultJdk()}), which then
     * shows as a modification, so that OK stores it.
     */
    private void resetJdk(String home) {
        unregisteredItem = null;
        unregisteredHome = null;
        Sdk sdk = home.isEmpty() ? MaddiJdks.defaultJdk() : MaddiJdks.byHome(home);
        if (sdk != null) {
            jdkCombo.setSelectedSdk(sdk.getName());
        } else if (!home.isEmpty()) {
            unregisteredHome = home;
            unregisteredItem = jdkCombo.addSdkReferenceItem(JavaSdk.getInstance(), home, null, true);
            jdkCombo.setSelectedItem(unregisteredItem);
        } else {
            jdkCombo.setSelectedItem(null);
        }
    }

    /** The bundled version, the installed ones and those GitHub offered, newest first, with {@code selected} selected. */
    private void fillVersions(String selected) {
        String bundled = DaemonInstaller.versionOf(MaddiDaemonVersions.bundled());
        List<String> installed = MaddiDaemonVersions.installer().installedVersions();
        List<String> versions = new ArrayList<>(installed);
        versions.addAll(availableVersions);
        if (!selected.isEmpty()) versions.add(selected); // also when it is gone: the user is to see what is set
        versions.sort(DaemonInstaller.VERSIONS.reversed());

        DefaultComboBoxModel<VersionItem> model = new DefaultComboBoxModel<>();
        model.addElement(new VersionItem("", "Bundled" + (bundled == null ? "" : " (" + bundled + ")")));
        for (String version : versions.stream().distinct().toList()) {
            // the plugin's own release is the bundled one
            if (version.equals(bundled) && !version.equals(selected)) continue;
            String state = installed.contains(version) ? "installed"
                    : availableVersions.contains(version) ? "to download" : "not installed";
            VersionItem item = new VersionItem(version, version + " (" + state + ")");
            model.addElement(item);
            if (version.equals(selected)) model.setSelectedItem(item);
        }
        daemonVersion.setModel(model);
    }

    private String selectedVersion() {
        return daemonVersion.getSelectedItem() instanceof VersionItem item ? item.version() : "";
    }

    /** Ask GitHub which versions there are: on the button only, as the settings page is otherwise offline. */
    private void findVersions() {
        try {
            offer(ProgressManager.getInstance().<List<String>, IOException>runProcessWithProgressSynchronously(
                    () -> MaddiDaemonVersions.installer().available(), "Finding maddi Versions", true, null));
            if (versions().size() == 1) {
                Messages.showInfoMessage(daemonVersion, "There is no other version to download.", "maddi Versions");
            }
        } catch (ProcessCanceledException e) {
            // the list stays as it was
        } catch (IOException e) {
            Messages.showErrorDialog(daemonVersion, e.getMessage(), "Could Not Find maddi Versions");
        }
    }

    /** For the tests: the list as shown, and a choice in it. */
    List<VersionItem> versions() {
        List<VersionItem> items = new ArrayList<>();
        for (int i = 0; i < daemonVersion.getItemCount(); i++) items.add(daemonVersion.getItemAt(i));
        return items;
    }

    void select(String version) {
        daemonVersion.setSelectedItem(versions().stream().filter(i -> i.version().equals(version)).findFirst().orElseThrow());
    }

    void offer(List<String> versions) {
        availableVersions = versions;
        fillVersions(selectedVersion());
    }

    /** Download the version and start it once; the page then refuses a version that does not run. */
    private static void prepare(String version, String jdkHome) throws ConfigurationException {
        try {
            ProgressManager.getInstance().<Void, IOException>runProcessWithProgressSynchronously(() -> {
                MaddiDaemonVersions.prepare(version, jdkHome, ProgressManager.getInstance().getProgressIndicator());
                return null;
            }, "Installing maddi " + version, true, null);
        } catch (ProcessCanceledException e) {
            throw new ConfigurationException("Installing maddi " + version + " was cancelled.");
        } catch (IOException e) {
            throw new ConfigurationException("maddi " + version + " cannot be used: " + e.getMessage());
        }
    }

    private String selectedJdkHome() {
        if (unregisteredItem != null && jdkCombo.getSelectedItem() == unregisteredItem) return unregisteredHome;
        Sdk sdk = jdkCombo.getSelectedSdk();
        return sdk == null || sdk.getHomePath() == null ? "" : sdk.getHomePath();
    }

    @Override
    public void disposeUIResources() {
        if (sdksModel != null) sdksModel.disposeUIResources();
        sdksModel = null;
        jdkCombo = null;
        daemonVersion = null;
    }

    private static MaddiSettings.State state() {
        return MaddiSettings.getInstance().getState();
    }

    private static String nullToEmpty(String s) {
        return Objects.requireNonNullElse(s, "");
    }
}
