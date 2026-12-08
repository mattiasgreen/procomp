import java.util.Locale
import net.ltgt.gradle.errorprone.CheckSeverity
import net.ltgt.gradle.errorprone.errorprone

import java.nio.file.Path
import java.time.Instant
import java.time.temporal.ChronoUnit
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

plugins {
    java
    pmd
    `maven-publish`
    signing
    id("com.diffplug.spotless") version "8.11.0"
    id("net.ltgt.errorprone") version "5.2.0"
    id("com.github.spotbugs") version "6.1.7"
    id("info.solidsoft.pitest") version "1.19.0-rc.1"
    id("com.gradleup.nmcp") version "1.6.2"
    id("com.gradleup.nmcp.aggregation") version "1.6.2"
}

group = "io.github.mattiasgreen"

repositories {
    mavenCentral()
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
    withSourcesJar()
    withJavadocJar()
}

sourceSets {
    main {
        java.setSrcDirs(listOf("src"))
    }
    test {
        java.setSrcDirs(listOf("test", "gradle-test"))
        resources.setSrcDirs(listOf("config/archunit"))
    }
}

val jsLint by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    // ZERO implementation dependencies: src/ must remain pure JDK 25 for JEP 458 source launch.
    errorprone("com.google.errorprone:error_prone_core:2.52.0")
    errorprone("com.uber.nullaway:nullaway:0.14.3")
    spotbugsPlugins("com.h3xstream.findsecbugs:findsecbugs-plugin:1.14.0")
    jsLint("com.google.javascript:closure-compiler:v20261123")

    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("com.tngtech.archunit:archunit-junit5:1.4.1")
    testImplementation("nu.validator:validator:20.7.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}

tasks.named<JavaCompile>("compileJava") {
    options.errorprone {
        check("NullAway", CheckSeverity.ERROR)
        option("NullAway:AnnotatedPackages", "procomp")
    }
}

tasks.named<JavaCompile>("compileTestJava") {
    options.errorprone.enabled = false
}

pmd {
    toolVersion = "7.13.0"
    isConsoleOutput = false
    isIgnoreFailures = true
    ruleSetFiles = files("config/pmd/ruleset.xml")
    ruleSets = emptyList()
}

tasks.named("pmdTest") {
    enabled = false
}

val verifyPmdRatchet by tasks.registering {
    group = "verification"
    description = "Enforces PMD brownfield ratchet: fails on any violation above config/pmd/baseline.properties."
    dependsOn(tasks.named("pmdMain"))
    val reportFile = layout.buildDirectory.file("reports/pmd/main.xml")
    val baselineFile = layout.projectDirectory.file("config/pmd/baseline.properties")
    val projectRootPath = layout.projectDirectory.asFile.toPath().toAbsolutePath().normalize()
    inputs.file(reportFile).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(baselineFile).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.upToDateWhen { true }
    doLast {
        val baseline = mutableMapOf<String, Int>()
        baselineFile.asFile.readLines(Charsets.UTF_8)
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .forEach { line ->
                val idx = line.lastIndexOf('=')
                if (idx > 0) {
                    baseline[line.substring(0, idx)] = line.substring(idx + 1).toInt()
                }
            }

        val actual = mutableMapOf<String, Int>()
        val xmlFile = reportFile.get().asFile
        if (xmlFile.isFile) {
            val dbf = DocumentBuilderFactory.newInstance()
            val doc = dbf.newDocumentBuilder().parse(xmlFile)
            val fileNodes = doc.getElementsByTagName("file")
            for (i in 0 until fileNodes.length) {
                val fileEl = fileNodes.item(i) as Element
                val rawName = fileEl.getAttribute("name")
                val rel = try {
                    projectRootPath.relativize(Path.of(rawName).toAbsolutePath().normalize())
                        .toString()
                        .replace('\\', '/')
                } catch (_: Exception) {
                    rawName.replace('\\', '/')
                }
                val violations = fileEl.getElementsByTagName("violation")
                for (j in 0 until violations.length) {
                    val vEl = violations.item(j) as Element
                    val rule = vEl.getAttribute("rule")
                    val key = "$rel|$rule"
                    actual[key] = (actual[key] ?: 0) + 1
                }
            }
        }

        val regressions = mutableListOf<String>()
        for ((key, count) in actual.toSortedMap()) {
            val allowed = baseline[key] ?: 0
            if (count > allowed) {
                regressions.add("$key: actual=$count > baseline=$allowed")
            }
        }
        if (regressions.isNotEmpty()) {
            throw GradleException(
                "PMD ratchet failed with ${regressions.size} new/increased violation(s):\n" +
                    regressions.joinToString("\n") { "  - $it" } +
                    "\nSee build/reports/pmd/main.html for details."
            )
        }
    }
}

spotbugs {
    toolVersion = "4.10.5"
    ignoreFailures = false
    effort = com.github.spotbugs.snom.Effort.DEFAULT
    reportLevel = com.github.spotbugs.snom.Confidence.MEDIUM
    excludeFilter = file("config/spotbugs/exclude.xml")
}

tasks.withType<com.github.spotbugs.snom.SpotBugsTask>().configureEach {
    reports.create("xml") {
        required.set(true)
    }
    reports.create("html") {
        required.set(true)
    }
}

tasks.named("spotbugsTest") {
    enabled = false
}

pitest {
    pitestVersion.set("1.30.2")
    junit5PluginVersion.set("1.2.3")
    targetClasses.set(listOf("procomp.core.*"))
    targetTests.set(listOf("procomp.JUnit5BridgeTest"))
    jvmArgs.set(listOf("-Dprocomp.fast=true"))
    mutationThreshold.set(72)
    threads.set(4)
    outputFormats.set(listOf("XML", "HTML"))
}

val testSourceSet = sourceSets.test.get()

val webAssetsDir = layout.projectDirectory.dir("web")
val buildInfoDir = layout.buildDirectory.dir("generated/build-info")

val generateBuildInfo by tasks.registering {
    group = "build"
    description = "Generates META-INF/procomp-build-info.properties with git commit hash and UTC build timestamp."
    val repoDir = layout.projectDirectory.asFile
    val outputDir = buildInfoDir
    outputs.dir(outputDir)
    outputs.upToDateWhen { false }
    doLast {
        fun runGit(vararg args: String): String? = try {
            val proc = ProcessBuilder(listOf("git") + args)
                .directory(repoDir)
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText().trim() }
            if (proc.waitFor() == 0) out else null
        } catch (_: Exception) {
            null
        }

        val shortHash = runGit("rev-parse", "--short", "HEAD")?.takeIf { it.isNotEmpty() } ?: "unknown"
        val isDirty = runGit("status", "--porcelain")?.isNotEmpty() == true
        val commit = if (isDirty && shortHash != "unknown") "$shortHash-dirty" else shortHash
        val buildTime = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString()

        val propsFile = outputDir.get().file("META-INF/procomp-build-info.properties").asFile
        propsFile.parentFile.mkdirs()
        propsFile.writeText("commit=$commit\nbuildTime=$buildTime\n", Charsets.UTF_8)
    }
}

