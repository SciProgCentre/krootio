plugins {
    kotlin("jvm") version "2.3.20"
    application
}

application {
    mainClass.set("monkey1.MainKt")
}

group = "monkey1"
version = "1.0-SNAPSHOT"

repositories {
    mavenCentral()
    maven("https://repo.kotlin.link")
}

dependencies {
    testImplementation(kotlin("test"))

    implementation("space.kscience:dataforge-meta:0.11.1")


    implementation("org.lz4:lz4-java:1.8.0") // tag L4, compression codes 4xx
    implementation("org.tukaani:xz:1.10") // tag XZ, compression codes 2xx
    implementation("com.github.luben:zstd-jni:1.5.6-8") // tag ZS, compression codes 5xx

    testImplementation("org.junit.jupiter:junit-jupiter:5.9.2")

}

kotlin {
    jvmToolchain(25)
}

tasks.test {
    useJUnitPlatform()
}