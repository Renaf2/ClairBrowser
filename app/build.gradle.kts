plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// ---------------------------------------------------------------------------
// GeckoView : artefact par architecture, tel que listé sur maven.mozilla.org
// (geckoview-arm64-v8a-159.0.20261022150525.aar, 87,2 Mo).
//   - "arm64-v8a" : téléphones 64 bits (la quasi-totalité des appareils récents).
//   - Pour un émulateur x86_64, remplacez par "x86_64" (et l'ABI plus bas).
// Mettez la version à jour régulièrement (failles de sécurité de Gecko).
// ---------------------------------------------------------------------------
val geckoviewChannel = "arm64-v8a"
val geckoviewVersion = "159.0.20261022150525"

android {
    namespace = "app.clair.browser"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.clair.browser"
        minSdk = 29
        targetSdk = 35
        versionCode = 2
        versionName = "2.0"

        // Doit correspondre à l'artefact GeckoView choisi plus haut
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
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

    // Par défaut Android ignore les dossiers d'assets commençant par « _ ».
    // uBlock Origin a besoin de _locales/ : on retire cette règle.
    androidResources {
        ignoreAssetsPattern = "!.svn:!.git:!.ds_store:!*.scc:!CVS:!thumbs.db:!picasa.ini:!*~"
    }

    packaging {
        jniLibs { useLegacyPackaging = true } // libxul.so compressé : APK nettement plus petit
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("org.mozilla.geckoview:geckoview-$geckoviewChannel:$geckoviewVersion")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.preference:preference-ktx:1.2.1")
}

// GeckoView tire androidx.core 1.19.x, qui exige le plugin Android 9.1+.
// On impose 1.17.0 (compatible avec le plugin 8.13) pour rester sur l'AGP 8.
configurations.all {
    resolutionStrategy {
        force("androidx.core:core:1.17.0")
        force("androidx.core:core-ktx:1.17.0")
    }
}
