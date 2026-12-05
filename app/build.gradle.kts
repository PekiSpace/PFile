plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.pekispace.pfile"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.pekispace.pfile"
        minSdk = 26
        targetSdk = 34
        versionCode = 14
        versionName = "0.14"
    }

    // Podpisový klíč keystore/pfile.jks je v repu zašifrovaný heslem.
    // Heslo: GitHub secret PFILE_KEYSTORE_PASSWORD (Actions), lokálně soubor keystore/password.txt (není v gitu).
    // Bez hesla se debug podepíše výchozím debug klíčem a release zůstane nepodepsaný.
    val ksPassword: String? = System.getenv("PFILE_KEYSTORE_PASSWORD")?.trim()?.takeIf { it.isNotEmpty() }
        ?: rootProject.file("keystore/password.txt").takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }

    signingConfigs {
        if (ksPassword != null) {
            create("pfile") {
                storeFile = rootProject.file("keystore/pfile.jks")
                storePassword = ksPassword
                keyAlias = "pfile"
                keyPassword = ksPassword
            }
        }
    }

    buildTypes {
        debug {
            signingConfigs.findByName("pfile")?.let { signingConfig = it }
        }
        release {
            isMinifyEnabled = false
            signingConfigs.findByName("pfile")?.let { signingConfig = it }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/DEPENDENCIES",
                "/META-INF/{AL2.0,LGPL2.1}"
            )
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.drawerlayout:drawerlayout:1.2.0")
    implementation("androidx.viewpager2:viewpager2:1.1.0")
    implementation("com.google.android.material:material:1.12.0")

    // archivy 7z (LZMA přes xz) a RAR4 – vše offline, jen čtení
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("org.tukaani:xz:1.10")
    implementation("com.github.junrar:junrar:7.5.5")
    // ZIP s heslem (AES) – čtení i zápis
    implementation("net.lingala.zip4j:zip4j:2.11.5")
}
