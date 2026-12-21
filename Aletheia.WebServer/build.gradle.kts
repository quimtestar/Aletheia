import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm") version "2.5.0"
    kotlin("plugin.serialization") version "2.5.0"
    application
}

group = "aletheia"
version = "0.1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

// ---------------------------------------------------------------------------
// The Aletheia core is still built by Ant/Eclipse. Instead of depending on
// those build outputs, this build compiles the core sources directly, so the
// web server can be built from a clean checkout with Gradle alone.
// ---------------------------------------------------------------------------
val coreModules = listOf(
    "Aletheia.Version",
    "Aletheia.log4j",
    "Aletheia.Utilities",
    "Aletheia.Protocol",
    "Aletheia.Security",
    "Aletheia.ParserGenerator",
    "Aletheia.Base",
    "Aletheia.BerkeleyDB",
)
val coreSrcDirs = coreModules.map { rootDir.resolve("../$it/src") }

// The context tree grouping logic lives in the GUI module, but only in a
// Swing-free package: copy just that package in.
val copyGuiSorter = tasks.register<Sync>("copyGuiSorter") {
    from(rootDir.resolve("../Aletheia.GUI/src")) {
        include("aletheia/gui/contextjtree/sorter/**")
    }
    into(layout.buildDirectory.dir("generated/gui-sorter-src"))
}

sourceSets {
    main {
        java {
            srcDirs(coreSrcDirs)
            srcDir(copyGuiSorter)
        }
        resources {
            srcDirs(coreSrcDirs)
            exclude("**/*.java", "**/*.sh")
        }
    }
}

dependencies {
    // Same BerkeleyDB JE version as the desktop application (not on Maven Central).
    implementation(files(rootDir.resolve("../Aletheia.BerkeleyDB/je-7.5.11.jar")))

    implementation(platform("org.apache.logging.log4j:log4j-bom:2.26.1"))
    implementation("org.apache.logging.log4j:log4j-api")
    implementation("org.apache.logging.log4j:log4j-core")
    implementation("org.apache.logging.log4j:log4j-slf4j2-impl")

    implementation(platform("io.ktor:ktor-bom:3.6.3"))
    implementation("io.ktor:ktor-server-core")
    implementation("io.ktor:ktor-server-netty")
    implementation("io.ktor:ktor-server-content-negotiation")
    implementation("io.ktor:ktor-serialization-kotlinx-json")
    implementation("io.ktor:ktor-server-status-pages")
    implementation("io.ktor:ktor-server-call-logging")
    implementation("io.ktor:ktor-server-cors")
    implementation("io.ktor:ktor-server-default-headers")

    testImplementation(kotlin("test"))
    testImplementation("io.ktor:ktor-server-test-host")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
    options.encoding = "UTF-8"
    // The core sources are maintained elsewhere: don't drown the build in their warnings.
    options.compilerArgs.add("-nowarn")
    options.compilerArgs.add("-Xlint:none")
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// ---------------------------------------------------------------------------
// Parser tables. Aletheia.Base's parsers load precomputed tables from the
// classpath; the Ant build generates them with AletheiaParserGenerator, which
// reads <cwd>/src and writes <cwd>/bin. Run it in a scratch directory.
// ---------------------------------------------------------------------------
val parserGenDir = layout.buildDirectory.dir("parsergen")

val copyParserGrammars = tasks.register<Sync>("copyParserGrammars") {
    from(rootDir.resolve("../Aletheia.Base/src")) {
        include("aletheia/parser/**/*.gra", "aletheia/parser/**/*.lex")
    }
    into(parserGenDir.map { it.dir("src") })
}

val generateParserTables = tasks.register<JavaExec>("generateParserTables") {
    dependsOn(copyParserGrammars)
    classpath = files(tasks.compileJava) + configurations.runtimeClasspath.get()
    mainClass.set("aletheia.parser.AletheiaParserGenerator")
    workingDir = parserGenDir.get().asFile
    inputs.dir(parserGenDir.map { it.dir("src") })
    outputs.dir(parserGenDir.map { it.dir("bin") })
    doFirst { parserGenDir.get().dir("bin").asFile.deleteRecursively() }
}

// ---------------------------------------------------------------------------
// aletheia/version/version.txt, read by VersionManager.
// ---------------------------------------------------------------------------
val generateVersionFile = tasks.register("generateVersionFile") {
    val outDir = layout.buildDirectory.dir("generated/version")
    val gitRevision = providers.exec {
        commandLine("git", "describe", "--always", "--dirty")
        isIgnoreExitValue = true
    }.standardOutput.asText.map { it.trim().ifEmpty { "*UNKNOWN*" } }
    inputs.property("revision", gitRevision)
    outputs.dir(outDir)
    doLast {
        val f = outDir.get().file("aletheia/version/version.txt").asFile
        f.parentFile.mkdirs()
        f.writeText("webserver-" + gitRevision.get() + "\n")
    }
}

sourceSets.main {
    output.dir(mapOf("builtBy" to generateParserTables), parserGenDir.map { it.dir("bin") })
    output.dir(mapOf("builtBy" to generateVersionFile), layout.buildDirectory.dir("generated/version"))
}

application {
    mainClass.set("aletheia.webserver.MainKt")
    applicationName = "aletheia-webserver"
}

tasks.named<JavaExec>("run") {
    workingDir = rootDir
    args = listOfNotNull(providers.gradleProperty("conf").orNull)
}

tasks.test {
    useJUnitPlatform()
}
