plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "be.robpolus.rondescanner"
    compileSdk = 36

    defaultConfig {
        applicationId = "be.robpolus.rondescanner"
        minSdk = 26
        targetSdk = 36
        versionCode = 3
        versionName = "0.3-test"
    }

    // Vaste testsleutel, zodat een nieuwe versie over de oude geïnstalleerd kan worden. Niet voor de Play Store.
    signingConfigs {
        getByName("debug") {
            storeFile = file("test.keystore")
            storePassword = "android"
            keyAlias = "test"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    // De straatlijst is dezelfde als die van de webapp: één bron
    sourceSets["main"].assets.srcDir("../../data")

    androidResources.noCompress += "onnx"
    packaging.jniLibs.useLegacyPackaging = true // kleinere download

    testOptions.unitTests.isIncludeAndroidResources = true

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Echte telefoons zijn ARM; met -Pemu ook x86_64 voor de emulator
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            if (project.hasProperty("emu")) include("x86_64")
            isUniversalApk = false
        }
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    val camerax = "1.5.3"
    implementation("androidx.activity:activity-ktx:1.11.0")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    implementation("com.google.mlkit:text-recognition:16.0.1") // model zit in de app: werkt offline
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0") // voor handschrift
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.32.0") // zelfde code op de pc testen
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
}
