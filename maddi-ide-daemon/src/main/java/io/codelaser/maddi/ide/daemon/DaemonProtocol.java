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

import java.util.List;
import java.util.Map;

/**
 * Wire protocol between the IntelliJ plugin (JBR 21) and the maddi analysis daemon (JDK 25+).
 * <p>
 * Transport is a loopback TCP socket carrying newline-delimited JSON (NDJSON): one JSON object
 * per line, UTF-8. Every message is an object with a {@code "type"} discriminator; requests are
 * dispatched on that field, responses are these records serialized with the type added.
 * <p>
 * All payloads are primitives / strings / nested records only — no maddi types leak across the
 * boundary, which is what keeps the plugin safely on JBR 21 while maddi runs on JDK 25.
 */
public final class DaemonProtocol {
    private DaemonProtocol() {
    }

    /**
     * The version of this protocol, which a client names in its handshake and the daemon checks. A plugin and a
     * daemon of different releases may meet (a daemon install override, or a daemon downloaded apart from the
     * plugin), and a mismatch must be refused at the handshake with a message saying so, rather than surface
     * later as a mis-read result.
     * <ul>
     *   <li>1 — 0.9.1 to 0.9.5. Never checked: it stayed 1 through per-module source sets, streamed partial
     *       results and the tagged annotations.</li>
     *   <li>2 — from 0.9.6. The daemon refuses a client of another version with an {@code error} of kind
     *       {@code protocol}; the client refuses an acknowledgement of another version.</li>
     * </ul>
     * The two need the same version, not the same release (CodeLaser/maddi-dist#8): within a version, a request that an
     * older daemon lacks is answered with {@code bad-request}, and the client does without. PreviousReleaseTest
     * (maddi-ide-client) runs each side of this build against the other side of an earlier release.
     * <p>
     * Bump it with any change a client of the previous version would misread; a field added for clients to ignore
     * does not need one (both sides ignore unknown fields).
     */
    public static final int PROTOCOL_VERSION = 2;

    // ---- message type discriminators ----
    public static final String T_HANDSHAKE = "handshake";
    public static final String T_HANDSHAKE_ACK = "handshakeAck";
    public static final String T_ANALYZE_PROJECT = "analyzeProject";
    public static final String T_STATUS = "status";
    /**
     * Values established so far, sent zero or more times before the terminal {@link #T_RESULT}. Deliberately
     * NOT a repeatable {@code result}: clients loop until a terminal frame, so a new non-terminal type reaches
     * them as an ordinary streamed frame, while a second {@code result} would be mistaken for the whole run.
     */
    public static final String T_PARTIAL_RESULT = "partialResult";
    public static final String T_RESULT = "result";
    public static final String T_ERROR = "error";
    public static final String T_PING = "ping";
    public static final String T_PONG = "pong";
    public static final String T_CANCEL = "cancel";
    public static final String T_SHUTDOWN = "shutdown";
    public static final String T_BYE = "bye";
    /**
     * What the last analysis knows of library types, which have no position in the project's sources: asked when the
     * editor shows a library file (Set.java from the JDK's sources). Answered by {@link #T_LIBRARY_RESULT}. A daemon
     * from before answers {@code error} {@code bad-request}, which a client takes as "nothing to show".
     */
    public static final String T_LIBRARY_ANNOTATIONS = "libraryAnnotations";
    public static final String T_LIBRARY_RESULT = "libraryResult";
    /**
     * The given project types translated to Kotlin by maddi's translator, from the last analysis's model: its
     * verdicts decide read-only collection types and nullability. Answered by {@link #T_TRANSLATE_RESULT}; an older
     * daemon answers {@code error} {@code bad-request}.
     */
    public static final String T_TRANSLATE = "translate";
    public static final String T_TRANSLATE_RESULT = "translateResult";
    /**
     * A compile log turned into an {@code inputConfiguration.json}, with the build files that shaped it hashed now: what
     * the CLI's {@code --compile-log --build-files --write-input-configuration} does, for a client that has no CLI.
     * Answered by {@link #T_INPUT_CONFIGURATION_WRITTEN}; an older daemon answers {@code error} {@code bad-request}.
     * Needs no analysis, and leaves the last one's model alone.
     */
    public static final String T_WRITE_INPUT_CONFIGURATION = "writeInputConfiguration";
    public static final String T_INPUT_CONFIGURATION_WRITTEN = "inputConfigurationWritten";

