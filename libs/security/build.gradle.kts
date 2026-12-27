plugins {
    id("ledgerline.java-library")
}

// Who is calling a service, and for which tenant (ADR-0030).
dependencies {
    api(project(":libs:common"))
    api("org.springframework.boot:spring-boot-starter-webmvc")

    testImplementation(project(":libs:test-support"))
}
