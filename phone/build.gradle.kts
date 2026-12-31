plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val appVersionName = providers.gradleProperty("VERSION_NAME").getOrElse("0.3.0")
val gitCommitCount: Int = try {
    val process = ProcessBuilder("git", "rev-list", "--count", "HEAD")
        .directory(rootProject.projectDir)
        .redirectErrorStream(true)
        .start()
    val output = process.inputStream.bufferedReader().readText().trim()
    if (process.waitFor() == 0) output.toIntOrNull()?.coerceAtLeast(1) ?: 1 else 1
} catch (_: Exception) {
    1
}

val keystorePath = System.getenv("PHONE_KEYSTORE_PATH")?.takeIf { it.isNotBlank() && File(it).isFile }
    ?: System.getenv("WEAROS_KEYSTORE_PATH")?.takeIf { it.isNotBlank() && File(it).isFile }
val keystorePassword = System.getenv("PHONE_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
    ?: System.getenv("WEAROS_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
val keyAliasValue = System.getenv("PHONE_KEY_ALIAS")?.takeIf { it.isNotBlank() }
    ?: System.getenv("WEAROS_KEY_ALIAS")?.takeIf { it.isNotBlank() }
val keyPasswordValue = System.getenv("PHONE_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
    ?: System.getenv("WEAROS_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
val hasReleaseKeystore =
    keystorePath != null && keystorePassword != null && keyAliasValue != null && keyPasswordValue != null

android {
    namespace = "com.watchtalk.phone"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.watchtalk.phone"
        minSdk = 28
        targetSdk = 36
        versionCode = gitCommitCount
        versionName = appVersionName
    }

    sourceSets {
        getByName("main") {
            // Reuse the prebuilt native C libopus JNI libraries built by scripts/build-native-opus.sh.
            jniLibs.srcDirs("../app/src/main/jniLibs")
        }
    }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = File(keystorePath!!)
                storePassword = keystorePassword
                keyAlias = keyAliasValue
                keyPassword = keyPasswordValue
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            ndk {
                abiFilters += listOf("arm64-v8a")
            }
            if (System.getenv("GITHUB_REF_TYPE") == "tag" && !hasReleaseKeystore) {
                throw GradleException("Release tag build requires WEAROS_KEYSTORE_* (or PHONE_KEYSTORE_*) secrets.")
            }
            signingConfig = if (hasReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)

    implementation(libs.androidx.browser)
    implementation(libs.androidx.wear.remote.interactions)
    implementation(libs.play.services.wearable)
    implementation(libs.kotlinx.coroutines.guava)
    implementation(libs.guava)

    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.concentus)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
