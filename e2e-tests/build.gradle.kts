import org.gradle.api.tasks.PathSensitivity

plugins {
    id("ledgerline.java-conventions")
}

// Runs the real service jars as separate processes against real Postgres and Kafka, so a test can
// kill one of them. It knows the services only from the outside: HTTP, topics and tables.
dependencies {
    testImplementation(project(":libs:messaging"))
    testImplementation(project(":libs:test-support"))
    testRuntimeOnly("org.postgresql:postgresql")
}

val services = listOf("ledger-service", "notification-service", "payment-service", "mock-psp", "reconciliation-service")

tasks.named<Test>("test") {
    services.forEach { service ->
        val jar = rootProject.layout.projectDirectory.file("services/$service/build/libs/$service.jar")
        dependsOn(":services:$service:bootJar")
        inputs.file(jar).withPropertyName("$service.jar").withPathSensitivity(PathSensitivity.NONE)
        systemProperty("e2e.$service.jar", jar.asFile.absolutePath)
    }
    val databases = rootProject.layout.projectDirectory.file("infra/compose/postgres/init/01-service-databases.sh")
    inputs.file(databases).withPropertyName("databases").withPathSensitivity(PathSensitivity.NONE)
    systemProperty("e2e.databases", databases.asFile.absolutePath)
    systemProperty("e2e.logs", layout.buildDirectory.dir("service-logs").get().asFile.absolutePath)
}
