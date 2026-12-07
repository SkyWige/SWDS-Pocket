import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Для обновления установленной версии требуется исходный приватный keystore. Тестовый ключ включается только явно.
val releaseJks = file(System.getenv("SWDS_KEYSTORE_PATH") ?: "release.jks")
val signPassword: String = System.getenv("SIGNING_PASSWORD") ?: ""
val signingKeyPassword: String = System.getenv("SWDS_KEY_PASSWORD") ?: signPassword
val signingKeyAlias: String = System.getenv("SWDS_KEY_ALIAS") ?: "swds"
val useRelease = releaseJks.exists() && signPassword.isNotEmpty()
val allowTestKey = System.getenv("SWDS_ALLOW_TEST_KEY") == "true"
if (!useRelease && !allowTestKey) {
    throw GradleException(
        "Для безопасного обновления нужен исходный приватный keystore приложения. " +
        "Положите его в app/release.jks и задайте SIGNING_PASSWORD. " +
        "Тестовый ключ разрешается только явно через SWDS_ALLOW_TEST_KEY=true."
    )
}
val ver = Properties().apply { file("../version.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }
val buildNumber = (System.getenv("SWDS_VERSION_CODE") ?: "47").toInt()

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
                storeFile = file("ci-fallback.jks")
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
