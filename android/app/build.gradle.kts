plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.wareejiye.system"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.wareejiye.system"
        minSdk = 26
        // Hage cloud address used by sign-in / sign-up / sync. Change to the online (https) server before release.
        buildConfigField("String", "DEFAULT_SERVER", "\"\"") // TODO: Wareejiye server, e.g. https://api.wareejiye.com
        targetSdk = 34
        versionCode = 3
        versionName = "1.2"
    }

    buildTypes {
        // Debug: test server on the PC, reached over USB with `adb reverse tcp:8095 tcp:8095`.
        debug {
            buildConfigField("String", "DEFAULT_SERVER", "\"http://127.0.0.1:8095\"")
        }
        release {
            isMinifyEnabled = false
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
