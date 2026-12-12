plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.screenshot_capture.screenshot_photo"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.screenshot_capture.screenshot_photo"
        minSdk = 21
        targetSdk = 36
        versionCode = 28
        versionName = "1.23"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )

            // Real AdMob unit ID — only ever used in release builds.
            resValue("string", "banner", "ca-app-pub-5592679724436623/1827513175")
        }
        debug {
            // Google's official test unit ID — required during development so the
            // real account never records invalid traffic.
            resValue("string", "banner", "ca-app-pub-3940256099942544/6300978111")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    buildFeatures {
        viewBinding = true
        resValues = true
    }
}

dependencies {

    implementation(libs.appcompat)
    implementation(libs.material)
    implementation(libs.activity)
    implementation(libs.constraintlayout)
    implementation(libs.viewpager2)
    implementation("com.google.android.gms:play-services-ads:23.6.0")
    implementation("com.github.bumptech.glide:glide:5.0.5")
    testImplementation(libs.junit)
    androidTestImplementation(libs.ext.junit)
    androidTestImplementation(libs.espresso.core)
}