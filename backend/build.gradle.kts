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
    implementation(project(":shared"))
    implementation("io.ktor:ktor-server-core:2.3.12")
    implementation("io.ktor:ktor-server-netty:2.3.12")
    implementation("io.ktor:ktor-server-content-negotiation:2.3.12")
    implementation("io.ktor:ktor-serialization-jackson:2.3.12")
    implementation("io.ktor:ktor-server-auth:2.3.12")
    implementation("io.ktor:ktor-server-call-logging:2.3.12")
    implementation("org.jetbrains.exposed:exposed-core:0.53.0")
    implementation("org.jetbrains.exposed:exposed-jdbc:0.53.0")
    implementation("org.jetbrains.exposed:exposed-java-time:0.53.0")
    implementation("com.h2database:h2:2.2.224")
    implementation("org.flywaydb:flyway-core:10.17.2")
    implementation("io.jsonwebtoken:jjwt-api:0.12.6")
    runtimeOnly("io.jsonwebtoken:jjwt-impl:0.12.6")
    runtimeOnly("io.jsonwebtoken:jjwt-jackson:0.12.6")
    runtimeOnly("org.slf4j:slf4j-simple:2.0.16")
    testImplementation(kotlin("test"))
    testImplementation("io.ktor:ktor-server-test-host:2.3.12")
    testImplementation("io.ktor:ktor-client-content-negotiation:2.3.12")
    testImplementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    testImplementation("org.slf4j:slf4j-nop:2.0.16")
}

// Self-contained runnable JAR (server + all deps, incl. runtime-only jjwt/slf4j):
//   ./gradlew :backend:fatJar  ->  backend/build/libs/gym-backend-all.jar
//   run with:  java -jar gym-backend-all.jar
val fatJar = tasks.register<Jar>("fatJar") {
    archiveFileName.set("gym-backend-all.jar")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    manifest { attributes("Main-Class" to "ir.gymecosystem.backend.ApplicationKt") }
    from(sourceSets.main.get().output)
    from({
        configurations.runtimeClasspath.get().filter { it.name.endsWith(".jar") }.map { zipTree(it) }
    })
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "module-info.class")
}
// attach to `assemble` so CI gets it automatically on standard lifecycle
tasks.named("assemble") { dependsOn(fatJar) }