    // ---- responses (serialized; DaemonMain adds the "type" field) ----

    /**
     * @param buildStamp the source state the daemon was built from ({@code DaemonMain#BUILD_STAMP}); the only
     *                   field here that distinguishes two builds, since the three versions are constants of the
     *                   source, not of the build. Purely informational — no client behaviour depends on it.
     */
    public record HandshakeAck(int protocolVersion, String daemonVersion, String maddiVersion,
                               String buildStamp) {
    }

    public record Pong(long nowNanos) {
    }

    /** Coarse progress for a long analysis. phase ∈ initialize|parse|prep|order|analyze|collect. */
    public record Status(String requestId, String phase, String message,
                         Integer typesDone, Integer typesTotal) {
    }

    /** Daemon stays alive after an error. kind ∈ parse|analyze|internal|busy|bad-request. */
    public record ErrorMsg(String requestId, String kind, String message) {
    }

    // ---- analysis request/result (payloads used from M1 onwards) ----

    /** One source or test root fed to maddi. */
    public record SourceRoot(String name, String path, boolean test) {
    }

    /** One classpath entry: a jar or a (hot) compiler-output directory. scope ∈ compile|test|runtime|test-runtime. */
    public record ClasspathEntry(String path, String scope) {
    }

    /**
     * One compiled unit of the project — a maddi source set — with ITS OWN class path and ITS OWN direct
     * dependencies, named.
     * <p>
     * This is the shape the javac-log route produces and the flat {@link AnalyzeConfig#sources()} /
     * {@link AnalyzeConfig#classpath()} pair cannot express. With the flat pair, {@code InputConfiguration}'s
     * string-style builder wires every source set to ALL class-path parts and all earlier source sets: on the
     * CodeLaser tree that was 160 x 491 = 75,520 (set, entry) pairs against the 5,524 the javac-log
     * configuration declares, and javac opens a ZipFileSystem per container per source set.
     *
     * @param name             stable identity, e.g. {@code my-module/main}; what {@link #dependencies} refer to
     * @param sourceDirectories roots parsed from source
     * @param outputPath       where this unit's class files live. ⚠ It is the set's IDENTITY, not a class-path
     *                         entry: listing a module's own output on some other module's class path is what
     *                         makes one FQN reachable as both source and bytecode
     * @param test             a test source set
     * @param sourceRelease    {@code --release} for this unit; 0 when unknown (then the JDK maddi runs on is
     *                         used, which is dangerous rather than merely imprecise — see InputConfiguration)
     * @param dependencies     names of the OTHER source sets this one compiles against. Direct only:
     *                         {@code SourceSetImpl.recursiveDependencies} computes the closure itself
     * @param classPath        jars and class directories for THIS unit alone, including any provided /
     *                         compileOnly scope, which the whole-project union route drops
     */
    public record ModuleSourceSet(String name,
                                  List<String> sourceDirectories,
                                  String outputPath,
                                  boolean test,
                                  int sourceRelease,
                                  List<String> dependencies,
                                  List<String> classPath) {
    }

