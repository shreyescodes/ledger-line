plugins {
    id("ledgerline.java-library")
}

// Plain Java only: no Spring here (enforced by ArchUnit, see ADR-0008).
dependencies {
    api(libs.uuid.creator)
    // The logging API, without an implementation. The services bring that.
    implementation("org.slf4j:slf4j-api")

    testImplementation(project(":libs:test-support"))
}
