plugins {
    id("ledgerline.java-library")
}

// Who is calling a service, what they may do, and for which tenant (ADR-0030).
dependencies {
    api(project(":libs:common"))
    api("org.springframework.boot:spring-boot-starter-webmvc")
    api("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
    api("org.springframework.boot:spring-boot-starter-security-oauth2-client")
    api("io.micrometer:micrometer-core")

    testImplementation(project(":libs:test-support"))
}
