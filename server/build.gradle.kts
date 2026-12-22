plugins {
    java
    id("org.springframework.boot") version "4.2.0"
}

group = "ru.lanmeter"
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
    implementation(platform("org.springframework.boot:spring-boot-dependencies:4.2.0"))
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    runtimeOnly("com.h2database:h2")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

dependencyLocking {
    lockAllConfigurations()
}

tasks.withType<Test> {
    useJUnitPlatform()
}

val includeWeb = providers.gradleProperty("includeWeb").map(String::toBoolean).getOrElse(false)
tasks.processResources {
    inputs.property("includeWeb", includeWeb)
    // Удаляем прежние web-ресурсы при переключении режима сборки.
    doFirst {
        delete(destinationDir)
    }
}
if (includeWeb) {
    tasks.processResources {
        val webDist = layout.projectDirectory.dir("../web/dist")
        inputs.dir(webDist)
        doFirst {
            check(webDist.file("index.html").asFile.isFile) {
                "Build web/ with yarn build before using -PincludeWeb=true"
            }
        }
        from(webDist) {
            into("static")
        }
    }
}

tasks.bootJar {
    archiveFileName.set("lansolver-server.jar")
}
