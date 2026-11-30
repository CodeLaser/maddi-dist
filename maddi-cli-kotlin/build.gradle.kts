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

/*
 * The `maddi-kotlin` command-line distribution (split stage 3): the mixed Java+Kotlin driver (maddi-run-kotlin,
 * base) together with the modification analysis it finds as a service (maddi-run-analysis, mod), and the K2
 * front end's jars in lib-k2/. Moved here from maddi-run-kotlin, which is base and cannot carry the engine.
 *
 *   ./gradlew :maddi-cli-kotlin:run --args="--compile-log <mixed build log>"
 *   ./gradlew :maddi-cli-kotlin:distZip   → maddi-kotlin-<version>.zip
 */
plugins {
    id("java-library-conventions")
    application
}

// maddi (base) and maddi-mod modules are reached by coordinate; settings.gradle.kts includes their builds
val maddiVersion: String by project
val maddiModVersion: String by project
java {
    // 26, like maddi-run-kotlin: the Kotlin front-end modules are compiled to the daemon JDK's bytecode version
    sourceCompatibility = JavaVersion.VERSION_26
    targetCompatibility = JavaVersion.VERSION_26
}
// ⭐ The jars that go INSIDE the realm. Resolvable but not consumable, so nothing here reaches this module's
// own runtimeClasspath -- which is the entire point (G46). The distribution carries them in lib-k2/, beside
// lib/ but never on the launcher's CLASSPATH.
val k2Runtime: Configuration by configurations.creating {
    isCanBeResolved = true
    isCanBeConsumed = false
}

dependencies {
    k2Runtime("io.codelaser:maddi-kotlin-k2:$maddiVersion")
    runtimeOnly("io.codelaser:maddi-run-kotlin:$maddiVersion")    // the driver
    runtimeOnly("io.codelaser:maddi-run-analysis:$maddiModVersion")  // the AnalysisEngine the driver loads
}

// the openjdk (javac) front-end that MixedInspector uses reaches into these javac internals
val javacAddExports = listOf(
    "--add-exports", "jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED",
    "--add-exports", "jdk.compiler/com.sun.tools.javac.tree=ALL-UNNAMED",
    "--add-exports", "jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED",
    "--add-exports", "jdk.compiler/com.sun.tools.javac.parser=ALL-UNNAMED",
    "--add-exports", "jdk.compiler/com.sun.tools.javac.util=ALL-UNNAMED",
    // SharedArchives: one shared copy of each jar across javac file managers (Quarkus: 1,680 source sets)
    "--add-exports", "jdk.compiler/com.sun.tools.javac.file=ALL-UNNAMED"
)

// `run` goes through the realm as the tests and the shipped CLI do. Without this, `run` on any input with Kotlin
// sources died in K2Realm.discover ("cannot find the Kotlin front end's jars") -- found when the corpus
// catalogue's parse phase first ran a Kotlin entry (coil, 2026-09-26).
tasks.named<JavaExec>("run") {
    inputs.files(k2Runtime).withPropertyName("k2Runtime").withNormalizer(ClasspathNormalizer::class)
    jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-Dmaddi.k2.classpath=" + k2Runtime.asPath) })
}

// the realm's jars ship beside lib/, not in it: present in the distribution, absent from the CLASSPATH
distributions {
    main {
        contents {
            from(k2Runtime) { into("lib-k2") }
        }
    }
}

application {
    // launcher script `bin/maddi-kotlin`, distribution `maddi-kotlin-<version>.zip` — this bundle is how
    // Kotlin support ships: the K2 'for-ide' jars ride along in lib-k2/ (see PUBLISHING.md)
    applicationName = "maddi-kotlin"
    mainClass = "io.codelaser.maddi.run.kotlinmain.Main"
    applicationDefaultJvmArgs = javacAddExports
}

// `-PjvmArgs="-Xmx40g ..."` for `:maddi-cli-kotlin:run`, as maddi-cli has it: without it a large project (quarkus's
// reactor) ran out of the default heap, and only JAVA_TOOL_OPTIONS got past it
// ⚠ appended to applicationDefaultJvmArgs, not given to the task: `jvmArgs(...)` on `run` REPLACES that convention,
// and the javac --add-exports went with it (IllegalAccessError on BasicJavacTask)
if (project.hasProperty("jvmArgs")) {
    application.applicationDefaultJvmArgs += (project.property("jvmArgs") as String).trim().split(Regex("\\s+"))
}
