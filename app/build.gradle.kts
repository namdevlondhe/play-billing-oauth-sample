import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.roborazzi)
}

/**
 * Real provider IDs come from local.properties (never committed) or -P flags. Anything left empty runs against the
 * in-app demo provider or demo store instead, so a fresh clone builds and runs with no accounts at all.
 */
val localProperties = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use(::load)
}

fun setting(name: String): String =
    (findProperty(name) as String?) ?: localProperties.getProperty(name) ?: ""

android {
    namespace = "dev.namdev.billingoauth"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.namdev.billingoauth"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"

        buildConfigField("String", "GOOGLE_SERVER_CLIENT_ID", "\"${setting("googleServerClientId")}\"")
        buildConfigField("String", "MICROSOFT_CLIENT_ID", "\"${setting("microsoftClientId")}\"")
        buildConfigField("String", "DROPBOX_APP_KEY", "\"${setting("dropboxAppKey")}\"")
        buildConfigField("boolean", "PLAY_BILLING", setting("playBilling").ifEmpty { "false" })
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    implementation(project(":billing-core"))
    implementation(project(":auth-core"))
    implementation(libs.play.billing)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services)
    implementation(libs.googleid)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    debugImplementation(libs.compose.ui.test.manifest)
}
