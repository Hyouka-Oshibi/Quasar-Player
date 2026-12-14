import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val signingProperties = Properties().apply {
    val propertiesFile = rootProject.file("signing.properties")
    if (propertiesFile.isFile) {
        propertiesFile.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.hyouka.quasarplayer"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.hyouka.quasarplayer"
        minSdk = 26
        targetSdk = 35
        versionCode = 24
        versionName = "0.10.6"
        ndk {
            abiFilters.addAll(listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64"))
        }
    }

    signingConfigs {
        create("release") {
            val keystorePath = signingProperties.getProperty("storeFile")
                ?: System.getenv("ANDROID_RELEASE_KEYSTORE_PATH")
                ?: "release.keystore"
            val keystorePassword = signingProperties.getProperty("storePassword")
                ?: System.getenv("ANDROID_RELEASE_KEYSTORE_PASSWORD").orEmpty()
            storeFile = rootProject.file(keystorePath)
            storePassword = keystorePassword
            keyAlias = signingProperties.getProperty("keyAlias", "key0")
            keyPassword = signingProperties.getProperty("keyPassword")
                ?: System.getenv("ANDROID_RELEASE_KEYSTORE_PASSWORD").orEmpty()
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    flavorDimensions += "edition"
    productFlavors {
        create("bare") {
            dimension = "edition"
        }
        create("full") {
            dimension = "edition"
        }
    }

    applicationVariants.all {
        if (buildType.name == "release") {
            val isBare = flavorName == "bare"
            val apkName = if (isBare) {
                "QuasarPlayer-bare.$versionName.apk"
            } else {
                "QuasarPlayer.$versionName.apk"
            }
            outputs.all {
                (this as com.android.build.gradle.internal.api.BaseVariantOutputImpl).outputFileName = apkName
            }
        }
    }

    buildFeatures {
        compose = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        resources.excludes.add("META-INF/**")
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols.add("**/*.so")
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(project(":shared"))
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation(platform("androidx.compose:compose-bom:2025.02.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.8")
    implementation("org.burnoutcrew.composereorderable:reorderable:0.9.6")
    implementation("io.coil-kt:coil-compose:2.6.0")

    // DataStore Preferences
    implementation("androidx.datastore:datastore-preferences:1.1.2")

    // Playback: ExoPlayer + MediaSession
    val media3Version = "1.5.1"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-session:$media3Version")

    // JSON serialization
    implementation("com.squareup.moshi:moshi-kotlin:1.15.2")

    // YoutubeDL & FFmpeg are ONLY bundled in the `full` flavor; `bare` is a pure local player
    "fullImplementation"("io.github.junkfood02.youtubedl-android:library:0.18.1")
    "fullImplementation"("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("net.jthink:jaudiotagger:3.0.1")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")
    implementation("androidx.documentfile:documentfile:1.0.1")

    testImplementation("junit:junit:4.13.2")
    debugImplementation("androidx.compose.ui:ui-tooling")
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
