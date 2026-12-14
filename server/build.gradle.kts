plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core:core-inference"))
    implementation(project(":core:core-model"))
    implementation(project(":core:core-scheduler"))
    api(project(":core:core-network"))
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.cors)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.ktor.serialization.kotlinx.json)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.ktor.server.test.host)
}

// ── WebGUI: built by Vite and packaged as classpath resources under /webgui ──────────

val webguiDir = rootProject.layout.projectDirectory.dir("webgui")
val webguiOut = layout.buildDirectory.dir("generated/webgui")
val npm = if (System.getProperty("os.name").startsWith("Windows")) "npm.cmd" else "npm"

val npmInstall by tasks.registering(Exec::class) {
    workingDir = webguiDir.asFile
    commandLine(npm, "install", "--no-audit", "--no-fund")
    inputs.file(webguiDir.file("package.json"))
    outputs.dir(webguiDir.dir("node_modules"))
}

val buildWebgui by tasks.registering(Exec::class) {
    dependsOn(npmInstall)
    workingDir = webguiDir.asFile
    val outDir = webguiOut.get().dir("webgui").asFile.absolutePath
    commandLine(npm, "run", "build", "--", "--outDir", outDir, "--emptyOutDir")
    inputs.dir(webguiDir.dir("src"))
    inputs.dir(webguiDir.dir("public"))
    inputs.files(
        webguiDir.file("index.html"),
        webguiDir.file("package.json"),
        webguiDir.file("vite.config.ts"),
        webguiDir.file("tailwind.config.js"),
    )
    outputs.dir(webguiOut)
}

sourceSets.main {
    resources.srcDir(buildWebgui)
}

// ── Dev runner: Ktor + demo engine on the desktop JVM, no phone needed ───────────────

val dev by sourceSets.creating {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}
configurations["devImplementation"].extendsFrom(configurations.implementation.get())

dependencies {
    "devRuntimeOnly"(libs.slf4j.simple)
}

tasks.register<JavaExec>("runDev") {
    group = "application"
    description = "Runs the API server + WebGUI on http://localhost:8080 with a demo engine"
    classpath = dev.runtimeClasspath
    mainClass.set("io.github.davidsakbulut.lighthouse.server.dev.DevServerKt")
}
