plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val appVersionName = System.getenv("VERSION_NAME") ?: "0.1.0-beta"
val appVersionCode = (System.getenv("VERSION_CODE") ?: "1").toInt()

android {
    namespace = "com.arena.inkbrain"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.arena.inkbrain"
        minSdk = 24
        targetSdk = 34
        versionCode = appVersionCode
        versionName = appVersionName
        resourceConfigurations += listOf("en", "ru")
    }

    signingConfigs {
        create("release") {
            storeFile = file(project.findProperty("INKBRAIN_STORE_FILE") as String? ?: "../keystore/inkbrain.p12")
            storePassword = project.findProperty("INKBRAIN_STORE_PASSWORD") as String? ?: "inkbrain-beta"
            keyAlias = project.findProperty("INKBRAIN_KEY_ALIAS") as String? ?: "inkbrain"
            keyPassword = project.findProperty("INKBRAIN_KEY_PASSWORD") as String? ?: "inkbrain-beta"
            storeType = "PKCS12"
        }
    }

    androidResources {
        // PNG crunching costs seconds on every build and saves a few KB
        noCompress += listOf("ogg", "wav")
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            isShrinkResources = false
            isCrunchPngs = false
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        getByName("debug") {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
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
        buildConfig = true
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.systemProperty("robolectric.graphicsMode", "NATIVE")
                it.testLogging {
                    events("passed", "failed", "skipped")
                    showStandardStreams = true
                    exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                }
            }
        }
    }

    packaging {
        resources {
            excludes += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/*.kotlin_module")
        }
    }
}

dependencies {
    implementation("org.jbox2d:jbox2d-library:2.2.1.1")
    // ready-made platform pieces: real fling scrolling for the level grid and
    // physics based (spring) animations for the UI
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.dynamicanimation:dynamicanimation:1.0.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.12.2")
}
