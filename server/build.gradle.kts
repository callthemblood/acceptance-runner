import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

dependencies {
    implementation(libs.ktor.server.cio)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.ktor.serialization.json)
    implementation(libs.serialization.json)
    implementation(libs.coroutines.core)
    implementation(libs.kaml)
    implementation(libs.sqlite)
    implementation(libs.slf4j.simple)

    testImplementation(kotlin("test"))
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.coroutines.test)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}
kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_21
        freeCompilerArgs.add("-Xjdk-release=21")
        allWarningsAsErrors = true
    }
}

application {
    mainClass = "dev.runner.MainKt"
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

tasks.test {
    useJUnitPlatform()
    testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}

// The interface is built with npm and served by the server from its resources.
val web = rootProject.layout.projectDirectory.dir("web")
val npmInstall by tasks.registering(Exec::class) {
    workingDir(web)
    commandLine("npm", "ci", "--no-audit", "--no-fund")
    inputs.files(web.file("package.json"), web.file("package-lock.json"))
    outputs.file(web.file("node_modules/.package-lock.json"))
}
val npmBuild by tasks.registering(Exec::class) {
    dependsOn(npmInstall)
    workingDir(web)
    commandLine("npm", "run", "build")
    inputs.dir(web.dir("src"))
    inputs.dir(web.dir("public"))
    inputs.files(web.file("index.html"), web.file("package-lock.json"), web.file("vite.config.ts"), web.file("tsconfig.json"))
    outputs.dir(web.dir("dist"))
}
val npmTest by tasks.registering(Exec::class) {
    dependsOn(npmInstall)
    workingDir(web)
    commandLine("npm", "test")
    inputs.dir(web.dir("src"))
    inputs.files(web.file("package-lock.json"), web.file("vite.config.ts"))
    outputs.upToDateWhen { true }
}
tasks.processResources { from(npmBuild) { into("web") } }
tasks.check { dependsOn(npmTest) }
