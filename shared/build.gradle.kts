import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins { kotlin("jvm") }
kotlin {
    jvmToolchain(21)                       // compile with the JDK 21 that CI provides...
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }  // ...but emit Java 17 bytecode so Android can consume it
}
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
dependencies {
    testImplementation(kotlin("test"))
}
