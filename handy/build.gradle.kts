plugins {
    id("com.android.application")
}

android {
    namespace = "app.neokit.handy"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.neokit.handy"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        abortOnError = false
        error += listOf("NewApi", "InlinedApi")
    }
}

dependencies {
    implementation(project(":protocol"))   // shared bridge protocol, no copy
}
