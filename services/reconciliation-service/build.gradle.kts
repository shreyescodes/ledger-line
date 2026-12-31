plugins {
    id("ledgerline.spring-boot-service")
}

dependencies {
    implementation(project(":libs:security"))
    implementation(project(":libs:tenancy"))
    implementation("org.springframework.boot:spring-boot-starter-batch-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.flywaydb:flyway-database-postgresql")
    runtimeOnly("org.postgresql:postgresql")
}

// What the dashboard expects of this service. Tests check real answers against it (ADR-0046).
tasks.processTestResources {
    from(rootProject.file("web/ops-dashboard/openapi.yaml"))
}