    public record AnalyzeConfig(String workingDirectory,
                                String sdkHome,
                                String sourceEncoding,
                                List<String> jmods,
                                List<SourceRoot> sources,
                                List<ClasspathEntry> classpath,
                                List<String> restrictToPackages,
                                boolean parallel,
                                boolean warnNearMisses,
                                List<ModuleSourceSet> moduleSourceSets,
                                Integer containerWhyMaxSlots,
                                Boolean closedWorld) {

        /**
         * Why a type is not {@code @Container} is sent only when at most this many parameters stand in its way: a
         * type close to a container is worth the explanation, one that modifies everything it is given is not.
         */
        public static final int DEFAULT_CONTAINER_WHY_MAX_SLOTS = 2;

        /**
         * Without {@link #closedWorld}: an open world, the ownership pass assuming outside callers of every public
         * method (a library). A client older than the field sends none, and Jackson leaves it null: the same.
         */
        public AnalyzeConfig(String workingDirectory, String sdkHome, String sourceEncoding, List<String> jmods,
                             List<SourceRoot> sources, List<ClasspathEntry> classpath,
                             List<String> restrictToPackages, boolean parallel, boolean warnNearMisses,
                             List<ModuleSourceSet> moduleSourceSets, Integer containerWhyMaxSlots) {
            this(workingDirectory, sdkHome, sourceEncoding, jmods, sources, classpath, restrictToPackages,
                    parallel, warnNearMisses, moduleSourceSets, containerWhyMaxSlots, null);
        }

        /** The project is an application: no code outside it calls its public methods (the ownership pass's closed world). */
        public boolean isClosedWorld() {
            return Boolean.TRUE.equals(closedWorld);
        }

        public AnalyzeConfig(String workingDirectory, String sdkHome, String sourceEncoding, List<String> jmods,
                             List<SourceRoot> sources, List<ClasspathEntry> classpath,
                             List<String> restrictToPackages, boolean parallel, boolean warnNearMisses,
                             List<ModuleSourceSet> moduleSourceSets) {
            this(workingDirectory, sdkHome, sourceEncoding, jmods, sources, classpath, restrictToPackages,
                    parallel, warnNearMisses, moduleSourceSets, null);
        }

        /** {@link #containerWhyMaxSlots}, or its default when the front-end did not say. */
        public int containerWhyMaxSlotsOrDefault() {
            return containerWhyMaxSlots == null ? DEFAULT_CONTAINER_WHY_MAX_SLOTS : containerWhyMaxSlots;
        }

        /**
         * The flat form: no per-module structure, so the assembler falls back to the string-style builder and
         * its auto-wiring. Kept for front-ends (and fixtures) that have not been moved over, and for a client
         * older than this field — where Jackson leaves {@code moduleSourceSets} null.
         */
        public AnalyzeConfig(String workingDirectory, String sdkHome, String sourceEncoding, List<String> jmods,
                             List<SourceRoot> sources, List<ClasspathEntry> classpath,
                             List<String> restrictToPackages, boolean parallel, boolean warnNearMisses) {
            this(workingDirectory, sdkHome, sourceEncoding, jmods, sources, classpath, restrictToPackages,
                    parallel, warnNearMisses, List.of());
        }
    }

    /**
     * @param cold analyse from scratch, dropping what a warm daemon ({@code -Dmaddi.daemon.warm}) kept of the last run:
     *             an incremental result is never certified, a cold one can be. The run's own state is kept as usual,
     *             for the next request. Absent (an older client): false. A daemon that is not warm runs cold anyway.
     *             It also skips a result stored by an earlier run ({@code -Dmaddi.daemon.persist}).
     */
    public record AnalyzeProject(String requestId, AnalyzeConfig config, boolean cold) {
        public AnalyzeProject(String requestId, AnalyzeConfig config) {
            this(requestId, config, false);
        }
    }

    /** A located finding (guard violation, crash, parse error) with a recursive why-chain. */
    public record Finding(String uri,
                          Integer beginLine, Integer beginCol, Integer endLine, Integer endCol,
                          String severity, String category, String message,
                          List<Finding> causes) {
    }

    /**
     * One rendered annotation with the metadata the inline-hints filter needs.
     * polarity ∈ POSITIVE (proven-stronger: @NotModified/@Immutable/@Container/@Independent/@NotNull/@Final/
     * @UnmodifiableView where the result is not immutable, @FinalFields, and @Modified(hc=true): only the hidden
     * content is modified), NEGATIVE (baseline:
     * @Modified/@Mutable/@Dependent/@Nullable, and @StaticSideEffects), NEUTRAL (@GetSet/@Identity/@Fluent/…),
     * EVENTUAL (after-mark verdicts, see AnnotationTagger).
     * contextDefault = the value is implied by the enclosing declaration (a container's @NotModified params,
     * a plain method's @Modified, …), so it can be hidden as clutter; surprising values (a @Modified param in a
     * @Container) are NOT context defaults.
     */
    public record Annotation(String text, String polarity, boolean contextDefault) {
    }

    /** Computed analysis for one declaration. kind ∈ TYPE|METHOD|FIELD|PARAMETER. */
    /**
     * Why an annotation holds: its culprit, the first statement responsible, followed into the callees. Only where
     * the analysis records one.
     *
     * @param annotation the annotation's simple name, e.g. {@code StaticSideEffects}
     * @param steps      the element's own statement first
     */
    public record Why(String annotation, List<WhyStep> steps, Boolean negative) {
        public Why(String annotation, List<WhyStep> steps) {
            this(annotation, steps, null);
        }

