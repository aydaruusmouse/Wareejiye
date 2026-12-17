import java.util.Properties
import java.io.FileInputStream

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.devtools.ksp")
}

// Release signing is read from android/keystore.properties (gitignored).
// If the file is absent, the release build stays unsigned so the repo still builds.
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) load(FileInputStream(keystorePropsFile))
}

android {
    namespace = "com.wareejiye.system"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.wareejiye.system"
        minSdk = 26
        // Hage cloud address used by sign-in / sign-up / sync. Change to the online (https) server before release.
        buildConfigField("String", "DEFAULT_SERVER", "\"https://nasiye.net/wareejiye\"")
        targetSdk = 34
        versionCode = 4
        versionName = "1.0.0"
    }

    signingConfigs {
        create("release") {
            if (keystorePropsFile.exists()) {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        // Debug: test server on the PC, reached over USB with `adb reverse tcp:8095 tcp:8095`.
        debug {
            buildConfigField("String", "DEFAULT_SERVER", "\"https://nasiye.net/wareejiye\"")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (keystorePropsFile.exists()) signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
        // Offline builds: skip the release lint gate (lint-gradle artifact not cached).
        checkReleaseBuilds = false
        abortOnError = false
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.0")
    implementation("androidx.fragment:fragment-ktx:1.8.2")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.viewpager2:viewpager2:1.1.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")
    implementation("com.google.code.gson:gson:2.11.0")
}

// Each build also gives a named copy: app/build/outputs/Wareejiye/Wareejiye-<versionName>.apk (1.0, 1.1, 1.2 …).
val namedApk = tasks.register<Copy>("namedApk") {
    val v = android.defaultConfig.versionName
    from(layout.buildDirectory.file("outputs/apk/debug/app-debug.apk"))
    into(layout.buildDirectory.dir("outputs/Wareejiye"))
    rename { "Wareejiye-$v.apk" }
}
afterEvaluate { tasks.named("assembleDebug") { finalizedBy(namedApk) } }

val namedReleaseApk = tasks.register<Copy>("namedReleaseApk") {
    val v = android.defaultConfig.versionName
    from(layout.buildDirectory.file("outputs/apk/release/app-release.apk"))
    into(layout.buildDirectory.dir("outputs/Wareejiye"))
    rename { "Wareejiye-$v-release.apk" }
}
afterEvaluate { tasks.named("assembleRelease") { finalizedBy(namedReleaseApk) } }
