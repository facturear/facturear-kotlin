import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    kotlin("jvm") version "2.4.21"
    kotlin("plugin.serialization") version "2.4.21"
    `java-library`
    `maven-publish`
}

group = "ar.facture"
version = "0.1.0"
description = "SDK de facture.ar: facturas electrónicas de ARCA (ex AFIP) con CAE desde Kotlin."

repositories {
    mavenCentral()
}

dependencies {
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    testImplementation(kotlin("test"))
    testImplementation(platform("org.junit:junit-bom:5.14.5"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    explicitApi()
    // Lo puede usar quien todavía compila con Kotlin 2.1
    coreLibrariesVersion = "2.2.0"
    compilerOptions {
        jvmTarget = JvmTarget.JVM_11
        languageVersion = KotlinVersion.KOTLIN_2_2
        apiVersion = KotlinVersion.KOTLIN_2_2
        freeCompilerArgs.add("-Xjdk-release=11")
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
    withSourcesJar()
}

tasks.test {
    useJUnitPlatform()
    // Gradle necesita Java 17 o más nuevo; los tests corren en otra versión con -PtestJdk=11
    providers.gradleProperty("testJdk").orNull?.let { jdk ->
        javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(jdk) }
    }
    // Dependen de un servidor: no sirven los resultados guardados
    outputs.upToDateWhen { false }
    testLogging { events("passed", "failed") }
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
            pom {
                name = "facturear-kotlin"
                description = project.description
                url = "https://www.facture.ar/developers"
                licenses {
                    license {
                        name = "MIT"
                        url = "https://opensource.org/license/mit"
                    }
                }
                developers {
                    developer {
                        name = "facture.ar"
                        url = "https://www.facture.ar"
                    }
                }
                scm {
                    url = "https://github.com/facturear/facturear-kotlin"
                    connection = "scm:git:https://github.com/facturear/facturear-kotlin.git"
                }
                issueManagement {
                    url = "https://github.com/facturear/facturear-kotlin/issues"
                }
            }
        }
    }
}
