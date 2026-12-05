/*
 * maddi: a modification analyzer for duplication detection and immutability.
 * Copyright 2020-2026, CodeLaser BV, https://github.com/CodeLaser/maddi
 * Licensed under the Apache License, Version 2.0: http://www.apache.org/licenses/LICENSE-2.0
 */

import * as path from 'path';
import { AnalyzeConfig } from './analysisModel';

/**
 * A C# project as the daemon's C# front end takes it: one source root, the project's directory, which the front end
 * recognises by its `.csproj` and exports as MSBuild loads it (references, preprocessor symbols, target framework).
 * There is no jdt.ls here and nothing to compile first; the front end itself is loaded by the daemon from the
 * directory `maddi.frontEnds` names (`-Dmaddi.frontends`).
 *
 * One project per run: the daemon builds each project's library types itself, so two projects in one run would each
 * bring their own copy. The project chosen is the one holding the file in the active editor, else the first.
 *
 * Like configBuilder, no `vscode` import: unit-tested without an extension host.
 */

/** The project of the deepest directory holding `activeFile`; else the first by path; undefined when there are none. */
export function chooseProject(projects: string[], activeFile?: string): string | undefined {
    const sorted = [...projects].sort();
    if (activeFile) {
        const holding = sorted
            .filter((p) => isWithin(activeFile, path.dirname(p)))
            .sort((a, b) => path.dirname(b).length - path.dirname(a).length);
        if (holding.length > 0) return holding[0];
    }
    return sorted[0];
}

function isWithin(file: string, dir: string): boolean {
    const relative = path.relative(dir, file);
    return relative.length > 0 && !relative.startsWith('..') && !path.isAbsolute(relative);
}

export interface CSharpOptions {
    jdkHome: string;
    warnNearMisses: boolean;
    closedWorld: boolean;
}

/** The analysis request for one project: its directory as the one source root, named after the project. */
export function csharpConfig(projectFile: string, options: CSharpOptions): AnalyzeConfig {
    const directory = path.dirname(projectFile);
    return {
        workingDirectory: directory,
        // maddi itself runs on a JDK and preloads java.base whatever the language: the CST's own types live there
        sdkHome: options.jdkHome,
        sourceEncoding: 'UTF-8',
        jmods: ['java.base'],
        sources: [{ name: path.basename(projectFile, '.csproj'), path: directory, test: false }],
        classpath: [],
        restrictToPackages: [],
        parallel: false,
        warnNearMisses: options.warnNearMisses,
        closedWorld: options.closedWorld,
    };
}
