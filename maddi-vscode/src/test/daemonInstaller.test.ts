/*
 * maddi: a modification analyzer for duplication detection and immutability.
 * Copyright 2020-2026, CodeLaser BV, https://github.com/CodeLaser/maddi
 * Licensed under the Apache License, Version 2.0: http://www.apache.org/licenses/LICENSE-2.0
 */

import * as assert from 'node:assert';
import * as fs from 'node:fs';
import * as os from 'node:os';
import * as path from 'node:path';
import { test } from 'node:test';
import { DaemonInstaller, chooseDaemon, compareVersions, versionOf } from '../daemonInstaller';
import { publish } from './releases';

/** Another maddi version than the bundled one (maddi-dist#8), from a local copy of the releases. */

function daemonFiles(version: string): Map<string, Buffer> {
    return new Map([
        ['maddi-daemon/bin/maddi-ide-daemon.launch',
            Buffer.from(`main=x.Main\nlib=maddi-ide-daemon-${version}.jar\nlib=other.jar\n`)],
        ['maddi-daemon/bin/maddi-ide-daemon.bat', Buffer.from('not kept')],
        [`maddi-daemon/lib/maddi-ide-daemon-${version}.jar`, Buffer.from('jar')],
        ['maddi-daemon/lib/other.jar', Buffer.from('other')],
        ['maddi-daemon/LICENSE', Buffer.from('the licence')],
    ]);
}

function withInstaller(body: (installer: DaemonInstaller, releases: string, cache: string) => Promise<void>) {
    return async () => {
        const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'maddi installer ')); // a space, as in user names
        try {
            const releases = path.join(dir, 'releases');
            const cache = path.join(dir, 'cache');
            fs.mkdirSync(releases);
            await body(new DaemonInstaller(cache, releases), releases, cache);
        } finally {
            fs.rmSync(dir, { recursive: true, force: true });
        }
    };
}

test('finds, installs and lists versions', withInstaller(async (installer, releases, cache) => {
    for (const v of ['0.9.9', '0.9.10', '0.9.8']) publish(releases, v, daemonFiles(v));
    const available = await installer.available();
    assert.deepStrictEqual(available, ['0.9.10', '0.9.9', '0.9.8']);
    assert.strictEqual(installer.installed('0.9.9'), false);

    let bytes = 0;
    const home = await installer.install('0.9.9', (n) => { bytes = n; });
    assert.strictEqual(bytes, 0, 'no progress from a local file');
    assert.strictEqual(home, path.join(cache, 'daemon-0.9.9'));
    assert.strictEqual(versionOf(home), '0.9.9');
    assert.strictEqual(fs.readFileSync(path.join(home, 'LICENSE'), 'utf8'), 'the licence');
    assert.deepStrictEqual(fs.readdirSync(path.join(home, 'bin')), ['maddi-ide-daemon.launch']);
    assert.deepStrictEqual(fs.readdirSync(cache), ['daemon-0.9.9'], 'no staging directory is left');
    assert.deepStrictEqual(installer.installedVersions(), ['0.9.9']);

    // the bundled version is not offered twice; one that is set and gone is still shown
    assert.deepStrictEqual(installer.offers('0.9.8', available, '0.9.7').map((o) => `${o.version}:${o.state}`),
        [':0.9.8', '0.9.10:to download', '0.9.9:installed', '0.9.7:not installed']);
}));

test('lists only published releases that have a daemon', withInstaller(async (installer, releases) => {
    const assets = (v: string) => [{ name: `maddi-daemon-${v}.zip` }, { name: `maddi-daemon-${v}.zip.sha256` }];
    fs.writeFileSync(path.join(releases, 'releases.json'), JSON.stringify([
        { tag_name: 'v1.0.0', assets: assets('1.0.0'), draft: true },
        { tag_name: 'v1.0.1', assets: assets('1.0.1'), prerelease: true },
        { tag_name: 'v0.9.7', assets: [{ name: 'maddi-cli-0.9.7.zip' }] },
        { tag_name: 'v0.9.8', assets: assets('0.9.8').slice(0, 1) },
        { tag_name: 'v0/../9', assets: assets('0/../9') },
        { tag_name: 'v0.9.9', assets: assets('0.9.9') },
    ]));
    assert.deepStrictEqual(await installer.available(), ['0.9.9']);
    fs.writeFileSync(path.join(releases, 'releases.json'), 'not json');
    await assert.rejects(installer.available(), /cannot read the list of maddi releases/);
}));

