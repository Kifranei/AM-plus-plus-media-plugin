import java.util.jar.JarFile

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "dev.kifranei.ampp.media"
    compileSdk = 37
    compileSdkMinor = 2
    defaultConfig { minSdk = 28 }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { compilerOptions {
    jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    freeCompilerArgs.add("-Xlambdas=class")
} }

// plugin.json is the single source of truth for the version; CI and the ZIP name derive from it.
val pluginManifest = groovy.json.JsonSlurper().parse(file("plugin.json")) as Map<*, *>
val pluginVersion = pluginManifest["versionName"] as String
val hostSdk = files(
    rootProject.file("lib/ampp-plugin-api-v1.jar"),
    rootProject.file("lib/ampp-backdrop-host.jar"),
    rootProject.file("lib/ampp-liquid-controls-host.jar"),
)
val hostRendering = listOf(
    "org.jetbrains.compose.foundation:foundation:1.12.0",
    "org.jetbrains.compose.ui:ui:1.12.0",
    "org.jetbrains.compose.ui:ui-graphics:1.12.0",
    "io.github.kyant0:shapes:1.2.1",
    "androidx.lifecycle:lifecycle-runtime:2.9.4",
    "androidx.savedstate:savedstate:1.3.3",
    "org.jetbrains:annotations:26.1.0",
)

val composeRuntimeGroups = listOf(
    "androidx.compose.animation", "androidx.compose.foundation", "androidx.compose.material3",
    "androidx.compose.runtime", "androidx.compose.ui",
    "org.jetbrains.compose.animation", "org.jetbrains.compose.foundation", "org.jetbrains.compose.material3",
    "org.jetbrains.compose.runtime", "org.jetbrains.compose.ui",
)

dependencies {
    // These SDK and rendering classes are supplied by AM++; never bundle them in code.jar.
    compileOnly(hostSdk)
    hostRendering.forEach { compileOnly(it); testImplementation(it) }
    implementation("org.jetbrains.kotlin:kotlin-stdlib:2.4.10")
    implementation("io.github.proify.lyricon:provider:0.1.70")
    // 系统歌词客户端 SDK：宿主与 AM 进程均不提供，必须打包进 code.jar。
    // SuperLyricApi 5.0 尚未在 JitPack 发布 tag，暂用 API 相同的 4.0，上游发布后只改版本号。
    implementation("com.github.HChenX:SuperLyricApi:4.0")
    implementation("com.github.xiaowine:Lyric-Getter-Api:6.0.0") {
        // 旧版 kotlin-stdlib-jdk8 由上方 kotlin-stdlib 统一提供。
        exclude(group = "org.jetbrains.kotlin")
    }
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    // DexKit Java API is dex'd into code.jar. Native libdexkit.so is NOT packaged in the
    // plugin ZIP (SDK allows only plugin.json/code.jar/assets/); runtime loads it from AM++.
    implementation("org.luckypray:dexkit:2.2.0")
    // Miuix settings UI. Compose runtime/foundation are supplied by AM++ (hostRendering),
    // so exclude all Compose/Kotlin transitives and only bundle Miuix itself.
    implementation("top.yukonga.miuix.kmp:miuix-ui:0.9.5-rc05") {
        exclude(group = "org.jetbrains.compose")
        exclude(group = "org.jetbrains.kotlin")
        composeRuntimeGroups.forEach { exclude(group = it) }
        exclude(group = "androidx.navigationevent")
    }
    implementation("top.yukonga.miuix.kmp:miuix-glass:0.9.5-rc05") {
        exclude(group = "org.jetbrains.compose")
        exclude(group = "org.jetbrains.kotlin")
        composeRuntimeGroups.forEach { exclude(group = it) }
    }
    implementation("top.yukonga.miuix.kmp:miuix-preference:0.9.5-rc05") {
        exclude(group = "org.jetbrains.compose")
        exclude(group = "org.jetbrains.kotlin")
        composeRuntimeGroups.forEach { exclude(group = it) }
        exclude(group = "androidx.navigationevent")
    }
    // Miuix references these; host does not provide them.
    implementation("androidx.navigationevent:navigationevent-compose:1.2.0") {
        exclude(group = "org.jetbrains.compose")
        exclude(group = "org.jetbrains.kotlin")
        composeRuntimeGroups.forEach { exclude(group = it) }
    }
    implementation("androidx.navigationevent:navigationevent:1.2.0") {
        exclude(group = "org.jetbrains.compose")
        exclude(group = "org.jetbrains.kotlin")
        composeRuntimeGroups.forEach { exclude(group = it) }
    }
    implementation("org.jetbrains.compose.material3:material3-window-size-class:1.12.0-alpha03") {
        exclude(group = "org.jetbrains.compose")
        exclude(group = "org.jetbrains.kotlin")
        composeRuntimeGroups.forEach { exclude(group = it) }
    }
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation(hostSdk)
}

val dexDirectory = layout.buildDirectory.dir("plugin/dex")
val dex = tasks.register<JavaExec>("pluginDex") {
    dependsOn("bundleReleaseAar")
    mainClass = "com.android.tools.r8.D8"
    doFirst {
        val sdk = androidComponents.sdkComponents.sdkDirectory.get().asFile
        val androidJar = listOf("android-37", "android-37.0").map { sdk.resolve("platforms/$it/android.jar") }
            .first { it.isFile }
        classpath = files(sdk.resolve("build-tools/37.0.0/lib/d8.jar"))
        val destination = dexDirectory.get().asFile
        destination.mkdirs()
        // Avoid retaining old secondary DEX files between incremental packages.
        destination.listFiles()?.filter { it.name.matches(Regex("classes[0-9]*\\.dex")) }?.forEach { it.delete() }
        val inputs = mutableListOf<File>()
        fun classes(file: File): File {
            if (file.extension != "aar") return file
            val output = layout.buildDirectory.file("plugin/jars/${file.nameWithoutExtension}.jar").get().asFile
            output.parentFile.mkdirs()
            JarFile(file).use { jar -> jar.getInputStream(jar.getJarEntry("classes.jar")).use { input ->
                output.outputStream().use(input::copyTo)
            } }
            return output
        }
        inputs += classes(layout.buildDirectory.file("outputs/aar/media-plugin-release.aar").get().asFile)
        fun jars(configuration: String) = configurations.getByName(configuration).incoming.artifactView {
            attributes.attribute(org.gradle.api.artifacts.type.ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "android-classes-jar")
        }.files.files
        inputs += jars("releaseRuntimeClasspath")
        val references = jars("releaseCompileClasspath")
        setArgs(listOf("--release", "--min-api", "28", "--lib", androidJar.path,
            "--output", destination.path) + references.flatMap { listOf("--classpath", it.path) } + inputs.map { it.path })
    }
}
val codeJar = tasks.register<Zip>("pluginCodeJar") {
    dependsOn(dex)
    from(dexDirectory) { include("classes*.dex") }
    archiveFileName = "code.jar"
    destinationDirectory = layout.buildDirectory.dir("plugin/code")
}
tasks.register<Zip>("pluginZip") {
    dependsOn(codeJar)
    from(codeJar.flatMap { it.archiveFile })
    from("plugin.json")
    from("src/main/assets") { into("assets") }
    from(rootProject.file("LICENSE")) { into("assets/licenses"); rename { "AMpp-GPL-3.0.txt" } }
    archiveFileName = "ampp-media-integrations-${pluginVersion}.zip"
    destinationDirectory = layout.buildDirectory.dir("dist")
}
tasks.register("printPluginVersion") {
    val version = pluginVersion
    doLast { println(version) }
}
