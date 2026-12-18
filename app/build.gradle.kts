import java.io.StringReader
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.devtools.ksp")
}

val signingProps = Properties()
val externalSigningCandidates = listOfNotNull(
    System.getenv("BECOMING_SIGNING_PROPERTIES")?.let { File(it) },
    rootProject.file("signing.properties"),
    System.getenv("LOCALAPPDATA")?.let { File(it, "GuardianPanic/signing.properties") }
)
externalSigningCandidates.firstOrNull { it.exists() }?.let { propFile ->
    val cleaned = propFile.readText(Charsets.UTF_8).trimStart('\uFEFF')
    signingProps.load(StringReader(cleaned))
}

val releaseStoreFilePath: String? =
    System.getenv("BECOMING_KEYSTORE_FILE") ?: signingProps.getProperty("storeFile")
val releaseStorePassword: String? =
    System.getenv("BECOMING_KEYSTORE_PASSWORD") ?: signingProps.getProperty("storePassword")
val releaseKeyAlias: String? =
    System.getenv("BECOMING_KEY_ALIAS") ?: signingProps.getProperty("keyAlias")
val releaseKeyPassword: String? =
    System.getenv("BECOMING_KEY_PASSWORD") ?: signingProps.getProperty("keyPassword")

val hasReleaseSigning = !releaseStoreFilePath.isNullOrBlank() &&
    File(releaseStoreFilePath).exists() &&
    !releaseStorePassword.isNullOrBlank() &&
    !releaseKeyAlias.isNullOrBlank() &&
    !releaseKeyPassword.isNullOrBlank()

android {
    namespace = "com.becoming.dashboard"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.becoming.dashboard"
        minSdk = 24
        targetSdk = (project.findProperty("targetSdk")?.toString()?.toIntOrNull()) ?: 34
        versionCode = 4
        versionName = "1.2.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        val defaultSupabaseUrl = "https://aoefktfxpaasroiavnyu.supabase.co"
        val defaultSupabaseAnonKey = "sb_publishable_kTeMreygUyTITp-H36MlSA_hQBFXKwh"

        buildConfigField(
            "String",
            "SUPABASE_URL",
            "\"${(project.findProperty("SUPABASE_URL") ?: System.getenv("BECOMING_SUPABASE_URL") ?: defaultSupabaseUrl).toString()}\""
        )
        buildConfigField(
            "String",
            "SUPABASE_ANON_KEY",
            "\"${(project.findProperty("SUPABASE_ANON_KEY") ?: System.getenv("BECOMING_SUPABASE_ANON_KEY") ?: defaultSupabaseAnonKey).toString()}\""
        )
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = File(releaseStoreFilePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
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

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.maxHeapSize = "2048m"
            it.systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.incremental", "true")
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.4")

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.2")

    val composeBom = platform("androidx.compose:compose-bom:2024.06.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    val roomVersion = "2.6.1"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")

    implementation("androidx.work:work-runtime-ktx:2.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    testImplementation(composeBom)
    testImplementation("androidx.work:work-testing:2.9.0")
    testImplementation("androidx.test.espresso:espresso-core:3.5.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("org.robolectric:robolectric:4.13")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    testImplementation("org.json:json:20240303")
    testImplementation("org.xerial:sqlite-jdbc:3.45.3.0")
}
