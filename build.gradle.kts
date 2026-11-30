plugins {
    java
    application
    id("com.gradleup.shadow") version "9.2.2"
}

group = "dev.viasauerbraten"
version = "0.1.0"

repositories {
    mavenCentral()
    maven("https://central.sonatype.com/repository/maven-snapshots/") {
        content { includeModule("net.minestom", "minestom") }
    }
}

dependencies {
    implementation("net.minestom:minestom:26_3-SNAPSHOT")
    implementation("org.slf4j:slf4j-simple:2.0.17")
    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(25)) }
}

application {
    mainClass.set("dev.viasauerbraten.Main")
}

tasks.test {
    useJUnitPlatform()
    // live integration tests (e.g. LiveServerIT) run only with -Dlive=true
    systemProperty("live", System.getProperty("live") ?: "false")
    System.getProperty("crc")?.let { systemProperty("crc", it) }
    if (System.getProperty("live") == "true") {
        outputs.upToDateWhen { false }
        testLogging { showStandardStreams = true }
    }
}

tasks.named<JavaExec>("run") {
    workingDir = projectDir
    standardInput = System.`in`
    System.getProperty("via.disable")?.let { systemProperty("via.disable", it) }
}

tasks.register<JavaExec>("exportWorld") {
    group = "application"
    description = "Exports a Sauerbraten map as a Minecraft singleplayer world (-Pmap=venice -Pout=export/venice)"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("dev.viasauerbraten.tools.WorldExporter")
    workingDir = projectDir
    val map = (project.findProperty("map") as String?) ?: "venice"
    args(map, (project.findProperty("out") as String?) ?: "export/$map")
}
