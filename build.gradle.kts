import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.plugin.KotlinPublicationFormat

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.maven.publish)
    `maven-publish`
}

group = "space.kscience"
version = "1.0-dev"

description = "KRootIO - a library for reading CERN ROOT files"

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

    @OptIn(ExperimentalKotlinGradlePluginApi::class)
    publishing {
        publicationFormat.set(KotlinPublicationFormat.KOTLIN_ARCHIVE)
    }

}

publishing {
    repositories{
        maven{
            name = "spc"
            url = uri("https://maven.sciprog.center/kscience")
        }
    }
    publications.withType<MavenPublication>().configureEach {
        pom {
            name.set("KRootIO")
            description.set("A description of what my library does.")
            url.set("https://git.sciprog.center/kscience/krootio")
            licenses {
                license {
                    name.set("The Apache License, Version 2.0")
                    url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                    distribution.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                }
            }
            developers {
                developer {
                    id.set("SPC")
                    name.set("Scientific programming centre")
                    organization.set("SPC")
                    organizationUrl.set("https://sciprog.center/")
                }
                developer {
                    id.set("mon-key1")
                    name.set("Ilya Morozov")
                }
            }
            scm {
                url.set("https://git.sciprog.center/kscience/krootio")
            }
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