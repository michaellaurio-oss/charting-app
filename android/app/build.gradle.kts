import java.util.Properties

// local.properties (on the PC only, never committed) holds the SDK path and, for AI charting:
//   claude.apiKey=sk-ant-...
//   claude.model=claude-sonnet-5-5     (optional; this is the default)
// and, for Import from Epic (fhir.epic.com app registration, Non-Production Client ID):
//   epic.clientId=...
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The database scripts live once, in the repo root (schema.sql, seed.sql).
// This copies them into the app at build time so the app and the design never drift apart.
val copyDbScripts by tasks.registering(Copy::class) {
    from(rootProject.file("../schema.sql"), rootProject.file("../seed.sql"))
    into(layout.buildDirectory.dir("generated/dbscripts/db"))
}

android {
    namespace = "com.laurio.charting"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.laurio.charting"
        // Android 11+: its built-in SQLite (3.28) supports the window function in v_weight_trend.
        minSdk = 30
        targetSdk = 35
        versionCode = 51
        versionName = "2.0-epic.7"

        // Built into the app for the prototype. Don't share the APK while it holds your key.
        buildConfigField("String", "CLAUDE_API_KEY", "\"${localProps.getProperty("claude.apiKey", "").trim()}\"")
        buildConfigField("String", "EPIC_CLIENT_ID", "\"${localProps.getProperty("epic.clientId", "").trim()}\"")
        buildConfigField("String", "EPIC_FHIR_BASE", "\"${localProps.getProperty("epic.fhirBase", "https://fhir.epic.com/interconnect-fhir-oauth/api/FHIR/R4").trim()}\"")
        buildConfigField("String", "CLAUDE_MODEL", "\"${localProps.getProperty("claude.model", "claude-sonnet-5-5").trim()}\"")
    }

    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/dbscripts"))

    // Same signing key as Cardio Log and Workout Log (app/debug.keystore, standard debug passwords),
    // kept in the repo so updates always install over the previous build without uninstalling.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
        }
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
}

tasks.named("preBuild") { dependsOn(copyDbScripts) }

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    // Import from Epic: Epic's sign-in opens in a custom tab (a browser window owned by the app).
    implementation("androidx.browser:browser:1.8.0")
}
