/*
 * maddi: a modification analyzer for duplication detection and immutability.
 * Copyright 2020-2026, CodeLaser BV, https://github.com/CodeLaser/maddi
 * Licensed under the Apache License, Version 2.0: http://www.apache.org/licenses/LICENSE-2.0
 */

import { createHash } from 'crypto';
import * as fs from 'fs';
import * as https from 'https';
import * as path from 'path';
import { fileURLToPath, pathToFileURL } from 'url';
import { openClient } from './daemonClient';
import { killDaemon, launchDaemon, launchFilePath, parseLaunchFile } from './daemonLauncher';
import { unzip } from './zip';

/**
 * Another maddi version than the bundled one (maddi-dist#8): the port of `DaemonChoice` and `DaemonInstaller` in
 * maddi-ide-client, which the IntelliJ and Eclipse plugins share. The releases, the zip's layout and the installed
 * directory are the same; change them together.
 */

/** Which daemon to run. `problem`: why the choice cannot be honoured; never silently another daemon. */
export interface DaemonChoice {
    installDir: string;
    source: 'override' | 'chosen' | 'bundled';
    version?: string;
    problem?: string;
    /** The problem is only that the chosen version is not installed. */
    downloadable?: boolean;
}

/** The directory the user names, else the version the user chose, else the bundled daemon. */
export function chooseDaemon(override: string | undefined, chosen: string | undefined, bundled: string,
                             installer: DaemonInstaller): DaemonChoice {
    const dir = override?.trim();
    if (dir) {
        return {
            installDir: dir, source: 'override', version: versionOf(dir),
            // Say which setting to change: an override that holds no daemon is a stale setting, not a broken install
            problem: fs.existsSync(launchFilePath(dir)) ? undefined
                : `maddi.daemonInstall is set to ${dir}, which holds no maddi daemon (no ${path.relative(dir,
                    launchFilePath(dir))}). Clear the setting to use the daemon bundled with the extension, or point `
                  + 'it at a daemon distribution (the directory containing bin/ and lib/).',
        };
    }
    const version = chosen?.trim();
    if (version) {
        if (!isVersion(version)) {
            return { installDir: '', source: 'chosen', version, problem: 'that is not a maddi version' };
        }
        const installed = installer.installed(version);
        return {
            installDir: installer.homeFor(version), source: 'chosen', version,
            problem: installed ? undefined : 'it is not installed', downloadable: !installed,
        };
    }
    return {
        installDir: bundled, source: 'bundled', version: versionOf(bundled),
        problem: fs.existsSync(launchFilePath(bundled)) ? undefined
            : `the daemon bundled with the extension is missing from ${bundled}. Reinstall the extension, or set `
              + 'maddi.daemonInstall to a daemon distribution.',
    };
}

/** A version in the list the user chooses from; the empty one is the extension's own. */
export interface Offer {
    version: string;
    label: string;
    state: string;
}

const RELEASES = 'https://api.github.com/repos/CodeLaser/maddi/releases?per_page=100';
const DOWNLOADS = 'https://github.com/CodeLaser/maddi/releases/download';
/** Written last into an installed directory: without it, the directory is not complete. */
const COMPLETE_MARKER = '.complete';
// the texts we must hand on with the libraries
const NOTICES = ['LICENSE', 'NOTICE', 'THIRD-PARTY.txt'];

export class DaemonInstaller {
    private readonly releases: string;
    private readonly downloads: string;

    /**
     * @param cacheRoot     a directory the installer owns; each version gets `daemon-<version>/` in it
     * @param localReleases to try a daemon before it is published, a local copy of the releases: `releases.json`, in
     *                      the form of GitHub's list, and `v<version>/maddi-daemon-<version>.zip` with its checksum
     */
    constructor(private readonly cacheRoot: string, localReleases?: string) {
        this.releases = localReleases ? pathToFileURL(path.join(localReleases, 'releases.json')).href : RELEASES;
        this.downloads = localReleases ? pathToFileURL(localReleases).href : DOWNLOADS;
    }

