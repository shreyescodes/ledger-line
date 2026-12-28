plugins {
    id("ledgerline.spring-boot-service")
}

dependencies {
    implementation(project(":libs:messaging"))
    implementation(project(":libs:tenancy"))
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.flywaydb:flyway-database-postgresql")
    runtimeOnly("org.postgresql:postgresql")
}