test('installs nothing that is damaged, incomplete or absent', withInstaller(async (installer, releases, cache) => {
    publish(releases, '1.0', daemonFiles('1.0'));
    const zip = path.join(releases, 'v1.0', 'maddi-daemon-1.0.zip');
    fs.appendFileSync(zip, 'x');
    await assert.rejects(installer.install('1.0'), /does not match its published SHA-256/);

    const incomplete = daemonFiles('1.1');
    incomplete.delete('maddi-daemon/lib/other.jar');
    publish(releases, '1.1', incomplete);
    await assert.rejects(installer.install('1.1'), /is not a maddi daemon distribution/);

    await assert.rejects(installer.install('1.2'), /^Error: no maddi 1\.2 daemon at/);
    await assert.rejects(installer.install('../1.2'), /not a maddi version/);
    assert.deepStrictEqual(installer.installedVersions(), []);
    assert.deepStrictEqual(fs.existsSync(cache) ? fs.readdirSync(cache) : [], []);
}));

test('an entry cannot write outside the target', withInstaller(async (installer, releases, cache) => {
    const files = daemonFiles('1.0');
    files.set('maddi-daemon/lib/../../../evil.jar', Buffer.from('evil'));
    files.set('../lib/..\\..\\evil.jar', Buffer.from('evil'));
    files.set('/lib/evil.jar', Buffer.from('kept under its own name'));
    publish(releases, '1.0', files);
    const home = await installer.install('1.0');
    assert.deepStrictEqual(fs.readdirSync(path.join(home, 'lib')).sort(),
        ['evil.jar', 'maddi-ide-daemon-1.0.jar', 'other.jar']);
    assert.deepStrictEqual(fs.readdirSync(cache), ['daemon-1.0']);
    assert.deepStrictEqual(fs.readdirSync(path.dirname(cache)).sort(), ['cache', 'releases']);
}));

test('the choice: override, chosen, bundled; never silently another', withInstaller(async (installer, releases) => {
    publish(releases, '1.0', daemonFiles('1.0'));
    const bundled = path.join(releases, 'no-bundle');
    assert.match(chooseDaemon('', '', bundled, installer).problem ?? '', /bundled with the extension is missing/);

    const missing = chooseDaemon('', '1.0', bundled, installer);
    assert.deepStrictEqual([missing.source, missing.version, missing.problem, missing.downloadable],
        ['chosen', '1.0', 'it is not installed', true]);
    const home = await installer.install('1.0');
    const chosen = chooseDaemon(' ', ' 1.0 ', bundled, installer);
    assert.deepStrictEqual([chosen.installDir, chosen.problem], [home, undefined]);

    const bad = chooseDaemon('', '../../x', bundled, installer);
    assert.deepStrictEqual([bad.problem, bad.downloadable], ['that is not a maddi version', undefined]);

    const override = chooseDaemon(home, '2.0', bundled, installer);
    assert.deepStrictEqual([override.source, override.version, override.problem], ['override', '1.0', undefined]);
    assert.match(chooseDaemon('/nowhere', '1.0', bundled, installer).problem ?? '', /maddi\.daemonInstall is set to/);
}));

test('versions compare by number', () => {
    assert.ok(compareVersions('0.9.10', '0.9.9') > 0);
    assert.ok(compareVersions('0.9', '0.9.1') < 0);
    assert.strictEqual(compareVersions('0.9.8', '0.9.8'), 0);
});
