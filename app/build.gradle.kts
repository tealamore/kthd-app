import java.util.Properties
import org.gradle.testing.jacoco.plugins.JacocoTaskExtension

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.ksp)
}

// Server address and shared API key. Set them in local.properties (not committed):
//   kthd.apiBaseUrl=https://your-app.fly.dev/
//   kthd.apiKey=the-key-set-as-JITAI_API_KEY-on-the-server
// or pass -Pkthd.apiBaseUrl=... -Pkthd.apiKey=... to Gradle.
val localProperties = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
fun kthdSetting(name: String): String? =
    (findProperty(name) as String?) ?: localProperties.getProperty(name)
val apiBaseUrl = (kthdSetting("kthd.apiBaseUrl")?.takeIf { it.isNotBlank() }
    ?: throw GradleException(
        "kthd.apiBaseUrl is not set. Add kthd.apiBaseUrl=https://... to local.properties " +
            "or pass -Pkthd.apiBaseUrl=... to Gradle."
    )).let { if (it.endsWith("/")) it else "$it/" }
val apiKey = kthdSetting("kthd.apiKey") ?: ""

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(17))
    }
}

android {
    namespace = "com.tealamore.kthd"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.tealamore.kthd"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "API_BASE_URL", "\"$apiBaseUrl\"")
        buildConfigField("String", "API_KEY", "\"$apiKey\"")
    }

    buildTypes {
        debug {
            // Measure which lines the unit tests run (JaCoCo). CI reports it and checks it doesn't drop.
            enableUnitTestCoverage = true
        }
        release {
            optimization {
                enable = false
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
}

// Robolectric loads app classes in its own class loader; without these settings
// JaCoCo misses them and reports Robolectric-tested code as uncovered.
plugins.withId("jacoco") {
    tasks.withType<Test>().configureEach {
        configure<JacocoTaskExtension> {
            isIncludeNoLocationClasses = true
            excludes = listOf("jdk.internal.*")
        }
    }
}

// Room writes each database version's schema here; commit it. Migrations are checked against it.
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.fragment.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.navigation.fragment.ktx)
    implementation(libs.androidx.navigation.ui.ktx)
    implementation(libs.material)
    
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.retrofit)
    implementation(libs.retrofit.gson)
    implementation(libs.okhttp.logging)
    implementation(libs.androidx.work.runtime.ktx)
    ksp(libs.androidx.room.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.work.testing)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}
// A release build for participants must talk to the real server over HTTPS with the key set.
if (gradle.startParameter.taskNames.any { it.contains("Release", ignoreCase = true) }) {
    require(apiBaseUrl.startsWith("https://")) {
        "kthd.apiBaseUrl must be an https:// address for a release build (now: $apiBaseUrl)"
    }
    require(apiKey.isNotEmpty()) { "kthd.apiKey must be set for a release build" }
}
