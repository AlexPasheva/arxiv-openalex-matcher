plugins {
    java
    application
    id("com.gradleup.shadow") version "8.3.6"
}

group = "com.arxivmatcher"
version = "1.0"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

application {
    mainClass = "com.arxivmatcher.ArxivOpenAlexMatcher"
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("com.fasterxml.jackson.core:jackson-databind:2.18.2")
    implementation("org.apache.commons:commons-text:1.12.0")
}

tasks.shadowJar {
    archiveClassifier = ""
}