    /** The versions that can be downloaded, newest first. Asks GitHub, so only on the user's request. */
    async available(signal?: AbortSignal): Promise<string[]> {
        let list: any;
        try {
            list = JSON.parse((await read(this.releases, signal)).toString('utf8'));
        } catch (e) {
            throw new Error(`cannot read the list of maddi releases at ${this.releases}: ${messageOf(e)}`);
        }
        if (!Array.isArray(list)) throw new Error(`no list of maddi releases at ${this.releases}`);
        const versions: string[] = [];
        for (const release of list) {
            const version = String(release.tag_name ?? '').replace(/^v/, '');
            if (!/^[0-9]/.test(version) || !isVersion(version) || release.draft || release.prerelease) continue;
            const assets = new Set((release.assets ?? []).map((asset: any) => asset.name));
            const zip = `maddi-daemon-${version}.zip`;
            if (assets.has(zip) && assets.has(`${zip}.sha256`)) versions.push(version);
        }
        return versions.sort(compareVersions).reverse();
    }

    /** The directory for a version, whether or not it is installed. */
    homeFor(version: string): string {
        if (!isVersion(version)) throw new Error(`not a maddi version: ${version}`);
        return path.join(this.cacheRoot, `daemon-${version}`);
    }

    /** Whether the daemon of `version` is there, completely. */
    installed(version: string): boolean {
        const home = this.homeFor(version);
        return fs.existsSync(path.join(home, COMPLETE_MARKER)) && holdsDaemon(home);
    }

    /** The versions installed, newest first. */
    installedVersions(): string[] {
        if (!fs.existsSync(this.cacheRoot)) return [];
        return fs.readdirSync(this.cacheRoot)
            .filter((name) => /^daemon-[0-9][0-9A-Za-z.+]*$/.test(name)) // not a staging directory
            .map((name) => name.substring('daemon-'.length))
            .filter((version) => this.installed(version))
            .sort(compareVersions).reverse();
    }

    /**
     * What the user chooses from: the bundled version, then the installed and the `available` ones, newest first; and
     * `selected`, also when it is gone, as the user is to see what is set.
     */
    offers(bundled: string | undefined, available: string[], selected: string): Offer[] {
        const installed = this.installedVersions();
        const versions = new Set([...installed, ...available]);
        if (bundled) versions.delete(bundled);
        if (selected) versions.add(selected);
        return [
            { version: '', label: 'Bundled', state: bundled ?? '' },
            ...[...versions].sort(compareVersions).reverse().map((version) => ({
                version, label: version,
                state: installed.includes(version) ? 'installed'
                    : available.includes(version) ? 'to download' : 'not installed',
            })),
        ];
    }

    /**
     * Download and install the daemon of a release, which must match the SHA-256 published beside it. Kept are the
     * launch description, the jars of `lib/` and the licence texts, each under its own name, so no entry can write
     * outside the target; the target appears only when it is complete.
     *
     * @param onBytes progress, in bytes read so far
     */
    async install(version: string, onBytes?: (bytes: number) => void, signal?: AbortSignal): Promise<string> {
        const home = this.homeFor(version);
        const url = `${this.downloads}/v${version}/maddi-daemon-${version}.zip`;
        const what = `the maddi ${version} daemon at ${url}`;
        let checksum: string;
        let zip: Buffer;
        try {
            checksum = (await read(`${url}.sha256`, signal)).toString('latin1').trim().split(/\s+/)[0];
            zip = await read(url, signal, onBytes);
        } catch (e) {
            throw e instanceof NotFound ? new Error(`no ${what.substring(4)} (or no checksum published beside it)`) : e;
        }
        if (!/^[0-9a-fA-F]{64}$/.test(checksum)) throw new Error(`the checksum at ${url}.sha256 is not a SHA-256`);
        const actual = createHash('sha256').update(zip).digest('hex');
        if (actual !== checksum.toLowerCase()) {
            throw new Error(`${what} does not match its published SHA-256 (expected ${checksum}, got ${actual}); `
                + 'nothing was installed');
        }
        fs.mkdirSync(this.cacheRoot, { recursive: true });
        const staging = fs.mkdtempSync(`${home}-`);
        try {
            unzip(zip, (name, content) => {
                const relative = targetOf(name);
                if (relative === undefined) return;
                const file = path.join(staging, relative);
                fs.mkdirSync(path.dirname(file), { recursive: true });
                fs.writeFileSync(file, content());
            });
            if (!holdsDaemon(staging)) {
                throw new Error(`${what} is not a maddi daemon distribution (it needs bin/maddi-ide-daemon.launch and `
                    + 'the jars that file names, under lib/)');
            }
            fs.writeFileSync(path.join(staging, COMPLETE_MARKER), `${version}\n`);
            fs.rmSync(home, { recursive: true, force: true });
            fs.renameSync(staging, home);
            return home;
        } finally {
            fs.rmSync(staging, { recursive: true, force: true });
        }
    }
}