tasks.jar {
    archiveFileName.set("procomp.jar")
    manifest {
        attributes("Main-Class" to "procomp.cli.Procomp")
    }
    from(webAssetsDir) {
        into("web")
    }
    from(generateBuildInfo)
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

val unitTest by tasks.registering(Test::class) {
    group = "verification"
    description = "Runs fast Level 1-2 unit and in-memory shell/CLI/web tests in parallel."
    testClassesDirs = testSourceSet.output.classesDirs
    classpath = testSourceSet.runtimeClasspath
    useJUnitPlatform()
    inputs.dir(webAssetsDir).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(layout.projectDirectory.file("GLOSSARY.md")).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(layout.projectDirectory.dir("docs")).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(layout.projectDirectory.dir("config/archunit-freeze")).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.property("procomp.levels", "1,2")
    systemProperty("procomp.levels", "1,2")
    systemProperty("junit.jupiter.execution.parallel.enabled", "true")
    systemProperty("junit.jupiter.execution.parallel.mode.default", "concurrent")
    systemProperty("junit.jupiter.execution.parallel.mode.classes.default", "concurrent")
    testLogging {
        events("failed")
        showStandardStreams = false
    }
}

val integrationTest by tasks.registering(Test::class) {
    group = "verification"
    description = "Runs Level 3 platform and real-OS smoke integration tests sequentially."
    testClassesDirs = testSourceSet.output.classesDirs
    classpath = testSourceSet.runtimeClasspath
    useJUnitPlatform {
        excludeTags("ring1")
    }
    shouldRunAfter(unitTest)
    inputs.dir(webAssetsDir).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.property("procomp.levels", "3")
    systemProperty("procomp.levels", "3")
    systemProperty("junit.jupiter.execution.parallel.enabled", "false")
    testLogging {
        events("failed")
        showStandardStreams = false
    }
}

tasks.test {
    // Delegate to independently cacheable unitTest (Levels 1-2) and integrationTest (Level 3).
    enabled = false
    dependsOn(unitTest, integrationTest)
}

spotless {
    // .gitattributes enforces LF on commit; preserve working-tree line endings so Windows worktrees pass spotlessCheck.
    lineEndings = com.diffplug.spotless.LineEnding.PRESERVE
    java {
        target("src/**/*.java", "test/**/*.java", "gradle-test/**/*.java", "e2e/*/src/**/*.java")
        trimTrailingWhitespace()
        endWithNewline()
        removeUnusedImports()
    }
    format("web") {
        target("web/**/*.js", "web/**/*.css", "web/**/*.html")
        trimTrailingWhitespace()
        endWithNewline()
    }
}

val lintWebJs by tasks.registering(JavaExec::class) {
    group = "verification"
    description = "Static & JSDoc type checking of vanilla ES modules in web/*.js via Google Closure Compiler (zero npm)."
    classpath = jsLint
    mainClass.set("com.google.javascript.jscomp.CommandLineRunner")
    val webDirFile = webAssetsDir.asFile
    val projectRootFile = layout.projectDirectory.asFile
    val jsInputs = objects.fileTree().from(webDirFile).matching { include("**/*.js") }
    inputs.files(jsInputs).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.upToDateWhen { true }
    workingDir = projectRootFile
    argumentProviders.add(CommandLineArgumentProvider {
        val inputsList = jsInputs.files
            .sortedBy { it.name }
            .map { projectRootFile.toPath().relativize(it.toPath()).toString().replace('\\', '/') }
        listOf(
            "--checks_only",
            "--language_in=ECMASCRIPT_NEXT",
            "--module_resolution=BROWSER",
            "--warning_level=VERBOSE",
            "--jscomp_error=checkVars",
            "--jscomp_error=checkTypes",
            "--jscomp_error=moduleLoad",
            "--jscomp_error=duplicate",
            "--jscomp_error=const",
            "--jscomp_off=missingProperties",
            "--jscomp_off=deprecated",
        ) + inputsList.flatMap { listOf("--js", it) }
    })
}

val lint by tasks.registering {
    group = "verification"
    description = "Fast inner-loop typecheck, Error Prone + NullAway, SpotBugs + FindSecBugs, PMD ratchet, Web JS Closure check, and Spotless style check."
    dependsOn(
        tasks.compileJava,
        tasks.compileTestJava,
        tasks.named("spotbugsMain"),
        verifyPmdRatchet,
        lintWebJs,
        tasks.named("spotlessCheck"),
    )
}

val fastCheck by tasks.registering {
    group = "verification"
    description = "Fast inner-loop verification: lint + unitTest (Levels 1-2)."
    dependsOn(lint, unitTest)
}

val verifyJep458 by tasks.registering(Exec::class) {
    group = "verification"
    description = "Verifies pure zero-dependency JEP 458 direct source launch of procomp with an empty classpath."
    val launcher = javaToolchains.launcherFor(java.toolchain)
    inputs.dir(layout.projectDirectory.dir("src")).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.upToDateWhen { true }
    environment("CLASSPATH", "")
    executable(launcher.map { it.executablePath.asFile.absolutePath }.get())
    args("--class-path", "", "src/procomp/cli/Procomp.java", "--help")
    environment("JAVA_HOME", launcher.map { it.metadata.installationPath.asFile.absolutePath }.get())
}

val verifyJar by tasks.registering(Exec::class) {
    group = "verification"
    description = "Verifies the assembled procomp.jar is executable standalone with an empty classpath."
    dependsOn(tasks.jar)
    val launcher = javaToolchains.launcherFor(java.toolchain)
    val jarFile = tasks.jar.flatMap { it.archiveFile }
    val workDir = layout.buildDirectory.dir("verify-jar-workdir")
    inputs.file(jarFile).withPathSensitivity(PathSensitivity.NAME_ONLY)
    outputs.upToDateWhen { true }
    environment("CLASSPATH", "")
    environment("JAVA_HOME", launcher.map { it.metadata.installationPath.asFile.absolutePath }.get())
    executable(launcher.map { it.executablePath.asFile.absolutePath }.get())
    workingDir(workDir)
    doFirst {
        workDir.get().asFile.mkdirs()
    }
    argumentProviders.add(CommandLineArgumentProvider {
        listOf("-jar", jarFile.get().asFile.absolutePath, "--help")
    })
}

tasks.javadoc {
    (options as StandardJavadocDocletOptions).apply {
        encoding = "UTF-8"
        charSet = "UTF-8"
        addStringOption("Xdoclint:-missing", "-quiet")
    }
}

publishing {
    publications {
        create<MavenPublication>("mavenJava") {
            from(components["java"])

            pom {
                name.set("procomp")
                description.set(
                    "Process Composer: IDE-aware local microservice process orchestration and hybrid local/remote routing CLI."
                )
                url.set("https://github.com/mattiasgreen/procomp")

                licenses {
                    license {
                        name.set("MIT License")
                        url.set("https://opensource.org/licenses/MIT")
                    }
                }
                developers {
                    developer {
                        id.set("mattiasgreen")
                        name.set("Mattias Green")
                        email.set("mattias.green@gmail.com")
                    }
                }
                scm {
                    connection.set("scm:git:git://github.com/mattiasgreen/procomp.git")
                    developerConnection.set("scm:git:ssh://github.com/mattiasgreen/procomp.git")
                    url.set("https://github.com/mattiasgreen/procomp")
                }
            }
        }
    }
}

signing {
    val signingKey = providers.gradleProperty("signingKey")
        .orElse(providers.environmentVariable("SIGNING_KEY"))
        .orNull
    val signingPassword = providers.gradleProperty("signingPassword")
        .orElse(providers.environmentVariable("SIGNING_PASSWORD"))
        .orNull

    if (signingKey != null) {
        useInMemoryPgpKeys(signingKey, signingPassword)
    } else {
        if (System.getProperty("os.name").lowercase(Locale.ROOT).contains("windows")) {
            val gitGpg = file("C:/Program Files/Git/usr/bin/gpg.exe")
            if (gitGpg.exists() && !project.hasProperty("signing.gnupg.executable")) {
                project.extensions.extraProperties.set("signing.gnupg.executable", gitGpg.absolutePath)
            }
        }
        useGpgCmd()
    }

    setRequired {
        gradle.taskGraph.allTasks.any {
            it.name.startsWith("publish") || it.name.contains("nmcp", ignoreCase = true)
        }
    }
    sign(publishing.publications["mavenJava"])
}

dependencies {
    nmcpAggregation(project(":"))
}

nmcpAggregation {
    centralPortal {
        username.set(
            providers.gradleProperty("sonatypeUsername")
                .orElse(providers.environmentVariable("MAVEN_CENTRAL_USERNAME"))
        )
        password.set(
            providers.gradleProperty("sonatypePassword")
                .orElse(providers.environmentVariable("MAVEN_CENTRAL_PASSWORD"))
        )
        publishingType.set("USER_MANAGED")
    }
}

tasks.named("check") {
    dependsOn(lint, unitTest, integrationTest, verifyJep458, verifyJar, tasks.javadoc)
}

val outerLoop by tasks.registering {
    group = "verification"
    description = "Full outer-loop verification: check (Levels 1-3 + JEP 458) + scenarios/demos + real E2E topology + Playwright Web UI."
    dependsOn(
        tasks.named("check"),
        ":e2e:scenarios:check",
        ":e2e:runner:check",
        ":e2e:runner:e2eTest",
        ":e2e:web-ui:uiE2eTest",
    )
}
