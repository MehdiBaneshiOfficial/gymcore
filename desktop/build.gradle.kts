import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm")
    id("org.jetbrains.compose") version "1.6.11"
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21"
}
kotlin { jvmToolchain(21) }

dependencies {
    implementation(project(":shared"))
    implementation(project(":client"))
    implementation("io.ktor:ktor-client-core:2.3.12")
    implementation("io.ktor:ktor-client-apache:2.3.12")
    implementation(compose.desktop.currentOs)
}

compose.desktop {
    application {
        mainClass = "ir.gymecosystem.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Deb, TargetFormat.Msi, TargetFormat.Dmg)
            packageName = "GymEcosystem"
            packageVersion = "0.1.0"
            vendor = "GYM ECOSYSTEM"
        }
    }
}
