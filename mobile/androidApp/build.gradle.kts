import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.File
import java.net.URI

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.kotlinAndroid)
    alias(libs.plugins.kotlinCompose)
}

fun resolveConfigValue(
    key: String,
    defaultValue: String = "",
): String {
    val fromProp = (project.findProperty(key) as? String)?.trim()
    if (!fromProp.isNullOrEmpty()) return fromProp
    val fromEnv = System.getenv(key)?.trim()
    if (!fromEnv.isNullOrEmpty()) return fromEnv
    return defaultValue
}

fun quoteForBuildConfig(value: String): String {
    val escaped = value.replace("\\", "\\\\").replace("\"", "\\\"")
    return "\"$escaped\""
}

val releaseKeystorePath = resolveConfigValue("WORDWAY_KEYSTORE_PATH")
val releaseKeystorePassword = resolveConfigValue("WORDWAY_KEYSTORE_PASSWORD")
val releaseKeyAlias = resolveConfigValue("WORDWAY_KEY_ALIAS")
val releaseKeyPassword = resolveConfigValue("WORDWAY_KEY_PASSWORD")
val releaseKeystoreFile = releaseKeystorePath.takeIf { it.isNotEmpty() }?.let { File(it) }
val hasReleaseSigning =
    releaseKeystoreFile != null &&
        releaseKeystoreFile.isFile &&
        releaseKeystorePassword.isNotEmpty() &&
        releaseKeyAlias.isNotEmpty() &&
        releaseKeyPassword.isNotEmpty()
val allowUnsignedRelease =
    resolveConfigValue("WORDWAY_ALLOW_UNSIGNED_RELEASE", "false").equals("true", ignoreCase = true)
val attestationSecretDev = resolveConfigValue("WORDWAY_ATTESTATION_SECRET_DEV")
val enableMomentsOverride = resolveConfigValue("WORDWAY_ENABLE_MOMENTS")
val debugEnableMoments = enableMomentsOverride.ifEmpty { "true" }.toBooleanStrictOrNull() ?: true
val configuredMomentsBaseUrl = resolveConfigValue("WORDWAY_MOMENTS_BASE_URL")
val configuredGoogleWebClientId = resolveConfigValue("WORDWAY_GOOGLE_WEB_CLIENT_ID")

fun isValidReleaseMomentsUrl(raw: String): Boolean {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return false
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
    if (!uri.scheme.equals("https", ignoreCase = true)) return false
    val host =
        uri.host
            ?.trim()
            ?.lowercase()
            .orEmpty()
    if (host.isEmpty()) return false
    return host != "localhost" &&
        host != "127.0.0.1" &&
        host != "10.0.2.2" &&
        host != "0.0.0.0" &&
        host != "::1" &&
        host != "[::1]" &&
        !host.endsWith(".local") &&
        !host.endsWith(".localhost")
}

fun isValidReleaseGoogleClientId(raw: String): Boolean {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return false
    val lower = trimmed.lowercase()
    if (lower.contains("replace-with-") ||
        lower.contains("dev-") ||
        lower.contains("placeholder") ||
        lower.contains("example")
    ) {
        return false
    }
    val suffix = ".apps.googleusercontent.com"
    return lower.endsWith(suffix) && trimmed.length > suffix.length
}

val releaseMomentsRequested = enableMomentsOverride.equals("true", ignoreCase = true)
val releaseMomentsConfigValid =
    isValidReleaseMomentsUrl(configuredMomentsBaseUrl) &&
        isValidReleaseGoogleClientId(configuredGoogleWebClientId)
val releaseEnableMoments = releaseMomentsRequested && releaseMomentsConfigValid

