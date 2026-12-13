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
    implementation(compose.material)
}

compose.desktop {
    application {
        mainClass = "ir.gymecosystem.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Deb, TargetFormat.Msi, TargetFormat.Dmg)
            modules("java.naming", "java.sql", "jdk.unsupported") // needed by Apache HttpClient at runtime
            packageName = "GymEcosystem"
            packageVersion = "1.0.0" // Dmg requires MAJOR >= 1
            vendor = "GYM ECOSYSTEM"
        }
    }
}
