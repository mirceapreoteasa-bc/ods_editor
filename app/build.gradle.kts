import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

// Release signing: the key and its passwords stay on the developer's computer, in
// keystore.properties at the project root (not in git; see keystore.properties.example).
// Without that file, release builds are left unsigned and debug builds work as before.
val keystoreFile = rootProject.file("keystore.properties")
val keystore = Properties().apply { if (keystoreFile.exists()) keystoreFile.inputStream().use { load(it) } }

android {
    namespace = "org.odseditor.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.odseditor.app"
        // Android 8 and newer: Armor 30 Pro (15), BV5200 Pro (12), Android 9 phones
        minSdk = 26
        targetSdk = 35
        versionCode = 4
        versionName = "0.3.0"
    }

    signingConfigs {
        if (keystoreFile.exists()) {
            create("release") {
                storeFile = file(keystore.getProperty("storeFile").replaceFirst("~", System.getProperty("user.home")))
                storePassword = keystore.getProperty("storePassword")
                keyAlias = keystore.getProperty("keyAlias")
                keyPassword = keystore.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions { jvmTarget = "17" }

    // the PDF writing code: shared with the PC tests in pdf-box-test (which swap the package names)
    sourceSets["main"].java.srcDir("../pdf-box/src/main/kotlin")
}

dependencies {
    implementation(project(":ods-core"))
    implementation(project(":pdf-core"))
    // writes PDFs (forms, text boxes); BouncyCastle is only for PDFs locked with a certificate: left out (11 MB)
    implementation(libs.pdfbox.android) { exclude(group = "org.bouncycastle") }
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    testImplementation(libs.junit)
}