/**
 * Start the daemon in `installDir` once, and stop it: whether it runs on this JDK and speaks this client's protocol,
 * found out before the version is chosen rather than at the next analysis.
 */
export async function tryOut(installDir: string, jdkHome: string, log?: (line: string) => void): Promise<void> {
    const handle = await launchDaemon({ installDir, jdkHome, maxHeapMb: 512, log });
    try {
        (await openClient(handle.port, 30_000)).client.dispose();
    } finally {
        killDaemon(handle);
    }
}

/** The version of the daemon distribution in `installDir`, read off its own jar's name. */
export function versionOf(installDir: string): string | undefined {
    try {
        for (const jar of fs.readdirSync(path.join(installDir, 'lib'))) {
            const match = /^maddi-ide-daemon-(.+)\.jar$/.exec(jar);
            if (match) return match[1];
        }
    } catch {
        // no such directory: no version
    }
    return undefined;
}

/** By number, part by part: 0.9.10 comes after 0.9.9. */
export function compareVersions(a: string, b: string): number {
    const as = a.split(/[.+-]/);
    const bs = b.split(/[.+-]/);
    for (let i = 0; i < Math.min(as.length, bs.length); i++) {
        const numbers = /^\d+$/.test(as[i]) && /^\d+$/.test(bs[i]);
        const c = numbers ? Number(as[i]) - Number(bs[i]) : as[i] < bs[i] ? -1 : as[i] > bs[i] ? 1 : 0;
        if (c !== 0) return c;
    }
    return as.length - bs.length;
}

/** The version becomes part of a path and of a URL. */
function isVersion(version: string): boolean {
    return /^[0-9A-Za-z][0-9A-Za-z.+-]*$/.test(version);
}

/** `<top>/bin/<launch file>`, `<top>/lib/X.jar` and `<top>/LICENSE`, without the top directory. */
function targetOf(name: string): string | undefined {
    const segments = name.split('/');
    if (name.includes('\\')) return undefined;
    const file = segments[segments.length - 1];
    if (segments.length === 2) return NOTICES.includes(file) ? file : undefined;
    if (segments.length !== 3) return undefined;
    const wanted = segments[1] === 'bin' ? file === path.basename(launchFilePath(''))
        : segments[1] === 'lib' && file.endsWith('.jar');
    return wanted ? path.join(segments[1], file) : undefined;
}

function holdsDaemon(home: string): boolean {
    try {
        const file = launchFilePath(home);
        return parseLaunchFile(fs.readFileSync(file, 'utf8'), file).jars
            .every((jar) => fs.existsSync(path.join(home, 'lib', jar)));
    } catch {
        return false;
    }
}

class NotFound extends Error {}

/**
 * What is at a `file:` or `https:` URL. Through `https` and not `fetch`: that is what VS Code makes follow the user's
 * proxy settings in every version this extension supports.
 */
async function read(url: string, signal?: AbortSignal, onBytes?: (bytes: number) => void,
                    redirects = 5): Promise<Buffer> {
    if (url.startsWith('file:')) {
        const file = fileURLToPath(url);
        if (!fs.existsSync(file)) throw new NotFound(`nothing at ${url}`);
        return fs.promises.readFile(file, { signal });
    }
    // https only, also after a redirect: `https.get` refuses any other protocol
    return new Promise((resolve, reject) => {
        const request = https.get(url, { signal, headers: { 'User-Agent': 'maddi-vscode' } }, (response) => {
            const status = response.statusCode ?? 0;
            if (status >= 300 && status < 400 && response.headers.location && redirects > 0) {
                response.resume();
                read(new URL(response.headers.location, url).href, signal, onBytes, redirects - 1)
                    .then(resolve, reject);
                return;
            }
            if (status !== 200) {
                response.resume();
                reject(status === 404 ? new NotFound(`nothing at ${url}`)
                    : new Error(`${new URL(url).host} answered ${status} ${response.statusMessage ?? ''}`.trim()));
                return;
            }
            const chunks: Buffer[] = [];
            let bytes = 0;
            response.on('data', (chunk: Buffer) => {
                chunks.push(chunk);
                bytes += chunk.length;
                onBytes?.(bytes);
            });
            response.on('end', () => resolve(Buffer.concat(chunks)));
            response.on('error', reject);
        });
        request.setTimeout(60_000, () => request.destroy(new Error(`${new URL(url).host} does not answer`)));
        request.on('error', reject);
    });
}

function messageOf(e: unknown): string {
    return e instanceof Error ? e.message : String(e);
}
