import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins { kotlin("jvm"); kotlin("plugin.serialization") }
kotlin {
    jvmToolchain(21)                       // compile with the JDK 21 that CI provides...
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }  // ...but emit Java 17 bytecode so Android can consume it
}
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
dependencies {
    implementation(project(":shared"))
    implementation("io.ktor:ktor-client-core:2.3.12")
    implementation("io.ktor:ktor-client-apache:2.3.12")
    implementation("io.ktor:ktor-client-content-negotiation:2.3.12")
    implementation("io.ktor:ktor-serialization-kotlinx-json:2.3.12")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    testImplementation(kotlin("test"))
    testImplementation(project(":backend"))
    testImplementation("io.ktor:ktor-server-netty:2.3.12")
    testImplementation("io.ktor:ktor-server-test-host:2.3.12")
    testImplementation("com.h2database:h2:2.2.224")
    testImplementation("org.flywaydb:flyway-core:10.17.2")
    testImplementation("org.slf4j:slf4j-nop:2.0.16")
}
