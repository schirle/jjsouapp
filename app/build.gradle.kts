plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.jjsou.app"
    compileSdk = 34

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        applicationId = "com.jjsou.app"
        minSdk = 21
        targetSdk = 34
        // APP 版本号：统一从 gradle.properties 读取（appVersionName / appVersionCode）
        // appVersionName 必须和后台「APP 设置 → 最新版本号」保持一致，
        // 否则用户装上新包后仍会一直弹「发现新版本」
        // appVersionCode 必须严格递增，否则 Android 不允许覆盖安装
        val appVerName = (project.findProperty("appVersionName") as? String)?.trim().orEmpty()
            .ifEmpty { "1.2" }
        val appVerCode = (project.findProperty("appVersionCode") as? String)?.trim()?.toIntOrNull()
            ?.takeIf { it > 0 } ?: 3
        versionCode = appVerCode
        versionName = appVerName

        // Microsoft Clarity 项目 ID：优先取 gradle.properties 的 clarityProjectId，
        // 没配则用下面的默认值（Clarity 后台 → 设置页 → 项目 ID）
        val clarityId = (project.findProperty("clarityProjectId") as? String)?.trim().orEmpty()
            .ifEmpty { "zv32anvydxl" }
        buildConfigField("String", "CLARITY_PROJECT_ID", "\"$clarityId\"")

        // Clarity 日志级别：None(默认) / Verbose / Debug / Info / Warning / Error
        // 调试期把 gradle.properties 的 clarityLogLevel 改成 Verbose，出包后即可看 Logcat
        val clarityLog = (project.findProperty("clarityLogLevel") as? String)?.trim()
            ?.takeIf { it.isNotEmpty() }?.replaceFirstChar { it.uppercase() }
            ?.let { if (it in setOf("None", "Verbose", "Debug", "Info", "Warning", "Error")) it else null }
            ?: "None"
        buildConfigField("String", "CLARITY_LOG_LEVEL", "\"$clarityLog\"")
    }

    signingConfigs {
        create("release") {
            val ks = System.getenv("KEYSTORE_FILE")
            if (ks != null && file(ks).exists()) {
                storeFile = file(ks)
                storePassword = System.getenv("KEYSTORE_PASSWORD") ?: "jjsou2026"
                keyAlias = System.getenv("KEY_ALIAS") ?: "jjsou"
                keyPassword = System.getenv("KEY_PASSWORD") ?: "jjsou2026"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            // 本地开发仍用 debug 签名，不影响
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.11.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    // Microsoft Clarity：APP 端会话录制 / 热图 / 漏斗（官方要求 API 29+ 才上传数据，低版本自动跳过）
    implementation("com.microsoft.clarity:clarity:3.11.0")
}
