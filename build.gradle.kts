plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    `maven-publish`
}

group = "space.kscience.krootio"
version = "1.0"

repositories {
    mavenCentral()
    maven("https://repo.kotlin.link")
}

kotlin {
    jvmToolchain(25)

    jvm {
        mainRun {
            mainClass.set("space.kscience.krootio.MainKt")
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.dataforge.meta)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
        jvmMain.dependencies {
            implementation(libs.bundles.compression)
            implementation(libs.visionforge.jupyter.common)
        }
        jvmTest.dependencies {
            implementation(libs.junit.jupiter)
        }
    }

}

tasks.named<Test>("jvmTest") {
    useJUnitPlatform()
    maxHeapSize = "2G"
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = true
    }
}