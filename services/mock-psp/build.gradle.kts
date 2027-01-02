plugins {
    id("ledgerline.spring-boot-service")
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-validation")
}

// What the dashboard expects of this service. Tests check real answers against it (ADR-0046).
tasks.processTestResources {
    from(rootProject.file("web/ops-dashboard/openapi.yaml"))
}
