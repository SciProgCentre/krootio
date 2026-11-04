plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

application {
    mainClass.set("space.kscience.krootio.MainKt")
}

group = "space.kscience.krootio"
version = "1.0-SNAPSHOT"

repositories {
    mavenCentral()
    maven("https://repo.kotlin.link")
}

dependencies {
    testImplementation(libs.kotlin.test)

    implementation(libs.dataforge.meta)

    implementation(libs.bundles.compression)

    testImplementation(libs.junit.jupiter)

    // implementation("space.kscience:cern-root-loader:0.5.2")
}

kotlin {
    jvmToolchain(25)
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "2g"
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = true
    }
}
