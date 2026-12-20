plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.kavachcircle.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.kavachcircle.app"
        minSdk = 26
        targetSdk = 34
        // The CI build number, so the app shows which website build is installed and each build updates the last one.
        val build = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionCode = build
        versionName = "1.0.$build"
        // Phase 2 tamper check: SHA-256 of the release signing certificate, set by CI from the signing key.
        // Empty in local and PR builds, where the check is skipped.
        val certSha256 = (System.getenv("SPD_CERT_SHA256") ?: "").lowercase().replace(":", "").filter { it in "0123456789abcdef" }
        buildConfigField("String", "CERT_SHA256", "\"$certSha256\"")
    }

    buildFeatures {
        buildConfig = true
    }

    // Release signing comes from environment variables so no key or password lives in the repo.
    // CI sets these from GitHub Actions secrets; see "Release signing" in README.md.
    val releaseStoreFile = System.getenv("SIGNING_STORE_FILE")
    signingConfigs {
        if (releaseStoreFile != null) {
            create("release") {
                storeFile = file(releaseStoreFile)
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        getByName("debug") {
            // Demo mode (1-minute calls, 1-minute guardian wait) exists only in test builds.
            buildConfigField("boolean", "DEMO_ALLOWED", "true")
        }
        getByName("release") {
            buildConfigField("boolean", "DEMO_ALLOWED", "false")
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Without SIGNING_STORE_FILE the release APK is left unsigned (and is not installable).
            if (releaseStoreFile != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        // A signed, non-debuggable test build for judges and testers: same as release, but demo mode
        // (1-minute calls, 1-minute guardian wait) can be switched on. Separate app id and name
        // ("S.P.D Demo"), so it never replaces the real app.
        create("demo") {
            initWith(getByName("release"))
            buildConfigField("boolean", "DEMO_ALLOWED", "true")
            applicationIdSuffix = ".demo"
            versionNameSuffix = "-demo"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    testOptions {
        // Robolectric runs the real app classes (activities, SMS receiver, engine) on the JVM for the flow tests.
        unitTests.isIncludeAndroidResources = true
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    // Wave 2: fingerprint-unlocked approval keys, and QR codes for in-person pairing
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
}
