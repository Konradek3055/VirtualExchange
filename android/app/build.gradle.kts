plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val ciKeystoreFile = System.getenv("KEYSTORE_FILE")
val ciKeystorePassword = System.getenv("KEYSTORE_PASSWORD")
val ciKeyAlias = System.getenv("KEY_ALIAS")
val ciKeyPassword = System.getenv("KEY_PASSWORD")
val ciSigningCredentialsAvailable = listOf(
    ciKeystoreFile,
    ciKeystorePassword,
    ciKeyAlias,
    ciKeyPassword
).all { !it.isNullOrBlank() }

android {
    namespace = "pl.virtualexchange"
    compileSdk = 35
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "pl.virtualexchange"
        minSdk = 26
        targetSdk = 35
        versionCode = 11
        versionName = "1.0"
        // Aplikacja jest po polsku – tłumaczenia bibliotek na inne języki tylko zwiększałyby APK.
        resourceConfigurations += listOf("pl", "en")
        // Silnik gier VX (C++) – telefony arm64 i emulatory x86_64
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        externalNativeBuild { cmake { arguments += listOf("-DANDROID_STL=c++_shared") } }
    }

    externalNativeBuild {
        cmake {
            path = file("../../engine/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        create("ciSigning") {
            if (ciSigningCredentialsAvailable) {
                storeFile = file(requireNotNull(ciKeystoreFile))
                storePassword = requireNotNull(ciKeystorePassword)
                keyAlias = requireNotNull(ciKeyAlias)
                keyPassword = requireNotNull(ciKeyPassword)
            }
        }
    }

    buildTypes {
        getByName("debug") {
            if (ciSigningCredentialsAvailable) {
                signingConfig = signingConfigs.getByName("ciSigning")
            }
        }
        // Wersja dla graczy: R8 usuwa nieużywany kod i ikony, kompaktuje resztę, Compose działa bez narzutu debugowania.
        // Ten sam klucz co dotąd, więc wydanie instaluje się jako aktualizacja bez utraty danych.
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (ciSigningCredentialsAvailable) signingConfigs.getByName("ciSigning")
                else signingConfigs.getByName("debug")
        }
    }

    packaging {
        resources {
            excludes += listOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/*.version", "/META-INF/*.kotlin_module",
                "DebugProbesKt.bin", "kotlin/**.kotlin_builtins", "/*.properties")
        }
    }
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    // Lista serwerów online (public/servers.json) jedzie w APK jako kopia na pierwszy start;
    // aktualną aplikacja pobiera z GitHuba, więc zmiana adresu serwera nie wymaga nowego APK.
    sourceSets["main"].assets.srcDir("../../public")
    // Przykładowe gry silnika VX (assets/vx/*.vx)
    sourceSets["main"].assets.srcDir("../../engine/assets")

    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                // Zrzuty ekranu (Robolectric) tylko na żądanie: gradle ... -Dscreens=true
                it.systemProperty("screens", System.getProperty("screens") ?: "false")
                it.maxHeapSize = "3g"
            }
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.06.00"))
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.foundation:foundation")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    // Androidowy org.json używa stubów w testach JVM; ta implementacja zapewnia działające metody.
    testImplementation("org.json:json:20240303")
    // Zrzuty ekranu interfejsu w testach JVM (Robolectric + natywna grafika).
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation(platform("androidx.compose:compose-bom:2024.06.00"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
