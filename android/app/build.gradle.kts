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
        versionCode = 47
        versionName = "3.22"
    }

    // One codebase, one branded APK per flavor. Each flavor gets its own applicationId (so both can be
    // installed on the same phone and distributed/updated independently) and its own name, colours and
    // launcher icon from src/<flavor>/res/ (which override src/main). Build a specific one with
    // assembleWareejiyeDebug / assembleBrandbDebug (and the ...Release variants).
    flavorDimensions += "brand"
    productFlavors {
        // Brand A — the original app. Keeps applicationId com.wareejiye.system, so existing installs
        // update in place; all name/colour/icon come from src/main (no override folder needed).
        create("wareejiye") {
            dimension = "brand"
        }
        // Brand B — "Habeeye", a second branded build for a different location. Its own package, name,
        // colours and launcher icon live in src/habeeye/ (which override src/main).
        create("habeeye") {
            dimension = "brand"
            applicationId = "com.habeeye.system"
        }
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
        // Only the Wareejiye debug build is pointed at the local PC server (see androidComponents
        // below); every other variant uses the live cloud from defaultConfig.
        debug {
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

// Server URL per variant. Only wareejiyeDebug talks to the local PC server over USB; Wareejiye
// release and every Habeeye build (debug included) use the live cloud declared in defaultConfig.
androidComponents {
    onVariants { variant ->
        if (variant.name == "wareejiyeDebug") {
            variant.buildConfigFields.put(
                "DEFAULT_SERVER",
                com.android.build.api.variant.BuildConfigField("String", "\"http://127.0.0.1:8080\"", "local dev server")
            )
        }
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

// After each flavour assembles, drop a nicely-named, version-stamped copy into
// app/build/outputs/apk/named/ (e.g. Wareejiye-3.20-debug.apk, NUUNE-3.20.apk) ready to hand out.
// The display label per flavour is set here; keep it in step with each flavour's app_name.
val brandLabels = mapOf("wareejiye" to "Wareejiye", "habeeye" to "Habeeye")
afterEvaluate {
    val v = android.defaultConfig.versionName
    brandLabels.forEach { (flavor, label) ->
        val cap = flavor.replaceFirstChar { it.uppercase() }
        tasks.register<Copy>("named${cap}DebugApk") {
            from(layout.buildDirectory.file("outputs/apk/$flavor/debug/app-$flavor-debug.apk"))
            into(layout.buildDirectory.dir("outputs/apk/named"))
            rename { "$label-$v-debug.apk" }
        }
        tasks.findByName("assemble${cap}Debug")?.finalizedBy("named${cap}DebugApk")
        tasks.register<Copy>("named${cap}ReleaseApk") {
            from(layout.buildDirectory.file("outputs/apk/$flavor/release/app-$flavor-release.apk"))
            into(layout.buildDirectory.dir("outputs/apk/named"))
            rename { "$label-$v.apk" }
        }
        tasks.findByName("assemble${cap}Release")?.finalizedBy("named${cap}ReleaseApk")
    }
}
