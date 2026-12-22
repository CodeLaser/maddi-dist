package io.codelaser.maddi.ide.daemon;

import static io.codelaser.maddi.ide.daemon.DaemonAnalysisFixture.analyze;
import static io.codelaser.maddi.ide.daemon.DaemonAnalysisFixture.annotationsFor;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Two facts the analysis computed and the daemon did not show: {@code @ExternalEffects}, without which a method that
 * deletes a file read as {@code @NotModified} only, and the condition of {@code @Nullable(onlyIfNull=..)}.
 */
public class TestExternalEffectsAndOnlyIfNull {

    private static final String SOURCE = """
            package x;
            import java.io.File;
            public class X {
                public static boolean drop(File f) { return f.delete(); }
                public static boolean exists(File f) { return f.exists(); }
                public static void dropAndExit(File f) { drop(f); System.exit(1); }
                public static String same(String s) { if (s == null) return null; return s.trim(); }
                public static String join(String s, int i, String t) {
                    if (s == null) return null;
                    if (t == null) return null;
                    return s.trim() + i + t;
                }
                public static String find(int i) { return i > 3 ? null : "a"; }
            }
            """;

    private static List<DaemonProtocol.Annotation> starting(DaemonProtocol.Result r, String method, String prefix) {
        return annotationsFor(r, "METHOD", "X." + method).stream().filter(a -> a.text().startsWith(prefix)).toList();
    }

    private static void assertNegative(DaemonProtocol.Result r, String method, String prefix, String text) {
        assertEquals(List.of(new DaemonProtocol.Annotation(text, AnnotationTagger.NEGATIVE, false)),
                starting(r, method, prefix), method);
    }

    @DisplayName("@ExternalEffects with its kinds, and @Nullable with its condition, end-to-end")
    @Test
    public void test(@TempDir Path dir) throws Exception {
        DaemonProtocol.Result r = analyze(dir, "x/X.java", SOURCE, new WarmAnalysisService(true));
        assertEquals(0, r.parseErrorCount(), "unexpected parse errors");

        assertNegative(r, "drop(", "@ExternalEffects", "@ExternalEffects(\"fileSystem\")");
        assertEquals(1, starting(r, "drop(", "@NotModified").size(), "about the heap only, and still true");
        // the effect of a callee is the caller's too
        assertNegative(r, "dropAndExit(", "@ExternalEffects", "@ExternalEffects({\"fileSystem\",\"process\"})");
        assertEquals(List.of(), starting(r, "exists(", "@ExternalEffects"));

        assertNegative(r, "same(", "@Nullable", "@Nullable(onlyIfNull=0)");
        assertNegative(r, "join(", "@Nullable", "@Nullable(onlyIfNull={0,2})");
        assertNegative(r, "find(", "@Nullable", "@Nullable");
        // the why is matched by the annotation's name, whatever its attributes
        assertTrue(r.elementAnnotations().stream().filter(e -> e.fqn().startsWith("x.X.same("))
                .flatMap(e -> e.whys().stream()).anyMatch(w -> "Nullable".equals(w.annotation())));
    }
}
