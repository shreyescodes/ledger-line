plugins {
    id("ledgerline.spring-boot-service")
}

dependencies {
    implementation(project(":libs:messaging"))
    implementation(project(":libs:security"))
    implementation(project(":libs:tenancy"))
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.flywaydb:flyway-database-postgresql")
    // The core modules, not the Spring Boot starter: the saga has to ask the breaker for permission
    // before it saves that it is about to call the PSP (ADR-0021).
    implementation(libs.bundles.resilience4j)
    // Not Spring Data Redis: it would add a health check, and payments must go on without Redis (ADR-0032).
    implementation(libs.bucket4j.core)
    implementation(libs.bucket4j.lettuce)
    implementation("io.lettuce:lettuce-core")
    runtimeOnly("org.postgresql:postgresql")
}

// What the dashboard expects of this service. Tests check real answers against it (ADR-0046).
tasks.processTestResources {
    from(rootProject.file("web/ops-dashboard/openapi.yaml"))
}