        /** Why the element is NOT {@code @annotation} (not {@code @Container}): the culprit of a verdict not shown. */
        public boolean negates() {
            return Boolean.TRUE.equals(negative);
        }
    }

    /** One statement of a {@link Why}: where it is, and what it does. Line and column are 1-based. */
    public record WhyStep(String uri, int line, int column, String text) {
    }

    /**
     * A project element's values, where its source is. {@code owner} and {@code signature} name it as a
     * {@link LibraryElement} is named (declaring type; the type's own name, a field's name, a method's erased
     * signature, {@code signature#index} for a parameter), so an editor can find the declaration again after the
     * lines moved. Absent from an older daemon's frames; an editor then has the position only.
     */
    public record ElementAnnotation(String uri,
                                    Integer beginLine, Integer beginCol, Integer endLine, Integer endCol,
                                    String kind,
                                    String fqn,
                                    List<String> displayAnnotations,
                                    List<Annotation> annotations,
                                    Map<String, String> properties,
                                    List<Why> whys,
                                    String owner,
                                    String signature) {
        /** Without the name-based key. */
        public ElementAnnotation(String uri, Integer beginLine, Integer beginCol, Integer endLine, Integer endCol,
                                 String kind, String fqn, List<String> displayAnnotations, List<Annotation> annotations,
                                 Map<String, String> properties, List<Why> whys) {
            this(uri, beginLine, beginCol, endLine, endCol, kind, fqn, displayAnnotations, annotations, properties,
                    whys, null, null);
        }

        /** Without whys. */
        public ElementAnnotation(String uri, Integer beginLine, Integer beginCol, Integer endLine, Integer endCol,
                                 String kind, String fqn, List<String> displayAnnotations, List<Annotation> annotations,
                                 Map<String, String> properties) {
            this(uri, beginLine, beginCol, endLine, endCol, kind, fqn, displayAnnotations, annotations, properties,
                    List.of());
        }
    }

    /**
     * How the fixpoint iteration ended, which decides whether the values in a result are final.
     * <ul>
     *   <li>{@code CERTIFIED} — the fixpoint was reached: the values are final.</li>
     *   <li>{@code MAX_ITERATIONS} — stopped at the iteration cap: best available, not certified.</li>
     *   <li>{@code PLATEAU} — stopped on the oscillation plateau: best available, not certified.</li>
     *   <li>{@code UNKNOWN} — the run produced no terminal phase (e.g. it ended at parse errors).</li>
     *   <li>{@code INCREMENTAL} — a re-analysis of what an edit reached, on the previous run's values
     *   ({@code -Dmaddi.daemon.warm}): best available, not certified, as it skips the whole-project terminal passes.</li>
     * </ul>
     * Worth surfacing rather than assuming: a value that stopped at the cap looks exactly like a certified
     * one, and only this says otherwise.
     */
    public static final String OUTCOME_CERTIFIED = "CERTIFIED";
    public static final String OUTCOME_UNKNOWN = "UNKNOWN";
    public static final String OUTCOME_INCREMENTAL = "INCREMENTAL";

    public record Result(String requestId,
                         List<Finding> findings,
                         List<ElementAnnotation> elementAnnotations,
                         List<String> initializationProblems,
                         int parseErrorCount,
                         int hintsLoaded,
                         long elapsedMillis,
                         String outcome) {
    }

    /**
     * Analysis values established after one pass of the fixpoint iteration, for display before the run ends.
     * Safe to show: values are write-once and refine monotonically, so nothing here is ever retracted — a
     * later frame (or the terminal {@code result}) can only strengthen what a previous one said.
     * <p>
     * Carries annotations only, no findings: guard findings are computed once, after the fixpoint, so there
     * is nothing partial to report about them.
     * <p>
     * {@code elements} over-approximates what changed — the whole analysis order on the first pass, the
     * shrinking dirty set afterwards — so a consumer merges by element rather than treating a frame as a
     * complete picture. {@code certain} marks the run's values as final (the fixpoint was certified); until
     * then a displayed value is established but may still strengthen.
     */
    public record PartialResult(String requestId,
                                int iteration,
                                boolean fullPass,
                                boolean certain,
                                List<ElementAnnotation> elements) {
    }

