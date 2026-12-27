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

// `java` in a build script resolves to the JavaPluginExtension, so the java.* PACKAGES need importing.
import java.security.MessageDigest

plugins {
    id("java-library-conventions")
    application
}

// maddi (base) and maddi-mod modules are reached by coordinate; settings.gradle.kts includes their builds
val maddiVersion: String by project
val maddiModVersion: String by project
java {
    sourceCompatibility = JavaVersion.VERSION_25
    targetCompatibility = JavaVersion.VERSION_25
}
// The K2 runtime, for tests only: resolvable, never part of the daemon's own classpath or its distribution.
val k2Runtime: Configuration by configurations.creating {
    isCanBeResolved = true
    isCanBeConsumed = false
}

dependencies {
    implementation("io.codelaser:maddi-callgraph:$maddiVersion")  // ComputeCallGraph & co., moved out of prepwork (split stage 2)
    testImplementation("io.codelaser:maddi-cst-api:$maddiVersion")
    k2Runtime("io.codelaser:maddi-kotlin-k2:$maddiVersion")
    // analysis pipeline (mirrors maddi-run-main)
    api("io.codelaser:maddi-inspection-api:$maddiVersion")
    // The modification analysis is a SERVICE (AnalysisEngine): compiled against the interface in base, the
    // implementation (maddi-mod) only on the run-time class path. The ext tier never compiles against mod
    // (tools/tiers/check_tiers.py; split plan §2).
    implementation("io.codelaser:maddi-analysis-api:$maddiVersion")
    runtimeOnly("io.codelaser:maddi-run-analysis:$maddiModVersion")
    implementation("io.codelaser:maddi-graph:$maddiVersion")
    implementation("io.codelaser:maddi-util:$maddiVersion")
    implementation("io.codelaser:maddi-cst-analysis:$maddiVersion")             // PropertyImpl keys, ValueImpl
    implementation("io.codelaser:maddi-cst-impl:$maddiVersion")
    implementation("io.codelaser:maddi-cst-io:$maddiVersion")
    implementation("io.codelaser:maddi-cst-print:$maddiVersion")
    implementation("io.codelaser:maddi-cst-print-kotlin:$maddiVersion")     // the IDE's Translate to Kotlin
    implementation("io.codelaser:maddi-inspection-openjdk:$maddiVersion")       // JavaInspectorImpl (the integration one is phased out)
    implementation("io.codelaser:maddi-inspection-resource:$maddiVersion")      // InputConfigurationImpl
    // A project with Kotlin sources: the mixed parse (MixedProjectInspector), the census of what K2 could not read
    // (PlaceholderCensus), and the realm the compiler is loaded in (K2Realm). ⚠ The compiler itself is NOT a
    // dependency: its jars are found at run time (-Dmaddi.k2.home, set by the IDE that downloaded them), and a
    // daemon without them analyses the Java half and says so.
    implementation("io.codelaser:maddi-inspection-mixed:$maddiVersion")
    implementation("io.codelaser:maddi-kotlin-api:$maddiVersion")
    implementation("io.codelaser:maddi-kotlin-realm:$maddiVersion")
    implementation("io.codelaser:maddi-java-bytecode:$maddiVersion")

    // to access resource:/io/codelaser/maddi/aapi/archive/analyzedPackageFiles/libs.jar
    runtimeOnly("io.codelaser:maddi-aapi-archive:$maddiVersion")

    implementation("io.codelaser:maddi-run-config:$maddiVersion")               // ErrorReport, JsonStreaming reuse
    implementation("io.codelaser:maddi-run-openjdk:$maddiVersion")
    implementation("io.codelaser:maddi-project-config:$maddiVersion")                            // a compile log's configuration

    implementation("ch.qos.logback:logback-classic")
    implementation("com.fasterxml.jackson.core:jackson-databind")

    // the e2immu annotations, supplied to every analyzed project as a classpath part (SourceSetImpl.sourceSetOf)
    implementation("io.codelaser:maddi-support:$maddiVersion")
}

// The openjdk inspector drives javac internals; these exports are required at runtime (see maddi-run-openjdk).
val openjdkExports = listOf(
    "--add-exports", "jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED",
    "--add-exports", "jdk.compiler/com.sun.tools.javac.tree=ALL-UNNAMED",
    "--add-exports", "jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED",
    "--add-exports", "jdk.compiler/com.sun.tools.javac.parser=ALL-UNNAMED",
    "--add-exports", "jdk.compiler/com.sun.tools.javac.util=ALL-UNNAMED",
    // SharedArchives: one shared copy of each jar across javac file managers (Quarkus: 1,680 source sets)
    "--add-exports", "jdk.compiler/com.sun.tools.javac.file=ALL-UNNAMED",
)

