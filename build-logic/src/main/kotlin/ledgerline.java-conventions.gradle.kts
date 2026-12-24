// Shared setup for every Java module: toolchain, versions, formatting,
// static analysis, tests and dependency locking (ADR-0007).

import net.ltgt.gradle.errorprone.errorprone

plugins {
    java
    id("com.diffplug.spotless")
    id("net.ltgt.errorprone")
}

val libs = the<VersionCatalogsExtension>().named("libs")

group = "dev.ledgerline"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(libs.findVersion("java").get().requiredVersion)
    }
}

dependencies {
    // Spring Boot's BOM decides the versions of everything it manages.
    implementation(platform(libs.findLibrary("spring-boot-dependencies").get()))
    errorprone(libs.findLibrary("errorprone-core").get())
    // Only the version, and only where something else brings the library in.
    constraints {
        implementation(libs.findLibrary("lz4-java").get()) { because("CVE-2026-106451") }
        implementation(libs.findLibrary("snappy-java").get()) {
            because("CVE-2026-108106, CVE-2026-93451, CVE-2026-93452")
        }
    }

    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("org.assertj:assertj-core")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-parameters", "-Xlint:all,-processing", "-Werror"))
    options.errorprone.disableWarningsInGeneratedCode = true
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // Lets a property-test failure be replayed: ./gradlew test -Dproperty.seed=N -Dproperty.tries=1
    listOf("property.seed", "property.tries").forEach { name ->
        providers.systemProperty(name).orNull?.let { systemProperty(name, it) }
    }
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

spotless {
    java {
        palantirJavaFormat(libs.findVersion("palantir-java-format").get().requiredVersion)
        removeUnusedImports()
        trimTrailingWhitespace()
        endWithNewline()
    }
}

// Every resolved dependency is pinned in gradle.lockfile, which also lets Trivy
// scan the exact versions. Refresh with: ./gradlew resolveAndLockAll --write-locks
dependencyLocking {
    lockAllConfigurations()
}

tasks.register("resolveAndLockAll") {
    notCompatibleWithConfigurationCache("resolves configurations at execution time")
    doFirst {
        require(gradle.startParameter.isWriteDependencyLocks) { "run with --write-locks" }
    }
    doLast {
        configurations.filter { it.isCanBeResolved }.forEach { it.resolve() }
    }
}