    /** @param types fully qualified names of library types, a nested type's with dots ({@code java.util.Map.Entry}) */
    public record LibraryAnnotations(String requestId, List<String> types) {
    }

    /** Where a library element's values come from. */
    public static final String ORIGIN_ANNOTATED = "annotated";
    public static final String ORIGIN_DEFAULT = "default";
    public static final String ORIGIN_COMPUTED = "computed";

    /**
     * One element of a library type, matched in the editor by {@code kind} and {@code signature} rather than by a
     * position: a library has no source in the analysis, and the file on screen (the JDK's src.zip, a sources jar, a
     * decompiled class) is not what the hints were read from.
     *
     * @param type       the declaring type's fully qualified name; the type itself for a type
     * @param signature  a method's name and erased parameter types ({@code add(java.lang.Object)},
     *                   {@code <init>(int)}, arrays as {@code []}); a field's name; a parameter's method signature,
     *                   {@code #} and its index; a type's fully qualified name
     * @param origin     {@link #ORIGIN_ANNOTATED}: our annotated API (the hints) says so; {@link #ORIGIN_DEFAULT}: the
     *                   hints have no annotation, and {@code assumed} lists the properties that are the default;
     *                   {@link #ORIGIN_COMPUTED}: not in the hints, the analysis's defaults for a library
     * @param assumed    the properties at their default for want of an annotation (keys, e.g.
     *                   {@code nonModifyingMethod}); empty unless {@code origin} is {@link #ORIGIN_DEFAULT}
     */
    public record LibraryElement(String kind, String type, String fqn, String signature, String origin,
                                 List<String> assumed, List<String> displayAnnotations, List<Annotation> annotations,
                                 Map<String, String> properties) {
    }

    /**
     * @param types    fully qualified names of primary types of the project's sources
     * @param together the types are translated and compiled together, as one Kotlin code base (a module): what one
     *                 of them may assume of the others' members. False: each file on its own, the rest of the code
     *                 staying Java (a preview)
     */
    /**
     * @param compileLog     a log holding the javac invocations: Gradle's {@code Compiler arguments:} lines (its debug
     *                       output), Maven's, Ant's, or plain {@code javac} lines
     * @param buildRoot      the directory the globs are relative to: the build's root
     * @param buildFileGlobs the build files to hash; empty: none declared ("none"), staleness cannot be checked
     * @param extraJmods     JDK modules to add to every source set, beyond what the log names
     * @param output         where to write the configuration
     */
    public record WriteInputConfiguration(String requestId, String compileLog, String buildRoot,
                                          List<String> buildFileGlobs, List<String> extraJmods, String output) {
    }

    /** @param sourceSets how many the log gave; @param buildFiles how many were hashed */
    public record InputConfigurationWritten(String requestId, String output, int sourceSets, int buildFiles) {
    }

    public record Translate(String requestId, List<String> types, boolean together) {
    }

    /** One Kotlin file: {@code path} relative to a source root ({@code a/b/Foo.kt}), for the Java type {@code type}. */
    public record TranslatedFile(String type, String path, String source) {
    }

    /**
     * What the translator says of a construct, at a line of the Java type it was translating.
     *
     * @param severity INFO (said differently, same behaviour), BEHAVIOUR_CHANGE, LOSS (something of the Java's is not
     *                 in the Kotlin) or ERROR (not translated: the file will not compile)
     * @param line     the line in the Java source, -1 when unknown
     */
    public record TranslationMessage(String severity, String code, String type, int line, int position,
                                     String detail) {
    }

    /**
     * @param crashes      the types the printer failed on: no file for them
     * @param unknownTypes the requested types the last analysis does not know, or all of them before any analysis
     */
    public record TranslateResult(String requestId, List<TranslatedFile> files, List<TranslationMessage> messages,
                                  List<String> crashes, List<String> unknownTypes) {
    }

    /** @param unknownTypes the requested types the last analysis does not know, or all of them before any analysis */
    public record LibraryResult(String requestId, List<LibraryElement> elements, List<String> unknownTypes) {
    }
}
