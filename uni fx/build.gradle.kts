plugins {
    java
    application
}

group = "com.example"
version = "1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
}

val javafxVersion = "21"
val javafxModules = listOf("controls", "fxml", "base", "graphics")

dependencies {
    for (module in javafxModules) {
        implementation("org.openjfx:javafx-$module:$javafxVersion:win")
    }
    testImplementation("org.junit.jupiter:junit-jupiter-api:5.12.1")
    testRuntimeOnly("org.junit.jupiter:junit-jupiter-engine:5.12.1")
}

application {
    mainClass.set("com.example.uni_fx.MainApp")
}

tasks.withType<JavaExec>().configureEach {
    doFirst {
        jvmArgs = listOf(
            "--module-path", classpath.asPath,
            "--add-modules", "javafx.controls,javafx.fxml"
        )
    }
}

tasks.withType<Test> {
    useJUnitPlatform()
}