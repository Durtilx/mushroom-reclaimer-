plugins {
    // 26.1 needs the new Loom plugin id (net.fabricmc.fabric-loom), Loom 1.15+ and Gradle 9.4+.
    id("net.fabricmc.fabric-loom") version "1.15-SNAPSHOT"
}

base {
    archivesName = property("archives_base_name") as String
}

group = property("maven_group") as String
version = property("mod_version") as String

repositories {
    maven("https://maven.meteordev.org/releases") { name = "Meteor releases" }
    maven("https://maven.meteordev.org/snapshots") { name = "Meteor snapshots" }
}

dependencies {
    minecraft("com.mojang:minecraft:${property("minecraft_version")}")

    // Unobfuscated Minecraft: plain implementation/compileOnly, no modImplementation, no mappings.
    implementation("net.fabricmc:fabric-loader:${property("loader_version")}")
    implementation("meteordevelopment:meteor-client:${property("meteor_version")}")

    // Baritone is no longer bundled in Meteor. Drop the Baritone jar for 26.1 into ./libs
    // (see libs/README.txt). It is only used to compile against and to run the dev client;
    // it is NOT packed into the addon jar.
    implementation(fileTree("libs") { include("*.jar") })
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
    withSourcesJar()
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 25
    options.encoding = "UTF-8"
}

tasks.processResources {
    val props = mapOf(
        "version" to project.version,
        "mc_version" to "~26.1"
    )
    inputs.properties(props)
    filesMatching("fabric.mod.json") {
        expand(props)
    }
}
