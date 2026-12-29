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
package io.codelaser.maddi.ide.daemon;

import static io.codelaser.maddi.ide.daemon.DaemonAnalysisFixture.analyzeAll;
import static io.codelaser.maddi.ide.daemon.DaemonAnalysisFixture.displayFor;
import static io.codelaser.maddi.ide.daemon.DaemonAnalysisFixture.finding;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * -Dmaddi.daemon.warm: a second request with the same configuration re-analyses what changed on the state the first
 * left, and must say what a cold run of the same files says. The cold run is the oracle.
 */
public class TestIncrementalReanalysis {

    private static final String BOX = """
            package x;
            public class Box {
                private int n;
                public int get() { return n; }
            }
            """;
    private static final String BOX_MODIFYING = """
            package x;
            public class Box {
                private int n;
                public int get() { return n++; }
            }
            """;
    private static final String USER = """
            package x;
            public class User {
                int twice(Box b) { return b.get() * 2; }
            }
            """;
    // a contract violation in a type no edit touches: its finding must survive an incremental run
    private static final String BAD = """
            package x;
            import io.codelaser.maddi.annotation.Container;
            class Mutable {
                private int value;
                void set(int v) { this.value = v; }
            }
            @Container
            interface HasAdd {
                void add(Mutable m);
            }
            class BadImpl implements HasAdd {
                @Override
                public void add(Mutable m) { m.set(3); }
            }
            """;

    /* every element's display annotations, by element */
    private static Map<String, List<String>> annotations(DaemonProtocol.Result r) {
        Map<String, List<String>> map = new TreeMap<>();
        r.elementAnnotations().forEach(e -> map.put(e.kind() + " " + e.fqn(),
                e.displayAnnotations().stream().sorted().toList()));
        return map;
    }

    private static List<String> findings(DaemonProtocol.Result r) {
        return r.findings().stream().map(f -> f.category() + " " + f.uri() + ":" + f.beginLine() + " " + f.message())
                .sorted().toList();
    }

    @DisplayName("an edit is re-analysed incrementally, and says what a cold run says")
    @Test
    public void editEqualsCold(@TempDir Path warmDir, @TempDir Path coldDir) throws Exception {
        WarmAnalysisService service = new WarmAnalysisService(null, true);
        DaemonProtocol.Result first = analyzeAll(warmDir, Map.of("x/Box.java", BOX, "x/User.java", USER,
                "x/Bad.java", BAD), service, false);
        assertNotEquals(DaemonProtocol.OUTCOME_INCREMENTAL, first.outcome());
        assertTrue(displayFor(first, "METHOD", "Box.get").contains("@NotModified"),
                () -> "Box.get: " + displayFor(first, "METHOD", "Box.get"));
        assertTrue(finding(first, "contract-violation").isPresent());

        DaemonProtocol.Result second = analyzeAll(warmDir, Map.of("x/Box.java", BOX_MODIFYING), service, false);
        assertEquals(DaemonProtocol.OUTCOME_INCREMENTAL, second.outcome());
        assertTrue(displayFor(second, "METHOD", "Box.get").contains("@Modified"),
                () -> "Box.get: " + displayFor(second, "METHOD", "Box.get"));
        assertTrue(finding(second, "contract-violation").isPresent(), "the untouched type keeps its finding");

        DaemonProtocol.Result cold = analyzeAll(coldDir, Map.of("x/Box.java", BOX_MODIFYING, "x/User.java", USER,
                "x/Bad.java", BAD), new WarmAnalysisService(null, false), false);
        assertEquals(annotations(cold).toString().replace(coldDir.toString(), "DIR"),
                annotations(second).toString().replace(warmDir.toString(), "DIR"));
        assertEquals(findings(cold).toString().replace(coldDir.toUri().toString(), "DIR/"),
                findings(second).toString().replace(warmDir.toUri().toString(), "DIR/"));

        // and back: the edit undone
        DaemonProtocol.Result third = analyzeAll(warmDir, Map.of("x/Box.java", BOX), service, false);
        assertEquals(DaemonProtocol.OUTCOME_INCREMENTAL, third.outcome());
        assertEquals(annotations(first), annotations(third));
        assertEquals(findings(first), findings(third));
    }

    // the same summary as BOX: what User sees of Box does not move
    private static final String BOX_REWRITTEN = """
            package x;
            public class Box {
                private int n;
                public int get() { int m = n; return m; }
            }
            """;

