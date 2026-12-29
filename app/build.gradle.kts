import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

val sourceCommit = providers.environmentVariable("GITHUB_SHA").orElse(
    providers.exec {
        workingDir(rootProject.projectDir)
        commandLine("git", "rev-parse", "HEAD")
    }.standardOutput.asText.map(String::trim),
)
val appSourceDirty = providers.exec {
    workingDir(rootProject.projectDir)
    commandLine("git", "status", "--porcelain", "--", "app")
}.standardOutput.asText.map { it.isNotBlank() }

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val enableDebugTailnet = providers.gradleProperty("enableDebugTailnet")
    .map(String::toBoolean).getOrElse(false)
val diagnosticInstall = providers.gradleProperty("diagnosticInstall")
    .map(String::toBoolean).getOrElse(false)
val startupDiagnosticInstall = providers.gradleProperty("startupDiagnosticInstall")
    .map(String::toBoolean).getOrElse(false)
val lifecycleDiagnosticInstall = providers.gradleProperty("lifecycleDiagnosticInstall")
    .map(String::toBoolean).getOrElse(false)
require(!startupDiagnosticInstall || diagnosticInstall) {
    "The startup diagnostic requires the diagnostic install option"
}
require(!lifecycleDiagnosticInstall || diagnosticInstall) {
    "The lifecycle diagnostic requires the diagnostic install option"
}
require(!(startupDiagnosticInstall && lifecycleDiagnosticInstall)) {
    "Choose only one diagnostic install variant"
}
val debugSigningValues = listOf(
    "BIGIRL_DEBUG_KEYSTORE_PATH",
    "BIGIRL_DEBUG_STORE_PASSWORD",
    "BIGIRL_DEBUG_KEY_ALIAS",
    "BIGIRL_DEBUG_KEY_PASSWORD",
).associateWith { providers.environmentVariable(it).orNull }
require(debugSigningValues.values.all { it.isNullOrEmpty() } ||
    debugSigningValues.values.all { !it.isNullOrEmpty() }) {
    "All BIG IRL debug signing settings must be provided together"
}
val debugTsnetAar = layout.buildDirectory.file("debug-dependencies/tsnet-android-0.3.0.aar")
val verifyDebugTsnet by tasks.registering {
    outputs.file(debugTsnetAar)
    outputs.upToDateWhen { false }
    doLast {
        val output = debugTsnetAar.get().asFile
        val expected = "35cf82309c50cdf44157d481900492aa50755f111ab9c4ea3380aa176cbb7cae"
        fun digest(file: File): String {
            val hash = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(65_536)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    hash.update(buffer, 0, count)
                }
            }
            return hash.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }
        if (!output.isFile || digest(output) != expected) {
            output.parentFile.mkdirs()
            val temporary = File(output.parentFile, output.name + ".download")
            try {
                val url = URI(
                    "https://github.com/jacobtabak/tsnet-android/releases/download/v0.3.0/tsnet-android-0.3.0.aar",
                ).toURL()
                val connection = url.openConnection().apply {
                    connectTimeout = 30_000
                    readTimeout = 120_000
                }
                connection.getInputStream().use { input ->
                    temporary.outputStream().use { input.copyTo(it) }
                }
                check(digest(temporary) == expected) { "Debug tsnet AAR checksum mismatch" }
                Files.move(
                    temporary.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING,
                )
            } finally {
                temporary.delete()
            }
        }
        check(digest(output) == expected) { "Debug tsnet AAR checksum mismatch" }
    }
}

android {
    namespace = "uk.co.bigirl.sender"
    compileSdk = if (enableDebugTailnet) 37 else 35
    ndkVersion = "27.2.12479018"

    if (!debugSigningValues["BIGIRL_DEBUG_KEYSTORE_PATH"].isNullOrEmpty()) {
        signingConfigs.getByName("debug") {
            storeFile = file(checkNotNull(debugSigningValues["BIGIRL_DEBUG_KEYSTORE_PATH"]))
            storePassword = debugSigningValues["BIGIRL_DEBUG_STORE_PASSWORD"]
            keyAlias = debugSigningValues["BIGIRL_DEBUG_KEY_ALIAS"]
            keyPassword = debugSigningValues["BIGIRL_DEBUG_KEY_PASSWORD"]
        }
    }

    defaultConfig {
        applicationId = "uk.co.bigirl.sender"
        manifestPlaceholders["appLabel"] = "BIG IRL APP V2"
        minSdk = if (enableDebugTailnet) 29 else 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0-alpha01"
        buildConfigField("String", "SOURCE_COMMIT", "\"${sourceCommit.get()}\"")
        buildConfigField("boolean", "APP_SOURCE_DIRTY", appSourceDirty.get().toString())
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    buildTypes.getByName("debug") {
        if (diagnosticInstall) {
            applicationIdSuffix = when {
                startupDiagnosticInstall -> ".diagnostic.startup"
                lifecycleDiagnosticInstall -> ".diagnostic.lifecycle"
                else -> ".diagnostic"
            }
            manifestPlaceholders["appLabel"] =
                when {
                    startupDiagnosticInstall -> "BIG IRL Startup Test"
                    lifecycleDiagnosticInstall -> "BIG IRL Lifecycle Test"
                    else -> "BIG IRL Diagnostics"
                }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets.getByName("main") {
        jniLibs.srcDir(layout.buildDirectory.dir("generated/jniLibs"))
    }
    sourceSets.getByName("debug") {
        java.srcDir(if (enableDebugTailnet) "src/tailnet/java" else "src/noTailnet/java")
    }
    if (enableDebugTailnet) {
        sourceSets.getByName("testDebug").java.srcDir("src/testTailnet/java")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.03.00"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.core:core-ktx:1.15.0")

    // RootEncoder's documented all-protocol library includes RTMP, RTSP, SRT and UDP.
    implementation("com.github.pedroSG94.RootEncoder:library:2.8.2")

    debugImplementation("androidx.compose.ui:ui-tooling")
    if (enableDebugTailnet) {
        debugImplementation(files(verifyDebugTsnet))
    }
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

val buildNativeTransportsForAndroid by tasks.registering(Exec::class) {
    val nativeSource = layout.projectDirectory.dir("src/main/cpp")
    val nativeBuild = layout.buildDirectory.dir("native-transports-android")
    val nativeOutput = layout.buildDirectory.dir("generated/jniLibs")
    val ndkHome = providers.environmentVariable("ANDROID_NDK_HOME")

    inputs.files(
        nativeSource.file("meson.build"),
        nativeSource.file("native_rist_sender.c"),
        nativeSource.file("native_srt_bonded_sender.c"),
        nativeSource.file("native_srtla_bridge.c"),
        nativeSource.file("srt-android/CMakeLists.txt"),
        layout.projectDirectory.dir("src/main/rust/srtla-android"),
        layout.projectDirectory.file("scripts/build-native-android.py"),
        layout.projectDirectory.file("scripts/patch-srt-android.py"),
    )
    outputs.dir(nativeOutput)
    doFirst {
        val ndk = ndkHome.orNull
            ?: error("ANDROID_NDK_HOME must point to Android NDK 27.2.12479018")
        commandLine(
            "python3",
            layout.projectDirectory.file("scripts/build-native-android.py").asFile.absolutePath,
            "--ndk",
            ndk,
            "--source",
            nativeSource.asFile.absolutePath,
            "--build",
            nativeBuild.get().asFile.absolutePath,
            "--output",
            nativeOutput.get().asFile.absolutePath,
        )
    }
}

tasks.named("preBuild").configure {
    dependsOn(buildNativeTransportsForAndroid)
}
