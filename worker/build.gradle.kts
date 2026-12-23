plugins {
    java
}

group = "ru.lansolver"
version = "0.1.0"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    implementation(project(":numerical-core"))
    implementation("tools.jackson.core:jackson-databind:3.1.8")
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    constraints {
        testImplementation("org.jspecify:jspecify:1.0.1")
    }
}

dependencyLocking {
    lockAllConfigurations()
}

tasks.withType<Test> {
    useJUnitPlatform()
}

val workerJar = tasks.register<Jar>("workerJar") {
    group = "build"
    description = "Executable worker JAR including the numerical core and JSON dependencies"
    archiveFileName.set("lansolver-worker.jar")
    manifest.attributes["Main-Class"] = "ru.lansolver.worker.WorkerMain"
    dependsOn(configurations.runtimeClasspath)
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(sourceSets.main.get().output)
    from(configurations.runtimeClasspath.get().map { if (it.isDirectory) it else zipTree(it) })
    exclude("META-INF/*.SF", "META-INF/*.RSA", "META-INF/*.DSA", "module-info.class", "META-INF/versions/**/module-info.class")
    manifest.attributes["Multi-Release"] = "true"
}

tasks.assemble {
    dependsOn(workerJar)
}