    @DisplayName("an edit its dependents cannot see: the early cutoff stops at the changed type")
    @Test
    public void earlyCutoff(@TempDir Path warmDir, @TempDir Path coldDir) throws Exception {
        WarmAnalysisService service = new WarmAnalysisService(null, true);
        analyzeAll(warmDir, Map.of("x/Box.java", BOX, "x/User.java", USER, "x/Bad.java", BAD), service, false);

        DaemonProtocol.Result second = analyzeAll(warmDir, Map.of("x/Box.java", BOX_REWRITTEN), service, false);
        assertEquals(DaemonProtocol.OUTCOME_INCREMENTAL, second.outcome());
        int scope = service.lastIncrementalScope();
        assertTrue(scope >= 0, "the cutoff held, no cold fallback");
        assertTrue(scope <= 4, () -> "only Box's elements were analysed, not " + scope);
        assertTrue(finding(second, "contract-violation").isPresent(), "the untouched type keeps its finding");

        DaemonProtocol.Result cold = analyzeAll(coldDir, Map.of("x/Box.java", BOX_REWRITTEN, "x/User.java", USER,
                "x/Bad.java", BAD), new WarmAnalysisService(null, false), false);
        assertEquals(annotations(cold).toString().replace(coldDir.toString(), "DIR"),
                annotations(second).toString().replace(warmDir.toString(), "DIR"));
        assertEquals(findings(cold).toString().replace(coldDir.toUri().toString(), "DIR/"),
                findings(second).toString().replace(warmDir.toUri().toString(), "DIR/"));
    }

    private static final String COUNTER = """
            package x;
            public class Counter {
                private int n;
                public void inc() { n++; }
                public int get() { return n; }
            }
            """;
    private static final String PRINTER = """
            package x;
            public final class Printer {
                public static void show(Counter c) {
                    System.out.println(c.get());
                    %s
                }
            }
            """;

    @DisplayName("a method nobody calls changes its summary: its callees do not see it, the cutoff holds")
    @Test
    public void uncalledMethodChanges(@TempDir Path warmDir, @TempDir Path coldDir) throws Exception {
        WarmAnalysisService service = new WarmAnalysisService(null, true);
        DaemonProtocol.Result first = analyzeAll(warmDir, Map.of("x/Counter.java", COUNTER,
                "x/Printer.java", PRINTER.formatted("c.inc();")), service, false);
        // the parameter is modified, then no longer: what Printer.show says of it moves
        DaemonProtocol.Result second = analyzeAll(warmDir, Map.of("x/Printer.java", PRINTER.formatted("// c.inc();")),
                service, false);
        assertEquals(DaemonProtocol.OUTCOME_INCREMENTAL, second.outcome());
        int scope = service.lastIncrementalScope();
        assertTrue(scope >= 0, "the cutoff held, no cold fallback");
        assertTrue(scope <= 3, () -> "only Printer's elements were analysed, not " + scope);
        assertNotEquals(annotations(first), annotations(second), "the edit shows");

        DaemonProtocol.Result cold = analyzeAll(coldDir, Map.of("x/Counter.java", COUNTER,
                "x/Printer.java", PRINTER.formatted("// c.inc();")), new WarmAnalysisService(null, false), false);
        assertEquals(annotations(cold).toString().replace(coldDir.toString(), "DIR"),
                annotations(second).toString().replace(warmDir.toString(), "DIR"));
    }

    private static final String FILLER = """
            package x;
            import java.util.List;
            public class Filler {
                private int n;
                public void fill(List<Integer> l) { %s }
            }
            """;
    private static final String FILL_USER = """
            package x;
            import java.util.List;
            public class FillUser {
                public void use(Filler f, List<Integer> l) { f.fill(l); }
            }
            """;

    @DisplayName("a rewired dependent keeps its call sites' argument links: the cutoff's MODREACH sees what a cold run saw")
    @Test
    public void rewiredCallSitesKeepTheirLinks(@TempDir Path warmDir, @TempDir Path coldDir) throws Exception {
        WarmAnalysisService service = new WarmAnalysisService(null, true);
        analyzeAll(warmDir, Map.of("x/Filler.java", FILLER.formatted("l.add(n);"), "x/FillUser.java", FILL_USER),
                service, false);
        // the same summary: fill still modifies l, so FillUser.use still modifies its l through the call
        DaemonProtocol.Result second = analyzeAll(warmDir, Map.of("x/Filler.java",
                FILLER.formatted("int m = n; l.add(m);")), service, false);
        assertEquals(DaemonProtocol.OUTCOME_INCREMENTAL, second.outcome());
        assertTrue(service.lastIncrementalScope() >= 0, "the cutoff held, no cold fallback");

        DaemonProtocol.Result cold = analyzeAll(coldDir, Map.of("x/Filler.java", FILLER.formatted("int m = n; l.add(m);"),
                "x/FillUser.java", FILL_USER), new WarmAnalysisService(null, false), false);
        assertEquals(annotations(cold).toString().replace(coldDir.toString(), "DIR"),
                annotations(second).toString().replace(warmDir.toString(), "DIR"));
    }

