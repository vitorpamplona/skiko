import java.util.zip.ZipFile

// Publishes the jars amethyst/build.sh made (see ../README.md). A build of its own, so Skiko's stays as
// JetBrains wrote it.
plugins {
    base
    `maven-publish`
    id("com.vitorpamplona.magpie.publish") version "0.2.3"
}

val skikoVersion: String by project
val jbrApiVersion: String by project
val kotlinVersion: String by project
val coroutinesVersion: String by project

group = "com.vitorpamplona.skiko"
version = providers.gradleProperty("releaseVersion").getOrElse("$skikoVersion-SNAPSHOT")
require(version.toString().startsWith("$skikoVersion-")) {
    "releaseVersion must be $skikoVersion-<number>, the Skiko version this branch is based on, but is $version"
}

val jars = layout.projectDirectory.dir("../build/jars")

/** The built jar plus what the Apache License asks for: the license, the notice and what we changed. */
fun licensed(artifact: String, vararg required: String) =
    tasks.register<Jar>("${artifact}Jar") {
        val built = jars.file("$artifact.jar")
        archiveBaseName.set(artifact)
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
        from(zipTree(built)) { exclude("META-INF/MANIFEST.MF") }
        into("META-INF") { from("../../LICENSE", "../../NOTICE", "../CHANGES.md") }
        doFirst {
            ZipFile(built.asFile).use { zip ->
                required.forEach { checkNotNull(zip.getEntry(it)) { "$built has no $it" } }
            }
        }
    }

val awt = licensed("skiko-awt", "org/jetbrains/skiko/swing/PartialSoftwareSwingRenderer.class")
// Both architectures in a release (-PallArchitectures=true); locally, those that were built.
val allArchitectures = providers.gradleProperty("allArchitectures").map(String::toBoolean).getOrElse(false)
val runtimes =
    listOf("x64", "arm64").filter { allArchitectures || jars.file("skiko-awt-runtime-linux-$it.jar").asFile.isFile }.associateWith { arch ->
        licensed("skiko-awt-runtime-linux-$arch", "libskiko-linux-$arch.so", "libskiko-linux-$arch.so.sha256")
    }

magpie { rootArtifact.set("skiko-awt") }

publishing {
    publications {
        create<MavenPublication>("skikoAwt") {
            artifactId = "skiko-awt"
            artifact(awt)
            pom {
                name = "Skiko AWT for Amethyst"
                withXml {
                    val dependencies = asNode().appendNode("dependencies")
                    listOf(
                        Triple("org.jetbrains.runtime", "jbr-api", jbrApiVersion),
                        Triple("org.jetbrains.kotlin", "kotlin-stdlib", kotlinVersion),
                        Triple("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", coroutinesVersion),
                    ).forEach { (groupId, artifactId, version) ->
                        dependencies.appendNode("dependency").apply {
                            appendNode("groupId", groupId)
                            appendNode("artifactId", artifactId)
                            appendNode("version", version)
                            appendNode("scope", "runtime")
                        }
                    }
                }
            }
        }
        runtimes.forEach { (arch, jar) ->
            create<MavenPublication>("skikoAwtRuntimeLinux${arch.replaceFirstChar(Char::uppercase)}") {
                artifactId = "skiko-awt-runtime-linux-$arch"
                artifact(jar)
                pom { name = "Skiko AWT runtime for Amethyst, Linux $arch" }
            }
        }
        withType<MavenPublication>().configureEach {
            pom {
                description = "JetBrains Skiko $skikoVersion with Amethyst's Linux patches. Not a JetBrains release."
                url = "https://github.com/vitorpamplona/skiko"
                licenses {
                    license {
                        name = "The Apache License, Version 2.0"
                        url = "https://www.apache.org/licenses/LICENSE-2.0.txt"
                    }
                }
                scm {
                    url = "https://github.com/vitorpamplona/skiko"
                    connection = "scm:git:https://github.com/vitorpamplona/skiko.git"
                }
            }
        }
    }
    repositories {
        // For trying a build in Amethyst before it is released: -PskikoForkDir=<skiko>/amethyst/build/repo.
        maven {
            name = "buildRepo"
            url = uri("../build/repo")
        }
    }
}
