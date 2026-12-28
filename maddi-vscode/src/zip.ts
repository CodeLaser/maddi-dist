/*
 * maddi: a modification analyzer for duplication detection and immutability.
 * Copyright 2020-2026, CodeLaser BV, https://github.com/CodeLaser/maddi
 * Licensed under the Apache License, Version 2.0: http://www.apache.org/licenses/LICENSE-2.0
 */

import { inflateRawSync } from 'zlib';

/**
 * The files of a zip archive in memory: Node has inflate but no zip reader, and this extension has no run-time
 * dependencies. Only for an archive whose checksum was verified; enough for what Gradle's `distZip` writes (stored or
 * deflated entries, no zip64, no encryption), and anything else is an error.
 */
export function unzip(zip: Buffer, onFile: (name: string, content: () => Buffer) => void): void {
    // the end-of-central-directory record: 22 bytes, then a comment of at most 64 KB
    let end = zip.length - 22;
    while (end >= 0 && zip.readUInt32LE(end) !== 0x06054b50) end--;
    if (end < 0) throw new Error('not a zip archive');
    const count = zip.readUInt16LE(end + 10);
    let at = zip.readUInt32LE(end + 16);
    if (count === 0xffff || at === 0xffffffff) throw new Error('a zip64 archive, which is not supported');
    for (let i = 0; i < count; i++) {
        if (zip.readUInt32LE(at) !== 0x02014b50) throw new Error('a damaged zip archive');
        const method = zip.readUInt16LE(at + 10);
        const compressed = zip.readUInt32LE(at + 20);
        const nameLength = zip.readUInt16LE(at + 28);
        const local = zip.readUInt32LE(at + 42);
        const name = zip.toString('utf8', at + 46, at + 46 + nameLength);
        at += 46 + nameLength + zip.readUInt16LE(at + 30) + zip.readUInt16LE(at + 32);
        if (name.endsWith('/')) continue;
        onFile(name, () => {
            // the local header repeats the name, with an extra field of its own length
            const start = local + 30 + zip.readUInt16LE(local + 26) + zip.readUInt16LE(local + 28);
            const data = zip.subarray(start, start + compressed);
            if (method === 0) return data;
            if (method === 8) return inflateRawSync(data);
            throw new Error(`zip entry ${name} is compressed in an unsupported way (${method})`);
        });
    }
}
