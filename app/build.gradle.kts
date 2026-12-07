import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Подпись:
// 1) Если передан приватный keystore и пароль, используем их.
// 2) Иначе используем ci-fallback.jks, как это было в SWDS-Pocket 1.12.46.
// Запасной ключ позволяет собирать APK без GitHub Secrets, но подходит для обновления
// только тех установок, которые ранее были подписаны этим же ci-fallback.jks.
val releaseJks = file(System.getenv("SWDS_KEYSTORE_PATH") ?: "release.jks")
val signPassword: String = System.getenv("SIGNING_PASSWORD") ?: ""
val signingKeyPassword: String = System.getenv("SWDS_KEY_PASSWORD") ?: signPassword
val signingKeyAlias: String = System.getenv("SWDS_KEY_ALIAS") ?: "swds"
val useRelease = releaseJks.exists() && signPassword.isNotEmpty()
val fallbackJks = file("ci-fallback.jks")

if (!useRelease && !fallbackJks.exists()) {
    throw GradleException(
        "Не найден ключ подписи: ни приватный release keystore, ни app/ci-fallback.jks. " +
        "Восстановите ci-fallback.jks из исходного репозитория."
    )
}
if (!useRelease) {
    println("WARNING: SIGNING_KEYSTORE_B64/SIGNING_PASSWORD не заданы. APK будет подписан публичным ci-fallback.jks.")
}

val ver = Properties().apply {
    file("../version.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
val buildNumber = (
    System.getenv("SWDS_VERSION_CODE")
        ?: System.getenv("GITHUB_RUN_NUMBER")
        ?: "47"
    ).toInt()

android {
    namespace = "ru.skywige.swds"
    compileSdk = 35

    defaultConfig {
        applicationId = "ru.skywige.swdspocket"
        minSdk = 26
        targetSdk = 34
        versionCode = buildNumber
        versionName = (ver.getProperty("version") ?: "1.0") + "." + buildNumber
    }

    signingConfigs {
        create("swds") {
            if (useRelease) {
                storeFile = releaseJks
                storePassword = signPassword
                keyAlias = signingKeyAlias
                keyPassword = signingKeyPassword
            } else {
                storeFile = fallbackJks
                storePassword = "swds-fallback"
                keyAlias = "swds"
                keyPassword = "swds-fallback"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("swds")
        }
        debug {
            signingConfig = signingConfigs.getByName("swds")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { buildConfig = true }
    lint { abortOnError = false; checkReleaseBuilds = false }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    // Health Connect: шаги, пульс, сон, тренировки и т. д. от Mi Fitness / Zepp / Google Fit
    implementation("androidx.health.connect:connect-client:1.1.0-alpha11")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    // режим камеры: старый телефон → камера для модуля «Камеры»
    val cameraX = "1.3.4"
    implementation("androidx.camera:camera-core:$cameraX")
    implementation("androidx.camera:camera-camera2:$cameraX")
    implementation("androidx.camera:camera-lifecycle:$cameraX")
    implementation("androidx.camera:camera-view:$cameraX")
    implementation("com.google.guava:guava:33.3.1-android")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")    // камера в фоне — служба с жизненным циклом
}
