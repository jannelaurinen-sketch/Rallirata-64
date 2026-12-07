plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "fi.rallirata"
    compileSdk = 34

    defaultConfig {
        applicationId = "fi.rallirata"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    // Sama avain joka käännöksessä -> uuden version voi asentaa vanhan päälle
    signingConfigs {
        create("shared") {
            storeFile = file("rallirata.keystore")
            storePassword = "rallirata"
            keyAlias = "rallirata"
            keyPassword = "rallirata"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("shared")
        }
        debug {
            signingConfig = signingConfigs.getByName("shared")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}
