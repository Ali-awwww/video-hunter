import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("app.cash.paparazzi")
}
android {
    namespace = "com.abumuadh.videohunter"
    compileSdk = 35
    buildToolsVersion = "35.0.0"
    defaultConfig {
        applicationId = "com.abumuadh.videohunter"
        minSdk = 29
        targetSdk = 35
        versionCode = 83
        versionName = "0.3.74"
        ndk { abiFilters += listOf("arm64-v8a") }
    }
    buildFeatures { compose = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    packaging { jniLibs { useLegacyPackaging = true } }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.maxHeapSize = "2g"
                it.testLogging { showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
                it.systemProperty("screenshots", System.getProperty("screenshots") ?: "true")
                // Robolectric downloads its android-all runtime at test time.
                // Use a local offline repository only when one is actually
                // available: an explicit ROBOLECTRIC_DEPENDENCY_REPO_URL, or
                // the prefetched cache under ~/workspace/tools/maven-cache on
                // the development VM. Elsewhere (CI, other machines) leave
                // Robolectric's defaults so it downloads from Maven Central.
                val robolectricRepoUrl = System.getenv("ROBOLECTRIC_DEPENDENCY_REPO_URL")
                    ?: File(System.getProperty("user.home"), "workspace/tools/maven-cache")
                        .takeIf { dir -> dir.isDirectory }
                        ?.let { dir -> dir.toURI().toString() }
                if (robolectricRepoUrl != null) {
                    it.systemProperty("robolectric.offline", "true")
                    it.systemProperty("robolectric.dependency.repo.id", "local")
                    it.systemProperty("robolectric.dependency.repo.url", robolectricRepoUrl)
                }
            }
        }
    }
}
dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel:2.8.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-savedstate:2.8.3")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
    implementation("com.fasterxml.jackson.core:jackson-databind:2.18.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation("androidx.test:core-ktx:1.6.1")
    testImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
