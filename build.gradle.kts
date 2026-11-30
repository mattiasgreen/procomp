import net.ltgt.gradle.errorprone.CheckSeverity
import net.ltgt.gradle.errorprone.errorprone

plugins {
    java
    id("com.diffplug.spotless") version "8.11.0"
    id("net.ltgt.errorprone") version "5.2.0"
}

repositories {
    mavenCentral()
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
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

tasks.jar {
    archiveFileName.set("procomp.jar")
    manifest {
        attributes("Main-Class" to "procomp.cli.Procomp")
    }
    from(webAssetsDir) {
        into("web")
    }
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
    lineEndings = com.diffplug.spotless.LineEnding.UNIX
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

tasks.named("check") {
    dependsOn(lint, unitTest, integrationTest, verifyJep458, verifyJar)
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