application {
    mainClass = "io.codelaser.maddi.ide.daemon.DaemonMain"
    // the launchers pass these from bin/maddi-ide-daemon.launch (below); the start scripts carry them too
    applicationDefaultJvmArgs = openjdkExports
}

/*
 The launch description, bin/maddi-ide-daemon.launch: the main class, the JVM options and the class path (lib/, in the
 start scripts' order). The IDE plugins and the MCP server (DaemonLauncher, maddi-ide-client) and the VS Code extension
 (daemonLauncher.ts) read it and start <jdk>/bin/java themselves, with the class path in an @argfile, instead of
 running bin/'s start scripts (maddi-dist#9): the .bat spells out every jar in one line, which cmd.exe refuses past
 8191 characters, i.e. on a long install path; and Node refuses to spawn a .bat without a shell. One line per value:
   main=<class>   jvm=<one JVM argument>   lib=<a jar in lib/>
 */
abstract class DaemonLaunchFile : DefaultTask() {
    @get:Input
    abstract val mainClass: Property<String>

    @get:Input
    abstract val jvmArgs: ListProperty<String>

    @get:Input
    abstract val jarNames: ListProperty<String>

    @get:OutputFile
    abstract val output: RegularFileProperty

    @TaskAction
    fun write() {
        val lines = mutableListOf(
            "# Generated by :maddi-ide-daemon:daemonLaunchFile. Read by the launchers, which start java with these.",
            "main=" + mainClass.get(),
        )
        jvmArgs.get().forEach { lines.add("jvm=$it") }
        jarNames.get().forEach { lines.add("lib=$it") }
        output.get().asFile.writeText(lines.joinToString("\n", postfix = "\n"))
    }
}

val daemonLaunchFile = tasks.register<DaemonLaunchFile>("daemonLaunchFile") {
    mainClass = application.mainClass
    jvmArgs = openjdkExports
    // the start scripts' class path: this module's jar, then the run-time class path, as lib/ holds them
    jarNames = tasks.startScripts.map { task -> task.classpath!!.files.map { it.name } }
    output = layout.buildDirectory.file("launch/maddi-ide-daemon.launch")
}

distributions {
    main {
        contents {
            from(daemonLaunchFile) { into("bin") }
        }
    }
}

// The daemon as a download of its own, maddi-daemon-<version>.zip (maddi-dist#8): release-cli.sh publishes it, and
// DaemonInstaller (maddi-ide-client) installs it. Only the zip's name differs from this module's, not installDist's
// directory; the licence texts are added here, as the plugins and the MCP server that embed installDist have their own.
tasks.distZip {
    archiveBaseName = "maddi-daemon"
    from(rootProject.layout.projectDirectory) {
        include("LICENSE", "NOTICE", "THIRD-PARTY.txt")
        into("maddi-daemon-${project.version}") // the zip's top directory
    }
}

// The analyze test points a real on-disk project at the e2immu annotations (maddi-support, on the test
// classpath) as its "hot class files", exactly as the plugin will point maddi at IntelliJ's output.
tasks.test {
    jvmArgs(openjdkExports)
    // as maddi-kotlin-realm's tests: an INPUT resolved into a path, so the realm gets the jars this build made
    inputs.files(k2Runtime).withPropertyName("k2Runtime").withNormalizer(ClasspathNormalizer::class)
    jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-Dmaddi.k2.classpath=" + k2Runtime.asPath) })
    useJUnitPlatform()
}

