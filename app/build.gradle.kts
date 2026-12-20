plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.gms.google-services")
}

import java.util.Properties

val runNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

// 簽章設定：先讀 keystore/signing.properties，沒有就讀環境變數（CI secrets），都沒有就用 debug 簽章。
// signing.properties 與 .jks 不可放進公開 repo。
val signingProps = Properties().apply {
    val f = rootProject.file("keystore/signing.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun signingValue(key: String, env: String): String? =
    signingProps.getProperty(key)?.takeIf { it.isNotBlank() } ?: System.getenv(env)?.takeIf { it.isNotBlank() }
val ksFile = signingValue("storeFile", "KEYSTORE_FILE")?.let { rootProject.file("keystore").resolve(it) }
val hasSigning = ksFile != null && ksFile.exists() && signingValue("storePassword", "KEYSTORE_PASSWORD") != null
// 正式發版的 workflow 會設 REQUIRE_SIGNING=true：找不到固定簽章就直接失敗，避免發出無法覆蓋安裝的 APK
if (System.getenv("REQUIRE_SIGNING") == "true" && !hasSigning) {
    throw GradleException("找不到簽章設定（keystore/signing.properties 或 KEYSTORE_* 環境變數）")
}

// App 內更新的來源 repo（owner/name）：CI 會自動帶 GITHUB_REPOSITORY，本機編譯可用 -PupdateRepo=owner/name
val updateRepo = (project.findProperty("updateRepo") as String?) ?: System.getenv("GITHUB_REPOSITORY") ?: ""

// 內部測試版：DEV_BUILD=true 時套件名加 .dev（可以和正式版裝在同一台手機）、App 內更新只看 karaoke-dev- 的版本
val devBuild = System.getenv("DEV_BUILD") == "true"

android {
    namespace = "com.tim.karaoke"
    compileSdk = 35

    defaultConfig {
        applicationId = if (devBuild) "com.tim.karaoke.dev" else "com.tim.karaoke"
        minSdk = 29
        targetSdk = 35
        versionCode = 100 + runNumber
        versionName = "0.1.$runNumber" + if (devBuild) "-dev" else ""
        buildConfigField("String", "UPDATE_REPO", "\"$updateRepo\"")
        buildConfigField("boolean", "DEV", devBuild.toString())
        buildConfigField("String", "UPDATE_TAG_PREFIX", if (devBuild) "\"karaoke-dev-\"" else "\"karaoke-build-\"")
        resValue("string", "app_label", if (devBuild) "練歌 測試版" else "動態歌詞＋練歌")
    }

    buildFeatures { buildConfig = true }

    signingConfigs {
        if (hasSigning) create("fixed") {
            storeFile = ksFile
            storePassword = signingValue("storePassword", "KEYSTORE_PASSWORD")
            keyAlias = signingValue("keyAlias", "KEY_ALIAS")
            keyPassword = signingValue("keyPassword", "KEY_PASSWORD")
        }
    }

    buildTypes {
        val sc = if (hasSigning) signingConfigs.getByName("fixed") else signingConfigs.getByName("debug")
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = sc
        }
        getByName("debug") {
            signingConfig = sc
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    // 共享歌庫：Firebase（Google 登入＋Firestore）
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-firestore")
    // Google 登入（Credential Manager）
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")   // 單元測試用真的 org.json（Android 版在 JVM 測試只是空殼）
}
