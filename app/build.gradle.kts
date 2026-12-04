plugins { id("com.android.application") }

android {
    namespace = "io.github.znbaboy.recentsgrabber"
    compileSdk = 36
    defaultConfig {
        applicationId = "io.github.znbaboy.recentsgrabber"
        minSdk = 31
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { buildConfig = true }
    androidResources {
        localeFilters += listOf("en")
    }
}

dependencies {
    // Modern LSPosed API (libxposed); provided by the framework at runtime.
    compileOnly("io.github.libxposed:api:102.0.0")
    // Material 3 for the settings screen.
    implementation("com.google.android.material:material:1.14.0")
}
