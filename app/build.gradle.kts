plugins {
    id("com.android.application")
}

android {
    namespace = "app.pausebreak"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.pauseamoment"
        minSdk = 26
        targetSdk = 36
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1.0." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")

        // PAUSE_TEST=1 makes the test copy: its own app next to the real one, where buying Plus is pretend
        val test = System.getenv("PAUSE_TEST") == "1"
        if (test) applicationIdSuffix = ".test"
        manifestPlaceholders["appLabel"] = if (test) "Pause It Test" else "@string/app_name"
        manifestPlaceholders["pauseTask"] = if (test) "app.pausebreak.test.pause" else "app.pausebreak.pause"
    }

    // The signing key comes from GitHub secrets, so every build can update the
    // installed app without wiping its settings.
    val ks = System.getenv("PAUSE_KEYSTORE")
    signingConfigs {
        if (ks != null && file(ks).exists()) {
            create("pause") {
                storeFile = file(ks)
                storePassword = System.getenv("PAUSE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("PAUSE_KEY_ALIAS") ?: "pause"
                keyPassword = System.getenv("PAUSE_KEY_PASSWORD") ?: System.getenv("PAUSE_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("pause") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // Google Play's payment part, for Pause It Plus
    implementation("com.android.billingclient:billing:9.2.1")
    // it brings two ages of Kotlin's library: keep one
    implementation(platform("org.jetbrains.kotlin:kotlin-bom:1.8.22"))
}
