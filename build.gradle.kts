plugins {
    `java-library`
    `maven-publish`
    id("io.papermc.paperweight.userdev") version "2.0.0-beta.21"
    id("com.gradleup.shadow") version "9.3.0"
}

group = "com.stackmc"
version = "1.0.0"
description = "Asynchronous building tools for Paper: selections, patterns, masks, expressions, splines, " +
        "sculpting, textures, brushes, schematics, quick-action dialogs and the Axiom mod."

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

repositories {
    mavenLocal()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.viaversion.com") {
        content { includeGroup("com.viaversion") }
    }
    maven("https://maven.enginehub.org/repo/") {
        content {
            includeGroup("com.sk89q.worldguard")
            includeGroup("com.sk89q.worldedit")
            includeGroup("com.sk89q.worldguard.worldguard-libs")
            includeGroup("com.sk89q.worldedit.worldedit-libs")
        }
    }
    maven("https://maven.playpro.com") {
        content { includeGroup("net.coreprotect") }
    }
    mavenCentral()
}

dependencies {
    paperweight.paperDevBundle(providers.gradleProperty("paperVersion").get())

    compileOnly("org.projectlombok:lombok:1.18.48")
    annotationProcessor("org.projectlombok:lombok:1.18.48")
    testCompileOnly("org.projectlombok:lombok:1.18.48")
    testAnnotationProcessor("org.projectlombok:lombok:1.18.48")
    testImplementation("org.junit.jupiter:junit-jupiter:5.14.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    // Axiom port (com.moulberry.axiom, from AxiomPaper 6.0.1, MIT)
    implementation("com.github.luben:zstd-jni:1.5.5-4")
    compileOnly("net.luckperms:api:5.4")
    compileOnly("com.viaversion:viaversion-api:5.4.2-SNAPSHOT")
    compileOnly("com.sk89q.worldguard:worldguard-bukkit:7.0.9-SNAPSHOT")
    compileOnly(platform("com.intellectualsites.bom:bom-newest:1.37"))
    compileOnly("com.intellectualsites.plotsquared:plotsquared-core")
    compileOnly("com.intellectualsites.plotsquared:plotsquared-bukkit") { isTransitive = false }
    compileOnly("net.coreprotect:coreprotect:22.4")
}

tasks {
    compileJava {
        options.encoding = Charsets.UTF_8.name()
        options.release.set(25)
    }
    processResources {
        filteringCharset = Charsets.UTF_8.name()
        val props = mapOf("version" to project.version)
        inputs.properties(props)
        filesMatching("paper-plugin.yml") {
            expand(props)
        }
    }
    test {
        useJUnitPlatform()
    }
    shadowJar {
        archiveClassifier.set("")
    }
    jar {
        archiveClassifier.set("plain")
    }
    assemble {
        dependsOn(shadowJar)
    }
}

publishing {
    publications.create<MavenPublication>("maven") {
        artifactId = "Trowel"
        artifact(tasks.shadowJar)
    }
}
