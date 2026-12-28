plugins {
    id("ledgerline.java-library")
}

// Who is calling a service, what they may do, and for which tenant (ADR-0030).
dependencies {
    api(project(":libs:common"))
    api("org.springframework.boot:spring-boot-starter-webmvc")
    // Not yet for the services: with these on their classpath they'd refuse every request.
    compileOnly("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
    compileOnly("org.springframework.boot:spring-boot-starter-security-oauth2-client")
    api("io.micrometer:micrometer-core")

    testImplementation(project(":libs:test-support"))
    testImplementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
    testImplementation("org.springframework.boot:spring-boot-starter-security-oauth2-client")
}
