/*
 * maddi: a modification analyzer for duplication detection and immutability.
 * Copyright 2020-2026, CodeLaser BV, https://github.com/CodeLaser/maddi
 * Licensed under the Apache License, Version 2.0: http://www.apache.org/licenses/LICENSE-2.0
 */

import * as assert from 'assert';
import { test } from 'node:test';
import { chooseProject, chooseSolutionOrProject, csharpConfig } from '../csharpProject';

/** Which C# project a run analyses, and the request the daemon's C# front end takes for it. */

test('the project holding the active file, the deepest', () => {
    const projects = ['/w/src/Lib/Lib.csproj', '/w/test/Lib.Tests/Lib.Tests.csproj', '/w/src/Lib/Inner/Inner.csproj'];
    assert.strictEqual(chooseProject(projects, '/w/test/Lib.Tests/Tests.cs'), '/w/test/Lib.Tests/Lib.Tests.csproj');
    assert.strictEqual(chooseProject(projects, '/w/src/Lib/Inner/A.cs'), '/w/src/Lib/Inner/Inner.csproj');
    assert.strictEqual(chooseProject(projects, '/w/src/Lib/B.cs'), '/w/src/Lib/Lib.csproj');
});

test('else the first by path, else none', () => {
    assert.strictEqual(chooseProject(['/w/b/B.csproj', '/w/a/A.csproj'], '/elsewhere/X.cs'), '/w/a/A.csproj');
    assert.strictEqual(chooseProject(['/w/b/B.csproj', '/w/a/A.csproj']), '/w/a/A.csproj');
    assert.strictEqual(chooseProject([]), undefined);
});

test('a solution before a project', () => {
    const solutions = ['/w/All.sln', '/w/test/Tests.slnx'];
    const projects = ['/w/src/Lib/Lib.csproj'];
    assert.strictEqual(chooseSolutionOrProject(solutions, projects, '/w/src/Lib/A.cs'), '/w/All.sln');
    assert.strictEqual(chooseSolutionOrProject(solutions, projects, '/w/test/T.cs'), '/w/test/Tests.slnx');
    assert.strictEqual(chooseSolutionOrProject([], projects, '/w/src/Lib/A.cs'), '/w/src/Lib/Lib.csproj');
    assert.strictEqual(chooseSolutionOrProject([], []), undefined);
    assert.deepStrictEqual(csharpConfig('/w/All.sln', { jdkHome: '/jdk', warnNearMisses: false, closedWorld: true })
        .sources, [{ name: 'All', path: '/w', test: false }]);
});

test('one source root, the project directory', () => {
    const config = csharpConfig('/w/src/Lib/Lib.csproj', { jdkHome: '/jdk', warnNearMisses: false, closedWorld: true });
    assert.strictEqual(config.workingDirectory, '/w/src/Lib');
    assert.deepStrictEqual(config.sources, [{ name: 'Lib', path: '/w/src/Lib', test: false }]);
    assert.deepStrictEqual(config.classpath, []);
    assert.strictEqual(config.sdkHome, '/jdk');
    assert.strictEqual(config.closedWorld, true);
    assert.strictEqual(config.moduleSourceSets, undefined);
});
