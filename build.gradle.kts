import java.util.Locale
import net.ltgt.gradle.errorprone.CheckSeverity
import net.ltgt.gradle.errorprone.errorprone

import java.time.Instant
import java.time.temporal.ChronoUnit

plugins {
    java
    `maven-publish`
    signing
    id("com.diffplug.spotless") version "8.11.0"
    id("net.ltgt.errorprone") version "5.2.0"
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
    jsLint("com.google.javascript:closure-compiler:v20261123")

    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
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
    useJUnitPlatform()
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
    description = "Fast inner-loop typecheck, Error Prone + NullAway static analysis, Web JS Closure check, and Spotless style check."
    dependsOn(tasks.compileJava, tasks.compileTestJava, lintWebJs, tasks.named("spotlessCheck"))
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
