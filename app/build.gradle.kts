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
        versionCode = 31
        versionName = "1.26"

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
            // Real AdMob unit IDs — only ever used in release builds. Remplace les
            resValue("string", "banner",         "ca-app-pub-5592679724436623/1827513175")
            resValue("string", "interstitialAd", "ca-app-pub-5592679724436623/6873396658")
            resValue("string", "appOpenAd",      "ca-app-pub-5592679724436623/3216927529")
        }
        debug {
            // Google's official test unit IDs — required during development so the
            // real account never records invalid traffic.
            resValue("string", "banner",         "ca-app-pub-3940256099942544/6300978111")
            resValue("string", "interstitialAd", "ca-app-pub-3940256099942544/1033173712")
            resValue("string", "appOpenAd",      "ca-app-pub-3940256099942544/9257395921")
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
    implementation(libs.lifecycle.process)
    implementation("com.google.android.gms:play-services-ads:23.6.0")
    implementation("com.github.bumptech.glide:glide:5.0.5")
    testImplementation(libs.junit)
    androidTestImplementation(libs.ext.junit)
    androidTestImplementation(libs.espresso.core)
}