    private static final String LOG = """
            package x;
            public class Log {
                private int n;
                public int print(Object o) { return n; }
            }
            """;
    private static final String LOG_WITH_OVERLOAD = """
            package x;
            public class Log {
                private int n;
                public int print(Object o) { return n; }
                public int print(String s) { return ++n; }
            }
            """;
    private static final String LOG_USER = """
            package x;
            public class LogUser {
                public int use(Log log) { return log.print("x"); }
            }
            """;
    // relies on LogUser, not on Log
    private static final String LOG_USER_USER = """
            package x;
            public class LogUserUser {
                public String name(LogUser user) { return user.toString(); }
            }
            """;

    @DisplayName("an added overload that an unchanged call now means: the caller is parsed and analysed again")
    @Test
    public void overloadAdded(@TempDir Path warmDir, @TempDir Path coldDir) throws Exception {
        WarmAnalysisService service = new WarmAnalysisService(null, true);
        DaemonProtocol.Result first = analyzeAll(warmDir, Map.of("x/Log.java", LOG, "x/LogUser.java", LOG_USER,
                "x/LogUserUser.java", LOG_USER_USER, "x/Bad.java", BAD), service, false);

        DaemonProtocol.Result second = analyzeAll(warmDir, Map.of("x/Log.java", LOG_WITH_OVERLOAD), service, false);
        assertEquals(DaemonProtocol.OUTCOME_INCREMENTAL, second.outcome());
        assertEquals(1, service.lastParsedAgain(), "LogUser; LogUserUser is rewired");
        String log = "PARAMETER x.LogUser.use(x.Log):0:log";
        assertTrue(annotations(first).get(log).contains("@NotModified"), () -> "" + annotations(first).get(log));
        assertTrue(annotations(second).get(log).contains("@Modified"), () -> "" + annotations(second).get(log));

        DaemonProtocol.Result cold = analyzeAll(coldDir, Map.of("x/Log.java", LOG_WITH_OVERLOAD,
                "x/LogUser.java", LOG_USER, "x/LogUserUser.java", LOG_USER_USER, "x/Bad.java", BAD),
                new WarmAnalysisService(null, false), false);
        assertEquals(annotations(cold).toString().replace(coldDir.toString(), "DIR"),
                annotations(second).toString().replace(warmDir.toString(), "DIR"));
        assertEquals(findings(cold).toString().replace(coldDir.toUri().toString(), "DIR/"),
                findings(second).toString().replace(warmDir.toUri().toString(), "DIR/"));

        // and back: the call means print(Object) again
        DaemonProtocol.Result third = analyzeAll(warmDir, Map.of("x/Log.java", LOG), service, false);
        assertEquals(DaemonProtocol.OUTCOME_INCREMENTAL, third.outcome());
        assertEquals(1, service.lastParsedAgain());
        assertEquals(annotations(first), annotations(third));
        assertEquals(findings(first), findings(third));
    }

    private static final String MARKED = "package x;\npublic interface Marked { }\n";
    private static final String ARGUMENT = "package x;\npublic class Argument { }\n";
    private static final String TARGET = """
            package x;
            public class Target {
                private int n;
                public int put(Object o) { return n; }
                public int put(Marked m) { return n++; }
            }
            """;
    private static final String TARGET_USER = """
            package x;
            public class TargetUser {
                public int use(Target target) { return target.put(new Argument()); }
            }
            """;

    /*
     Neither method changes, and both exist before and after: only the call in the unedited TargetUser goes from one to
     the other. The incremental run must say what a cold run says.
     */
    @DisplayName("a class gets an interface: an unedited call goes to another existing method, which modifies")
    @Test
    public void callMovesBetweenExistingMethods(@TempDir Path warmDir, @TempDir Path coldDir) throws Exception {
        WarmAnalysisService service = new WarmAnalysisService(null, true);
        analyzeAll(warmDir, Map.of("x/Marked.java", MARKED, "x/Argument.java", ARGUMENT, "x/Target.java", TARGET,
                "x/TargetUser.java", TARGET_USER), service, false);
        String edited = ARGUMENT.replace("class Argument", "class Argument implements Marked");
        DaemonProtocol.Result second = analyzeAll(warmDir, Map.of("x/Argument.java", edited), service, false);
        assertEquals(DaemonProtocol.OUTCOME_INCREMENTAL, second.outcome());

        DaemonProtocol.Result cold = analyzeAll(coldDir, Map.of("x/Marked.java", MARKED, "x/Argument.java", edited,
                "x/Target.java", TARGET, "x/TargetUser.java", TARGET_USER), new WarmAnalysisService(null, false), false);
        assertEquals(annotations(cold).toString().replace(coldDir.toString(), "DIR"),
                annotations(second).toString().replace(warmDir.toString(), "DIR"));
    }

