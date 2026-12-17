import java.util.Base64
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// A chave de assinatura fica guardada em texto (jarvis.keystore.b64) e é montada aqui.
// Chave fixa = cada versão nova instala por cima da anterior, sem desinstalar (e sem perder os ajustes).
val keystoreFile = file("jarvis.keystore")
val keystoreText = file("jarvis.keystore.b64")
if (!keystoreFile.exists() && keystoreText.exists()) {
    keystoreFile.writeBytes(Base64.getMimeDecoder().decode(keystoreText.readText()))
}

// Número do build do GitHub Actions = número da versão (cada build novo é "mais novo" que o anterior).
val buildNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "br.com.tfeventos.jarvis"
    compileSdk = 36

    defaultConfig {
        applicationId = "br.com.tfeventos.jarvis"
        minSdk = 26
        targetSdk = 34
        versionCode = buildNumber
        versionName = "2.0.$buildNumber"
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    signingConfigs {
        create("jarvis") {
            storeFile = keystoreFile
            storePassword = "jarvis123"
            keyAlias = "jarvis"
            keyPassword = "jarvis123"
        }
    }

    buildTypes {
        release {
            // Versão "release" (mais rápida que a debug), assinada com a chave fixa acima.
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("jarvis")
        }
        debug {
            signingConfig = signingConfigs.getByName("jarvis")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        // Evita erro caso uma biblioteca tenha sido compilada com um Kotlin mais novo
        freeCompilerArgs.add("-Xskip-metadata-version-check")
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")

    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    // Conexão de voz em tempo real com o Gemini (WebSocket)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Detector offline de "Hey Jarvis" (modelos do openWakeWord)
    implementation("org.tensorflow:tensorflow-lite:2.16.1")
}
