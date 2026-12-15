plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

/** 版本号遵循语义化版本（SemVer）：MAJOR.MINOR.PATCH，versionCode 单调递增。 */
val appVersionName = "1.4.0"

android {
    namespace = "com.easydict"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.easydict"
        minSdk = 26
        targetSdk = 34
        versionCode = 28
        versionName = appVersionName
    }

    signingConfigs {
        create("release") {
            // 签名信息统一放在 gradle.properties，避免明文散落在构建脚本里
            storeFile = rootProject.file(providers.gradleProperty("RELEASE_STORE_FILE").get())
            storePassword = providers.gradleProperty("RELEASE_STORE_PASSWORD").get()
            keyAlias = providers.gradleProperty("RELEASE_KEY_ALIAS").get()
            keyPassword = providers.gradleProperty("RELEASE_KEY_PASSWORD").get()
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            it.testLogging {
                showStandardStreams = true
                events("passed", "failed", "skipped")
            }
        }
    }
}

// 产物命名遵循「应用名-版本号-构建类型」惯例，例如 EasyDict-1.2.0-release.apk
androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            (output as? com.android.build.api.variant.impl.VariantOutputImpl)
                ?.outputFileName
                ?.set("EasyDict-$appVersionName-${variant.buildType}.apk")
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    // 微软在线 TTS 走 WebSocket 流式合成
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // MDX 解析核心代码取自 mdict4j（GPL-3.0，https://codeberg.org/miurahr/mdict4j），
    // 已针对 Android 做了裁剪：去掉 Jackson/StAX、BouncyCastle、Caffeine 与 trie4j，
    // 词条索引改为有序 key 数组 + 二分查找。
    implementation("org.anarres.lzo:lzo-core:1.0.6")

    // 词条 HTML 的结构化抽取
    implementation("org.jsoup:jsoup:1.18.3")

    // 日语形态素分析引擎（Apache-2.0）；词典数据不随 APK 打包，由用户在日语设置页按需下载
    implementation("com.worksap.nlp:sudachi:0.8.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