    @DisplayName("an edit that moves a type to another package: a cold run, which analyses it")
    @Test
    public void packageChanged(@TempDir Path dir) throws Exception {
        WarmAnalysisService service = new WarmAnalysisService(null, true);
        String lone = "package %s;\npublic class Lone {\n    private int n;\n    public int get() { return n; }\n}\n";
        analyzeAll(dir, Map.of("x/Box.java", BOX, "x/User.java", USER, "x/Lone.java", lone.formatted("x")),
                service, false);
        // javac does not hold the package to the directory: the file stays, its type is z.Lone now
        DaemonProtocol.Result moved = analyzeAll(dir, Map.of("x/Lone.java", lone.formatted("z")), service, false);
        assertNotEquals(DaemonProtocol.OUTCOME_INCREMENTAL, moved.outcome());
        assertTrue(displayFor(moved, "METHOD", "Lone.get").contains("@NotModified"),
                () -> "Lone.get: " + displayFor(moved, "METHOD", "Lone.get"));
    }

    @DisplayName("nothing changed: the previous result, at once")
    @Test
    public void noChange(@TempDir Path dir) throws Exception {
        WarmAnalysisService service = new WarmAnalysisService(null, true);
        DaemonProtocol.Result first = analyzeAll(dir, Map.of("x/Box.java", BOX, "x/User.java", USER), service, false);
        DaemonProtocol.Result again = analyzeAll(dir, Map.of(), service, false);
        assertEquals(first.outcome(), again.outcome());
        assertEquals(annotations(first), annotations(again));
        assertEquals(findings(first), findings(again));
    }

    @DisplayName("another configuration, or a file added: a cold run")
    @Test
    public void coldFallbacks(@TempDir Path dir) throws Exception {
        WarmAnalysisService service = new WarmAnalysisService(null, true);
        analyzeAll(dir, Map.of("x/Box.java", BOX, "x/User.java", USER), service, false);

        DaemonProtocol.Result otherConfig = analyzeAll(dir, Map.of("x/Box.java", BOX_MODIFYING), service, true);
        assertNotEquals(DaemonProtocol.OUTCOME_INCREMENTAL, otherConfig.outcome());

        DaemonProtocol.Result added = analyzeAll(dir, Map.of("x/Bad.java", BAD), service, true);
        assertNotEquals(DaemonProtocol.OUTCOME_INCREMENTAL, added.outcome());
        assertTrue(finding(added, "contract-violation").isPresent());

        Files.delete(dir.resolve("src/x/Bad.java"));
        DaemonProtocol.Result removed = analyzeAll(dir, Map.of(), service, true);
        assertNotEquals(DaemonProtocol.OUTCOME_INCREMENTAL, removed.outcome());
        assertTrue(finding(removed, "contract-violation").isEmpty());
    }

    @DisplayName("a cold request: from scratch, and the run after it is incremental again")
    @Test
    public void coldRequest(@TempDir Path dir) throws Exception {
        WarmAnalysisService service = new WarmAnalysisService(null, true);
        analyzeAll(dir, Map.of("x/Box.java", BOX, "x/User.java", USER), service, false);

        DaemonProtocol.Result cold = analyzeAll(dir, Map.of("x/Box.java", BOX_MODIFYING), service, false, true);
        assertNotEquals(DaemonProtocol.OUTCOME_INCREMENTAL, cold.outcome(), "the same configuration, yet cold");
        assertTrue(displayFor(cold, "METHOD", "Box.get").contains("@Modified"));

        DaemonProtocol.Result next = analyzeAll(dir, Map.of("x/Box.java", BOX), service, false, false);
        assertEquals(DaemonProtocol.OUTCOME_INCREMENTAL, next.outcome(), "the cold run left its state behind");
        assertTrue(displayFor(next, "METHOD", "Box.get").contains("@NotModified"));
    }
}
