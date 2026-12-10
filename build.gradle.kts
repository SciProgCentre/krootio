plugins {
    alias(libs.plugins.kotlin.jvm)
    kotlin("plugin.serialization") version "2.0.21"
    application
    `maven-publish`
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

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
        }
    }
}

dependencies {
    testImplementation(libs.kotlin.test)

    implementation(libs.bundles.compression)

    testImplementation(libs.junit.jupiter)

    implementation("space.kscience:dataforge-meta:0.13.0")

    implementation("space.kscience:visionforge-jupyter-common-jvm:0.5.2")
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
