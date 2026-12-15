plugins {
    id("com.android.library") version "9.3.1"
    id("maven-publish")
}

group = "ro.quicksend"
version = "1.0.0"

android {
    namespace = "ro.quicksend.sdk"
    compileSdk = 36

    defaultConfig {
        minSdk = 23
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    publishing {
        singleVariant("release") { withSourcesJar() }
    }
}

kotlin { explicitApi() }

// Nothing but Android itself: no dependencies to clash with the app's.
dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20180813") // Android's own org.json is only a stub on the computer
}

// Maven Central: `publishReleasePublicationToCentralRepository` writes to build/central what Central
// asks for; it is signed and uploaded apart.
val readme by tasks.registering(Jar::class) {
    description = "Central asks for a javadoc jar; the documentation is the README."
    archiveClassifier = "javadoc"
    from(rootProject.file("README.md"))
}
val staging = layout.buildDirectory.dir("central")

publishing {
    publications {
        register<MavenPublication>("release") {
            artifactId = "quicksend"
            artifact(readme)
            afterEvaluate { from(components["release"]) }
            pom {
                name = "QuickSend"
                description = "QuickSend în aplicațiile Android: evenimente, clientul recunoscut, telefonul înregistrat pentru push."
                url = "https://quicksend.ro/docs/api#aplicatii"
                licenses {
                    license {
                        name = "MIT License"
                        url = "https://opensource.org/license/mit"
                    }
                }
                developers {
                    developer {
                        name = "UP2DATE"
                        organization = "UP2DATE"
                        organizationUrl = "https://www.up2date.ro"
                    }
                }
                scm {
                    url = "https://github.com/Up2dateSoftware/quicksend-mobile"
                    connection = "scm:git:https://github.com/Up2dateSoftware/quicksend-mobile.git"
                    developerConnection = "scm:git:ssh://git@github.com/Up2dateSoftware/quicksend-mobile.git"
                }
            }
        }
    }
    repositories {
        maven {
            name = "central"
            url = uri(staging)
        }
    }
}

val cleanCentral by tasks.registering(Delete::class) { delete(staging) }
tasks.matching { it.name == "publishReleasePublicationToCentralRepository" }.configureEach { dependsOn(cleanCentral) }
