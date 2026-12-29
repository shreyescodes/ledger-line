plugins {
    id("ledgerline.java-library")
}

// How every service reports what it does: logs, metrics and traces look the same everywhere
// (ADR-0036). Services get it through the ledgerline.spring-boot-service plugin.
dependencies {
    api(project(":libs:common"))
    api("org.springframework.boot:spring-boot-starter-opentelemetry") {
        // It would push our metrics to a server. Prometheus fetches them.
        exclude(group = "io.micrometer", module = "micrometer-registry-otlp")
    }
    implementation("org.springframework:spring-web")
    compileOnly("jakarta.servlet:jakarta.servlet-api")

    testImplementation(project(":libs:test-support"))
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("tools.jackson.core:jackson-databind")
    testImplementation("io.opentelemetry:opentelemetry-sdk-testing")
}