android {
    namespace = "com.wordway.android"
    compileSdk =
        libs.versions.android.compileSdk
            .get()
            .toInt()

    defaultConfig {
        applicationId = "com.wordway.android"
        minSdk =
            libs.versions.android.minSdk
                .get()
                .toInt()
        targetSdk =
            libs.versions.android.targetSdk
                .get()
                .toInt()
        versionCode = 1
        versionName = "1.0.0"

        val cloudBaseUrl = resolveConfigValue("WORDWAY_CLOUD_BASE_URL")
        val momentsBaseUrl = configuredMomentsBaseUrl
        val googleWebClientId = configuredGoogleWebClientId
        val modelPackBaseUrl = resolveConfigValue("WORDWAY_MODEL_PACK_BASE_URL")
        val playIntegrityCloudProjectNumber = resolveConfigValue("WORDWAY_PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER")
        val privacyPolicyUrl = resolveConfigValue("WORDWAY_PRIVACY_POLICY_URL", "https://wordway.app/privacy")
        val termsUrl = resolveConfigValue("WORDWAY_TERMS_URL", "https://wordway.app/terms")
        val appVersion = resolveConfigValue("WORDWAY_APP_VERSION", versionName ?: "1.0.0")

        buildConfigField("String", "WORDWAY_CLOUD_BASE_URL", quoteForBuildConfig(cloudBaseUrl))
        buildConfigField("String", "WORDWAY_MOMENTS_BASE_URL", quoteForBuildConfig(momentsBaseUrl))
        buildConfigField(
            "String",
            "WORDWAY_GOOGLE_WEB_CLIENT_ID",
            quoteForBuildConfig(googleWebClientId),
        )
        buildConfigField("String", "WORDWAY_MODEL_PACK_BASE_URL", quoteForBuildConfig(modelPackBaseUrl))
        buildConfigField(
            "String",
            "WORDWAY_PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER",
            quoteForBuildConfig(playIntegrityCloudProjectNumber),
        )
        buildConfigField("String", "WORDWAY_PRIVACY_POLICY_URL", quoteForBuildConfig(privacyPolicyUrl))
        buildConfigField("String", "WORDWAY_TERMS_URL", quoteForBuildConfig(termsUrl))
        buildConfigField("String", "WORDWAY_APP_VERSION", quoteForBuildConfig(appVersion))
    }

    signingConfigs {
        create("release") {
            if (hasReleaseSigning && releaseKeystoreFile != null) {
                storeFile = releaseKeystoreFile
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        getByName("debug") {
            buildConfigField("String", "WORDWAY_ATTESTATION_SECRET_DEV", quoteForBuildConfig(attestationSecretDev))
            buildConfigField("boolean", "WORDWAY_ENABLE_MOMENTS", debugEnableMoments.toString())
        }
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            // Strip dev attestation secrets unconditionally from release binaries (ADR-0003).
            buildConfigField("String", "WORDWAY_ATTESTATION_SECRET_DEV", "\"\"")
            // Default Moments off on release builds; opt in only with valid prod URL + Google Web Client ID (ADR-0009).
            buildConfigField("boolean", "WORDWAY_ENABLE_MOMENTS", releaseEnableMoments.toString())
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        noCompress += listOf("tflite", "task", "onnx")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        // litertlm-android 0.20.1 ships Kotlin 2.4.0 metadata while KMP/SKIE remains on Kotlin 2.2.21.
        freeCompilerArgs.add("-Xskip-metadata-version-check")
    }
}

composeCompiler {
    stabilityConfigurationFiles.add(
        project.layout.projectDirectory.file("compose_compiler_config.conf"),
    )
}

configurations.configureEach {
    resolutionStrategy.eachDependency {
        if (requested.group == "org.jetbrains.kotlin") {
            useVersion(libs.versions.kotlin.get())
        }
    }
}

dependencies {
    implementation(project(":shared"))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.mlkit.face.detection)
    implementation("com.google.android.gms:play-services-mlkit-subject-segmentation:16.0.0-beta1")
    implementation(libs.play.integrity)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.googleid)
    implementation(libs.litertlm.android)
    implementation(libs.mediapipe.tasks.vision)
    implementation(libs.onnxruntime.android)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(kotlin("test"))
    testImplementation(libs.sqldelight.sqlite.driver)
}

gradle.taskGraph.whenReady {
    val requestedReleasePackaging =
        allTasks.any { task ->
            task.project == project &&
                task.name in setOf("assembleRelease", "bundleRelease", "packageRelease", "packageReleaseBundle")
        }
    if (requestedReleasePackaging && releaseMomentsRequested && !releaseMomentsConfigValid) {
        throw GradleException(
            "WORDWAY_ENABLE_MOMENTS=true on release builds requires a valid non-local https:// " +
                "WORDWAY_MOMENTS_BASE_URL and a non-placeholder WORDWAY_GOOGLE_WEB_CLIENT_ID " +
                "(*.apps.googleusercontent.com).",
        )
    }
    if (requestedReleasePackaging && !hasReleaseSigning && !allowUnsignedRelease) {
        throw GradleException(
            "Release signing is not configured. Provide WORDWAY_KEYSTORE_PATH, " +
                "WORDWAY_KEYSTORE_PASSWORD, WORDWAY_KEY_ALIAS, and WORDWAY_KEY_PASSWORD " +
                "(or pass -PWORDWAY_ALLOW_UNSIGNED_RELEASE=true for unsigned local/CI verification).",
        )
    }
}
