/*
 * maddi: a modification analyzer for duplication detection and immutability.
 * Copyright 2020-2026, CodeLaser BV, https://github.com/CodeLaser/maddi
 * Licensed under the Apache License, Version 2.0: http://www.apache.org/licenses/LICENSE-2.0
 */

import * as path from 'path';
import * as vscode from 'vscode';
import { DaemonChoice, DaemonInstaller, chooseDaemon, tryOut, versionOf } from './daemonInstaller';

/**
 * The user's side of running another maddi version (maddi-dist#8): the command that lists the versions, and the
 * setting it writes, `maddi.daemonVersion`. As in the other plugins, GitHub is asked only when the user asks, and a
 * version is downloaded and started once before the setting names it.
 */
export class DaemonVersions {
    /** What GitHub said when last asked, in this window. */
    private found: string[] = [];
    private picker: vscode.QuickPick<VersionItem> | undefined;

    constructor(private readonly context: vscode.ExtensionContext, private readonly output: vscode.OutputChannel) {}

    /** The daemon the settings ask for. */
    choice(settings: vscode.WorkspaceConfiguration): DaemonChoice {
        return chooseDaemon(settings.get<string>('daemonInstall'), settings.get<string>('daemonVersion'),
            this.bundled(), this.installer());
    }

    /** The list on screen, `> ` before the active item, for the UI tests; undefined: none, or being looked up. */
    shown(): string[] | undefined {
        const picker = this.picker;
        return picker && !picker.busy
            ? picker.items.filter((i) => i.kind !== vscode.QuickPickItemKind.Separator)
                .map((i) => `${picker.activeItems.includes(i) ? '> ' : ''}${i.label} ${i.description ?? ''}`.trim())
            : undefined;
    }

    /** The command: let the user choose, and apply the choice. */
    async choose(): Promise<VersionOutcome> {
        const settings = vscode.workspace.getConfiguration('maddi');
        if (settings.get<string>('daemonInstall')?.trim()) {
            const message = 'maddi.daemonInstall names a daemon directory, which goes before any chosen version. '
                + 'Clear it first.';
            void vscode.window.showWarningMessage(`maddi: ${message}`, 'Open settings').then((answer) => {
                if (answer) void vscode.commands.executeCommand('workbench.action.openSettings', 'maddi.daemonInstall');
            });
            return { error: message };
        }
        const version = await this.pick(settings.get<string>('daemonVersion')?.trim() ?? '');
        return version === undefined ? {} : this.apply(version);
    }

    /**
     * Download `version` unless it is there, see that it runs, and only then put it in the settings; the empty version
     * is the bundled one. On failure the user is told, and the settings stay as they are.
     */
    async apply(version: string): Promise<VersionOutcome> {
        try {
            if (version !== '' && !await this.prepare(version)) return {};
            await store(version);
        } catch (e) {
            const message = `maddi ${version || '(bundled)'} cannot be used: ${e instanceof Error ? e.message : e}`;
            this.output.appendLine(message);
            void vscode.window.showErrorMessage(`${message}. The settings are unchanged.`, 'Show log')
                .then((answer) => { if (answer) this.output.show(); });
            return { error: message };
        }
        const name = version || `${versionOf(this.bundled()) ?? ''} (bundled)`.trim();
        void vscode.window.showInformationMessage(`The next analysis runs on maddi ${name}.`);
        return { version };
    }

