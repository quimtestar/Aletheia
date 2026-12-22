import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm") version "2.5.0"
    kotlin("plugin.serialization") version "2.5.0"
    application
    eclipse
}

group = "aletheia"
version = "0.1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

// ---------------------------------------------------------------------------
// The Aletheia core (Base, BerkeleyDB and their dependencies) is still built
// by Ant/Eclipse. This build compiles its sources itself, so the web server
// can be built from a clean checkout with Gradle alone, but outside of any
// source set: it is packaged as build/core/aletheia-core.jar and used as a
// plain jar dependency. Listing the other modules' source directories in a
// source set would make IDEs (Eclipse/Buildship) link them into this project.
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
val coreDir = layout.buildDirectory.dir("core")

// Libraries the core needs, at compile and run time.
val coreLibs = configurations.dependencyScope("coreLibs")
val coreClasspath = configurations.resolvable("coreClasspath") { extendsFrom(coreLibs.get()) }

// The context tree grouping logic lives in the GUI module, but only in a
// Swing-free package: copy just that package in.
val copyGuiSorter = tasks.register<Sync>("copyGuiSorter") {
    from(rootDir.resolve("../Aletheia.GUI/src")) {
        include("aletheia/gui/contextjtree/sorter/**")
    }
    into(coreDir.map { it.dir("gui-sorter-src") })
}

val compileCore = tasks.register<JavaCompile>("compileCore") {
    description = "Compiles the Aletheia core sources from the sibling modules."
    source(coreSrcDirs.map { fileTree(it) { include("**/*.java") } })
    source(copyGuiSorter)
    classpath = files(coreClasspath)
    destinationDirectory.set(coreDir.map { it.dir("classes") })
}

// ---------------------------------------------------------------------------
// Parser tables. Aletheia.Base's parsers load precomputed tables from the
// classpath; the Ant build generates them with AletheiaParserGenerator, which
// reads <cwd>/src and writes <cwd>/bin. Run it in a scratch directory.
// ---------------------------------------------------------------------------
val parserGenDir = coreDir.map { it.dir("parsergen") }

val copyParserGrammars = tasks.register<Sync>("copyParserGrammars") {
    from(rootDir.resolve("../Aletheia.Base/src")) {
        include("aletheia/parser/**/*.gra", "aletheia/parser/**/*.lex")
    }
    into(parserGenDir.map { it.dir("src") })
}

val generateParserTables = tasks.register<JavaExec>("generateParserTables") {
    dependsOn(copyParserGrammars)
    classpath = files(compileCore) + files(coreClasspath)
    mainClass.set("aletheia.parser.AletheiaParserGenerator")
    workingDir = parserGenDir.get().asFile
    inputs.dir(parserGenDir.map { it.dir("src") })
    outputs.dir(parserGenDir.map { it.dir("bin") })
    doFirst { parserGenDir.get().dir("bin").asFile.deleteRecursively() }
}

// aletheia/version/version.txt, read by VersionManager.
val generateVersionFile = tasks.register("generateVersionFile") {
    val outDir = coreDir.map { it.dir("version") }
    val gitRevision = providers.exec {
        // As Aletheia.Version/build_version.xml does for the other applications.
        commandLine("git", "describe", "--tags", "--always", "--dirty")
        isIgnoreExitValue = true
    }.standardOutput.asText.map { it.trim().ifEmpty { "*UNKNOWN*" } }
    inputs.property("revision", gitRevision)
    outputs.dir(outDir)
    doLast {
        val f = outDir.get().file("aletheia/version/version.txt").asFile
        f.parentFile.mkdirs()
        f.writeText(gitRevision.get() + "\n")
    }
}

val coreJar = tasks.register<Jar>("coreJar") {
    description = "Packages the compiled Aletheia core with its resources and parser tables."
    archiveFileName.set("aletheia-core.jar")
    destinationDirectory.set(coreDir)
    from(compileCore)
    from(coreSrcDirs) { exclude("**/*.java", "**/*.sh") }
    from(generateParserTables.map { it.outputs.files })
    from(generateVersionFile.map { it.outputs.files })
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}

dependencies {
    // Same BerkeleyDB JE version as the desktop application (not on Maven Central).
    coreLibs(files(rootDir.resolve("../Aletheia.BerkeleyDB/je-7.5.11.jar")))
    coreLibs(platform("org.apache.logging.log4j:log4j-bom:2.26.1"))
    coreLibs("org.apache.logging.log4j:log4j-api")
    coreLibs("org.apache.logging.log4j:log4j-core")

    implementation(files(coreJar))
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
}
compileCore.configure {
    // The core sources are maintained elsewhere: don't drown the build in their warnings.
    options.compilerArgs.addAll(listOf("-nowarn", "-Xlint:none"))
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// Eclipse (Buildship): build the core jar when the project is synchronized,
// so it is on the classpath right after an import or a Gradle refresh.
eclipse {
    synchronizationTasks(coreJar)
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

// The web client uses the desktop GUI's fonts (DejaVu, free license), served
// from web/fonts/, and its logo, from web/icons/. Copied from Aletheia.GUI.Fonts
// and Aletheia.GUI at build time; when absent (e.g. running from Eclipse), the
// page falls back to locally installed fonts and goes without an icon.
val guiFontsDir = file("../Aletheia.GUI.Fonts/src/dejavu-fonts-ttf")
tasks.processResources {
    from(guiFontsDir) {
        include("ttf/DejaVuSansMono.ttf", "ttf/DejaVuSansMono-Bold.ttf", "ttf/DejaVuSansMono-Oblique.ttf",
            "ttf/DejaVuSansMono-BoldOblique.ttf", "ttf/DejaVuSans.ttf", "LICENSE")
        eachFile { path = "web/fonts/" + name }
        includeEmptyDirs = false
    }
    // The page icon: the GUI's window icon (Aletheia.GUI's IconManager), and its SVG source.
    from(file("../Aletheia.GUI/src/aletheia/gui/icons")) {
        include("aletheia_plain_*.png")
        into("web/icons")
    }
    from(file("../Aletheia.GUI/svg")) {
        include("aletheia_plain.svg")
        into("web/icons")
    }
}