// ---- build stamp ---------------------------------------------------------------------------------
// ⛔ THE IDE RUNS THE DAEMON THE PLUGIN BUNDLES, AND NO VERSION STRING TELLS TWO BUILDS APART.
// 2026-08-24: a plugin whose bundled daemon was built from ANOTHER worktree, at the commit BEFORE a fix
// and with a second, then-uncommitted change on top, announced exactly what a correct build announces --
// "maddi daemon 0.1.0-dev", maddi 0.9.1, "per-module configuration: 64 source set(s)" -- and the defect it
// still carried read as a regression of a fix that had shipped. Settling it took `javap -p` on the installed
// jar. This stamp is that check, printed by the daemon itself at startup and handed to the IDE on handshake.
//
// It is a deterministic function of the SOURCE STATE and never of the clock, so identical sources still
// produce an identical jar (this tree's jars are byte-reproducible; that stays true, and two builds of one
// commit stay indistinguishable *because they are the same build*). Shape:
//     7dbfd36e1                 committed, clean
//     7dbfd36e1+a3f01c9e        the same commit plus uncommitted changes, hashed  <-- the case that fooled us
//     nogit                     no git available (source drop)
// ⚠ It describes the build that produced THIS jar. Every jar in `installDist`/the plugin zip comes from one
// build (installDist is a Sync), so it identifies the whole bundle -- unless someone copies a jar in by hand.
val buildStamp: Provider<String> = providers.provider { gitStamp(rootDir) }
// A single declared output FILE, not a directory: an output directory keeps whatever a previous run left in
// it, so a generator whose path or name changed would go on shipping the old file next to the new one — and a
// stamp that can be stale is the exact failure this whole mechanism exists to make visible.
val buildStampFile = layout.buildDirectory.file("generated/buildStamp/build-stamp.properties")

val generateBuildStamp = tasks.register("generateBuildStamp") {
    description = "Writes the source-state stamp the daemon reports at startup."
    // The stamp itself is the input: when the commit or the working tree changes, the task is out of date.
    // Declared as a Provider so `git` runs only when this task is actually in the graph.
    inputs.property("stamp", buildStamp)
    inputs.property("version", providers.provider { project.version.toString() })
    outputs.file(buildStampFile)
    doLast {
        val f = buildStampFile.get().asFile
        f.parentFile.mkdirs()
        // No Properties.store(): it writes a current-time comment line, which is exactly the kind of
        // clock dependency this stamp must not have.
        f.writeText("source=${buildStamp.get()}\nversion=${project.version}\n")
    }
}

// DaemonMain reads it as a resource NEXT TO ITSELF, so it has to land in that package.
tasks.named<ProcessResources>("processResources") {
    from(generateBuildStamp) {
        into("io/codelaser/maddi/ide/daemon")
    }
}

/** `<short sha>` + `+<8 hex of the working-tree diff>` when dirty; `nogit` when git cannot answer. */
fun gitStamp(dir: File): String {
    val sha = git(dir, "rev-parse", "--short=9", "HEAD") ?: return "nogit"
    // `diff HEAD` covers tracked modifications; `status --porcelain` additionally names untracked files, so
    // a build carrying a NEW file is not reported as clean. Hashed rather than embedded: it must be short.
    val dirt = (git(dir, "diff", "HEAD") ?: "") + (git(dir, "status", "--porcelain") ?: "")
    if (dirt.isBlank()) return sha
    val digest = MessageDigest.getInstance("SHA-256").digest(dirt.toByteArray())
    return sha + "+" + digest.take(4).joinToString("") { "%02x".format(it) }
}

fun git(dir: File, vararg args: String): String? = try {
    val p = ProcessBuilder(listOf("git") + args).directory(dir).redirectErrorStream(false).start()
    val out = p.inputStream.bufferedReader().readText()
    if (p.waitFor() == 0) out.trim() else null
} catch (e: Exception) {
    null
}

// The IDE plugins bundle this distribution, so THIRD-PARTY.txt (shipped inside both plugins) must name every
// third-party library on its runtime class path. Fails the build when a new one arrives unlisted, rather than
// shipping it without a notice. Coordinates only: a version bump needs no edit, a new library does.
val checkThirdPartyNotices = tasks.register("checkThirdPartyNotices") {
    description = "Checks that THIRD-PARTY.txt lists every third-party library the daemon distribution bundles."
    group = "verification"
    val notices = rootProject.layout.projectDirectory.file("THIRD-PARTY.txt")
    val runtime = configurations.runtimeClasspath
    inputs.file(notices)
    inputs.files(runtime)
    doLast {
        val listed = notices.asFile.readLines().map { it.substringBefore(' ').trim() }.filter { ':' in it }.toSet()
        // the jars, not the graph: a BOM is a component on the graph but ships nothing
        val bundled = runtime.get().incoming.artifacts.artifacts
            .map { it.id.componentIdentifier }
            .filterIsInstance<org.gradle.api.artifacts.component.ModuleComponentIdentifier>()
            .filter { it.group != "io.codelaser" }
            .map { "${it.group}:${it.module}" }
            .toSortedSet()
        val missing = bundled - listed
        if (missing.isNotEmpty()) {
            throw GradleException("THIRD-PARTY.txt does not list " + missing.joinToString(", ")
                    + ": add each with its license before the plugins ship it")
        }
    }
}
tasks.named("check") { dependsOn(checkThirdPartyNotices) }
