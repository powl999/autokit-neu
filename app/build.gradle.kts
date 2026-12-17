import java.util.Properties

plugins {
    id("com.android.application")
}

android {
    namespace = "app.neokit"
    compileSdk = 37
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = "app.neokit"
        minSdk = 26
        targetSdk = 35
        versionCode = 17
        versionName = "0.10.1"
        ndk {
            // radios often run 32-bit userland even on 64-bit SoCs
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_static")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("../native/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // Own key (.signing/, git-ignored): debug and release share it so in-app updates keep working.
    val signingProps = rootProject.file(".signing/signing.properties")
    if (signingProps.exists()) {
        val p = Properties().apply { signingProps.inputStream().use { load(it) } }
        signingConfigs.create("neokit") {
            storeFile = rootProject.file(".signing/neokit.keystore")
            storePassword = p.getProperty("storePassword")
            keyAlias = p.getProperty("keyAlias")
            keyPassword = p.getProperty("storePassword")
        }
        buildTypes.getByName("debug").signingConfig = signingConfigs.getByName("neokit")
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("neokit")
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        // minSdk 26: lint must flag every API above 26 that is used without a version check
        checkReleaseBuilds = true
        abortOnError = false
        warningsAsErrors = false
        error += listOf("NewApi", "InlinedApi")
        htmlReport = true
    }
}

dependencies {
    implementation(project(":protocol"))
    // Geräte-Test für die Kopplungs-Automatik (echtes Bluetooth gegen den
    // Emulator aus tools/): läuft in-process mit App-Berechtigung, ohne UI.
    androidTestImplementation("androidx.test:runner:1.5.2")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
}
