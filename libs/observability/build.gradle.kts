plugins {
    id("ledgerline.java-library")
}

// How every service reports what it does: logs, metrics and traces look the same everywhere
// (ADR-0036). Services get it through the ledgerline.spring-boot-service plugin.
dependencies {
    api(project(":libs:common"))

    testImplementation(project(":libs:test-support"))
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("tools.jackson.core:jackson-databind")
}
