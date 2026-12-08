import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Romeserver Nativ – Probe-App: Startseite, Spotlight, Detailseite und Player ohne WebView (Jetpack Compose).
// Läuft neben der Romeserver-App (eigene App-ID), meldet sich selbst am Server an.
plugins {
    alias(libs.plugins.android.app)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.compiler)
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_11
        optIn.add("kotlin.RequiresOptIn")
    }
}

android {
    namespace = "at.romeserver.nativ"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "at.romeserver.nativ"
        minSdk = 26
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionName = project.getVersionName("0.1.0")
        versionCode = getVersionCode(versionName!!)
    }

    signingConfigs {
        val keystoreFile = getProperty("keystore.file")
        val keystorePassword = getProperty("keystore.password")
        val signingKeyAlias = getProperty("signing.key.alias")
        val signingKeyPassword = getProperty("signing.key.password")
        if (keystoreFile != null && keystorePassword != null && signingKeyAlias != null && signingKeyPassword != null) {
            create("release") {
                storeFile = file(keystoreFile)
                storePassword = keystorePassword
                keyAlias = signingKeyAlias
                keyPassword = signingKeyPassword
            }
        }
    }

    dependenciesInfo {
        includeInBundle = false
        includeInApk = false
    }

    buildTypes {
        getByName("release") {
            // (Probe: ohne Verkleinern – kein Risiko mit Serialisierung/Reflexion)
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

base.archivesName.set("romeserver-nativ-v${project.getVersionName("0.1.0")}")

dependencies {
    implementation(libs.bundles.coroutines)
    implementation(libs.kotlin.serialization.json)
    implementation(libs.androidx.core)
    implementation(libs.androidx.activity)
    implementation("androidx.activity:activity-compose:${libs.versions.androidx.activity.get()}")
    implementation(libs.bundles.compose)
    implementation(libs.bundles.coil)
    implementation(libs.bundles.androidx.media3)
}
