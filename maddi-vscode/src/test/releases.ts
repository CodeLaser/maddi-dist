/*
 * maddi: a modification analyzer for duplication detection and immutability.
 * Copyright 2020-2026, CodeLaser BV, https://github.com/CodeLaser/maddi
 * Licensed under the Apache License, Version 2.0: http://www.apache.org/licenses/LICENSE-2.0
 */

import { createHash } from 'crypto';
import * as fs from 'fs';
import * as path from 'path';
import { deflateRawSync } from 'zlib';

/** A local copy of the releases for the tests, as `DaemonInstaller` reads it (MADDI_RELEASES). */
export function publish(releases: string, version: string, files: Map<string, Buffer>): void {
    const dir = path.join(releases, `v${version}`);
    fs.mkdirSync(dir, { recursive: true });
    const name = `maddi-daemon-${version}.zip`;
    const content = zip(files);
    fs.writeFileSync(path.join(dir, name), content);
    fs.writeFileSync(path.join(dir, `${name}.sha256`),
        `${createHash('sha256').update(content).digest('hex')}  ${name}\n`);
    const list = path.join(releases, 'releases.json');
    const published = fs.existsSync(list) ? JSON.parse(fs.readFileSync(list, 'utf8')) : [];
    published.push({ tag_name: `v${version}`, assets: [{ name }, { name: `${name}.sha256` }] });
    fs.writeFileSync(list, JSON.stringify(published));
}

/** A zip of `files`: jars stored, the rest deflated. The CRCs are 0, which our own reader does not look at. */
export function zip(files: Map<string, Buffer>): Buffer {
    const parts: Buffer[] = [];
    const directory: Buffer[] = [];
    let offset = 0;
    for (const [file, content] of files) {
        const name = Buffer.from(file);
        const stored = file.endsWith('.jar');
        const data = stored ? content : deflateRawSync(content);
        const local = Buffer.alloc(30);
        local.writeUInt32LE(0x04034b50, 0);
        local.writeUInt16LE(stored ? 0 : 8, 8);
        local.writeUInt32LE(data.length, 18);
        local.writeUInt32LE(content.length, 22);
        local.writeUInt16LE(name.length, 26);
        const central = Buffer.alloc(46);
        central.writeUInt32LE(0x02014b50, 0);
        central.writeUInt16LE(stored ? 0 : 8, 10);
        central.writeUInt32LE(data.length, 20);
        central.writeUInt32LE(content.length, 24);
        central.writeUInt16LE(name.length, 28);
        central.writeUInt32LE(offset, 42);
        parts.push(local, name, data);
        directory.push(central, name);
        offset += local.length + name.length + data.length;
    }
    const end = Buffer.alloc(22);
    end.writeUInt32LE(0x06054b50, 0);
    end.writeUInt16LE(files.size, 8);
    end.writeUInt16LE(files.size, 10);
    end.writeUInt32LE(Buffer.concat(directory).length, 12);
    end.writeUInt32LE(offset, 16);
    return Buffer.concat([...parts, ...directory, end]);
}
