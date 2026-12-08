import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// sherpa-onnx (화자분리 + Zipformer 엔진). onnxruntime을 정적으로 묶은 AAR을 써서
// 앱이 따로 쓰는 onnxruntime-android(Cohere Nano용)와 libonnxruntime.so가 겹치지 않게 한다.
val sherpaVersion = "2.0.3"
val sherpaAar = file("libs/sherpa-onnx-static-link-onnxruntime-$sherpaVersion.aar")
if (!sherpaAar.exists()) {
    sherpaAar.parentFile.mkdirs()
    logger.lifecycle("sherpa-onnx AAR 받는 중: ${sherpaAar.name}")
    URI("https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaVersion/${sherpaAar.name}")
        .toURL().openStream().use { input -> sherpaAar.outputStream().use { input.copyTo(it) } }
}

android {
    namespace = "com.onqwer.meetingnotes"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.onqwer.meetingnotes.fold"
        minSdk = 29
        targetSdk = 35
        versionCode = 3
        versionName = "0.1.2"
        // 폴드(arm64)만: APK 크기 절약. 그램 에뮬레이터 시험용 빌드는 -Pemulator 로 x86_64도 넣는다
        ndk { abiFilters += if (project.hasProperty("emulator")) listOf("arm64-v8a", "x86_64") else listOf("arm64-v8a") }
    }

    signingConfigs {
        // 개인 설치용: 저장소 밖(사용자 폴더)의 디버그 키로 서명한다
        getByName("debug")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    packaging {
        jniLibs {
            useLegacyPackaging = false
            // 폴드(arm64)만 넣는다. sherpa AAR의 x86용 libonnxruntime.so가 onnxruntime-android 것과 겹치는 것도 피한다
            excludes += listOf("lib/x86/**", "lib/armeabi-v7a/**") + if (project.hasProperty("emulator")) emptyList() else listOf("lib/x86_64/**")
        }
    }
}

dependencies {
    implementation(project(":engine"))
    implementation(files(sherpaAar))
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
