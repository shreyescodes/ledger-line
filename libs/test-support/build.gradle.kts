plugins {
    id("ledgerline.java-library")
}

// Test helpers shared by all services. Only ever used as a test dependency.
dependencies {
    api(project(":libs:common"))
    api("org.springframework.boot:spring-boot-starter-test")
    api("org.springframework.boot:spring-boot-testcontainers")
    api("org.testcontainers:testcontainers-postgresql")
    api("org.testcontainers:testcontainers-kafka")
    // @ServiceConnection for the Kafka container, and a plain consumer to read topics with.
    api("org.springframework.boot:spring-boot-kafka")
    api("io.opentelemetry:opentelemetry-sdk-trace")
    api("org.awaitility:awaitility")
    api(libs.archunit.junit5)
    implementation(libs.json.schema.validator)
    // The dashboard's contract is YAML (ADR-0046).
    implementation("tools.jackson.dataformat:jackson-dataformat-yaml")
    // Signs the tokens of the fake identity provider.
    implementation("org.springframework.security:spring-security-oauth2-jose")
    // Only for the Postgres configuration and the endpoint checks, whose users have them anyway.
    compileOnly("org.springframework:spring-jdbc")
    compileOnly("org.springframework:spring-webmvc")
}
