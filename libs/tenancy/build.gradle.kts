plugins {
    id("ledgerline.java-library")
}

// Tenant isolation for services with a database (invariant I9, ADR-0028 and ADR-0029): tells
// Postgres which tenant each connection works for, and keeps cross-tenant work on its own role.
dependencies {
    api(project(":libs:common"))
    api("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("io.micrometer:micrometer-core")

    testImplementation(project(":libs:test-support"))
    testRuntimeOnly("org.postgresql:postgresql")
}
