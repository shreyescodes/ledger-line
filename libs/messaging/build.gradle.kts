plugins {
    id("ledgerline.java-library")
}

// Transactional outbox, inbox and event schemas, for services that publish or consume events
// (ADR-0017 to ADR-0019). Unlike libs/common this uses Spring, so only adapters and config touch it.
dependencies {
    api(project(":libs:common"))
    api(project(":libs:tenancy"))
    api("org.springframework.boot:spring-boot-starter-jdbc")
    api("org.springframework.boot:spring-boot-starter-kafka")
    api("tools.jackson.core:jackson-databind")
    api("io.micrometer:micrometer-core")

    testImplementation(project(":libs:test-support"))
    testRuntimeOnly("org.postgresql:postgresql")
}
