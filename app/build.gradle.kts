import java.util.Properties
import java.io.FileInputStream

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    id("com.google.gms.google-services")
    id("com.google.firebase.appdistribution")
}

android {
    namespace = "com.core.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.core.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 8
        versionName = "1.0.7-beta"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters.addAll(listOf("arm64-v8a", "armeabi-v7a"))
        }
    }

    val keystorePropsFile = rootProject.file("keystore.properties")
    val keystoreProps = Properties()
    val hasKeystoreProps = keystorePropsFile.exists()
    if (hasKeystoreProps) {
        FileInputStream(keystorePropsFile).use { stream ->
            keystoreProps.load(stream)
        }
    }

    signingConfigs {
        create("release") {
            if (hasKeystoreProps) {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile").removePrefix("../"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    val serviceKeyFile = file(
        System.getenv("GOOGLE_APPLICATION_CREDENTIALS")
            ?: "${System.getProperty("user.home")}/.gemini/firebase-appdistro-key.json"
    )

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (hasKeystoreProps) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            firebaseAppDistribution {
                appId = "1:615472965967:android:09c7c5c0a804a04c423d3a"
                artifactType = "APK"
                groups = "internal-testers"
                testers = "ashokashok66361@gmail.com, jogi.workdocs@gmail.com, jogianji62@gmail.com, kakasuribabu707@gmail.com, maheshdhoni7633@gmail.com, hello@cocalit.in, vijay.palakodeti@gmail.com"
                releaseNotes = """
                    CORE v1.0.7-beta:
                    - Redesigned Navigation Drawer: replaced redundant tabs with dedicated accessible buttons (Settings, About Us, Report Bug) with recommended 48dp touch targets and removed duplicate close button.
                    - Hierarchical Settings Redesign: organized preferences into dedicated subcollections (Speech & Audio, Display & Typography, Reading & Navigation, System & Maintenance) with dedicated up-navigation.
                    - Kokoro Neural TTS Fix: resolved DOCX/PDF text processing stall with symbol expansion, soft-hyphen stripping, model directory isolation, and sequential chunk synthesis.
                    - Player Autofocus & Touch Targets: increased TTS toggle button to recommended 48dp minimum interactive touch target and added automatic focus transfer to the Play/Pause button upon activation.
                """.trimIndent()
                if (serviceKeyFile.exists()) {
                    serviceCredentialsFile = serviceKeyFile.absolutePath
                }
            }
        }
        debug {
            signingConfig = if (hasKeystoreProps) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            firebaseAppDistribution {
                appId = "1:615472965967:android:09c7c5c0a804a04c423d3a"
                artifactType = "APK"
                groups = "internal-testers"
                testers = "ashokashok66361@gmail.com, jogi.workdocs@gmail.com, jogianji62@gmail.com, kakasuribabu707@gmail.com, maheshdhoni7633@gmail.com, hello@cocalit.in, vijay.palakodeti@gmail.com"
                releaseNotes = "CORE Debug v1.0.7-beta: Redesigned drawer, hierarchical settings, Kokoro TTS fix, and updated internal testers."
                if (serviceKeyFile.exists()) {
                    serviceCredentialsFile = serviceKeyFile.absolutePath
                }
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:parser-api"))
    implementation(project(":feature:parser-docx"))
    implementation(project(":feature:parser-pdf"))
    implementation(project(":feature:viewer"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.play.app.update)
    implementation("com.google.firebase:firebase-appdistribution-api-ktx:16.0.0-beta14")
    debugImplementation("com.google.firebase:firebase-appdistribution:16.0.0-beta14")

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    testImplementation(libs.junit)
    testImplementation("org.json:json:20240303")
    testImplementation(libs.kotlinx.coroutines.test)

    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
