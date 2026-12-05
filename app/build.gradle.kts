import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use { load(it) }
}
val releaseStoreFilePath = keystoreProps.getProperty("storeFile")
    ?: System.getenv("ASTRADROP_STORE_FILE")
val releaseStorePassword = keystoreProps.getProperty("storePassword")
    ?: System.getenv("ASTRADROP_STORE_PASSWORD")
val releaseKeyAlias = keystoreProps.getProperty("keyAlias")
    ?: System.getenv("ASTRADROP_KEY_ALIAS")
val releaseKeyPassword = keystoreProps.getProperty("keyPassword")
    ?: System.getenv("ASTRADROP_KEY_PASSWORD")
val hasReleaseKeystore = !releaseStoreFilePath.isNullOrBlank() &&
    rootProject.file(releaseStoreFilePath).exists() &&
    !releaseStorePassword.isNullOrBlank() &&
    !releaseKeyAlias.isNullOrBlank() &&
    !releaseKeyPassword.isNullOrBlank()

android {
    namespace = "dev.astradrop"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.astradrop"
        minSdk = 33
        targetSdk = 35
        // Conscrypt's native TLS library (SolEngine pairing): phone CPUs only.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        versionCode = 184
        versionName = "3.6.2"
    }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = rootProject.file(releaseStoreFilePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        getByName("debug") {
            isDebuggable = true
            isMinifyEnabled = false
            if (hasReleaseKeystore) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        release {
            isDebuggable = false
            // libadb pulls in all of BouncyCastle (~7 MB) for a few algorithms; R8 shrinks only
            // BouncyCastle (see shrink-rules.pro).
            isMinifyEnabled = true
            proguardFiles("shrink-rules.pro")
            signingConfig = if (hasReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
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
        unitTests.isReturnDefaultValues = true
    }
    packaging { resources.excludes += listOf("org/bouncycastle/**", "META-INF/versions/**/OSGI-INF/**") }
}

dependencies {
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("org.conscrypt:conscrypt-android:2.5.3")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
