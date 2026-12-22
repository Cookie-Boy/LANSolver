plugins {
    `java-library`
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
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    constraints {
        // Та же версия аннотаций, что уже зафиксирована и закэширована сервером.
        testImplementation("org.jspecify:jspecify:1.0.1")
    }
}

dependencyLocking {
    lockAllConfigurations()
}

tasks.withType<Test> {
    useJUnitPlatform()
}

tasks.jar {
    archiveFileName.set("lansolver-numerical-core.jar")
}

tasks.register<JavaExec>("calibrate") {
    group = "verification"
    description = "Short local single-thread calibration; does not use a worker or network"
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("ru.lansolver.numerics.CoreCalibration")
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
}