    /** False: cancelled. */
    private async prepare(version: string): Promise<boolean> {
        const installer = this.installer();
        const jdkHome = vscode.workspace.getConfiguration('maddi').get<string>('jdkHome')?.trim();
        return vscode.window.withProgress(
            { location: vscode.ProgressLocation.Notification, title: `maddi ${version}`, cancellable: true },
            async (progress, token) => {
                if (!installer.installed(version)) {
                    progress.report({ message: 'downloading' });
                    const abort = new AbortController();
                    token.onCancellationRequested(() => abort.abort());
                    let megabytes = 0;
                    try {
                        const home = await installer.install(version, (bytes) => {
                            if (bytes >> 20 === megabytes) return;
                            megabytes = bytes >> 20;
                            progress.report({ message: `downloading, ${megabytes} MB` });
                        }, abort.signal);
                        this.output.appendLine(`maddi ${version} installed at ${home}`);
                    } catch (e) {
                        if (token.isCancellationRequested) return false;
                        throw e;
                    }
                }
                // without a JDK there is nothing to try it on: the first analysis asks for one
                if (jdkHome && !token.isCancellationRequested) {
                    progress.report({ message: 'starting it once' });
                    await tryOut(installer.homeFor(version), jdkHome, (line) => this.output.appendLine(line));
                }
                return !token.isCancellationRequested;
            });
    }

    /** The version picked, empty for the bundled one; undefined when the user leaves the list. */
    private pick(selected: string): Promise<string | undefined> {
        const picker = vscode.window.createQuickPick<VersionItem>();
        const abort = new AbortController();
        const fill = () => {
            const offers = this.installer().offers(versionOf(this.bundled()), this.found, selected);
            const versions: VersionItem[] = offers.map((offer) => ({
                version: offer.version, label: offer.label, description: offer.state,
                detail: offer.version === selected ? 'in use' : undefined,
            }));
            picker.items = [...versions, { label: '', kind: vscode.QuickPickItemKind.Separator },
                { label: 'Find Versions', description: 'ask GitHub which releases can be downloaded' }];
            picker.activeItems = versions.filter((item) => item.version === selected);
        };
        picker.title = 'maddi version';
        picker.placeholder = 'The version of the analyzer to run';
        fill();
        this.picker = picker;
        return new Promise<string | undefined>((resolve) => {
            picker.onDidAccept(async () => {
                const item = picker.selectedItems[0];
                if (!item || picker.busy) return;
                if (item.version !== undefined) {
                    resolve(item.version);
                    picker.hide();
                    return;
                }
                picker.busy = true;
                try {
                    this.found = await this.installer().available(abort.signal);
                    if (abort.signal.aborted) return;
                    picker.placeholder = this.found.length > 0 ? 'The version of the analyzer to run'
                        : 'No release has a version to download yet';
                    fill();
                } catch (e) {
                    if (abort.signal.aborted) return;
                    void vscode.window.showErrorMessage(`maddi: ${e instanceof Error ? e.message : e}`);
                } finally {
                    if (!abort.signal.aborted) picker.busy = false;
                }
            });
            picker.onDidHide(() => {
                abort.abort();
                this.picker = undefined;
                picker.dispose();
                resolve(undefined); // no effect after a choice
            });
            picker.show();
        });
    }

    private bundled(): string {
        return path.join(this.context.extensionPath, 'daemon');
    }

    private installer(): DaemonInstaller {
        // MADDI_RELEASES, to try a release before it is published: a directory laid out as DaemonInstaller says
        return new DaemonInstaller(path.join(this.context.globalStorageUri.fsPath, 'daemon'),
            process.env.MADDI_RELEASES?.trim() || undefined);
    }
}

/** How choosing a version ended: neither field when the user cancelled. */
export interface VersionOutcome {
    version?: string;
    error?: string;
}

interface VersionItem extends vscode.QuickPickItem {
    /** Undefined: not a version, but the request to find them. */
    version?: string;
}

/** In the workspace's settings when they name a version, as those go first; else in the user's. */
async function store(version: string): Promise<void> {
    const settings = vscode.workspace.getConfiguration('maddi');
    const at = settings.inspect<string>('daemonVersion');
    if (at?.workspaceValue !== undefined) {
        // the empty version must hide the user's own, if there is one
        await settings.update('daemonVersion', version || (at.globalValue ? '' : undefined),
            vscode.ConfigurationTarget.Workspace);
    } else {
        await settings.update('daemonVersion', version || undefined, vscode.ConfigurationTarget.Global);
    }
}
