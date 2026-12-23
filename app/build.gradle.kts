import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Release signing comes from the environment (CI secrets) or keystore.properties
// (local, git-ignored). Without either, release builds use the debug key.
val signingProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
// The app's own update check. Google Play forbids apps that update themselves: build for it with -Pupdates=false.
val updates = project.findProperty("updates") != "false"
fun signingValue(key: String, env: String): String? = System.getenv(env) ?: signingProps.getProperty(key)

android {
    namespace = "io.github.rgoogoonani.wgclient"
    // Compose 1.13 and Backdrop 2 need the Android 17 QPR2 (37.2) APIs to compile against.
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "io.github.rgoogoonani.wgclient"
        minSdk = 26
        targetSdk = 36
        versionCode = (project.findProperty("versionCode") as String?)?.toInt() ?: 1
        versionName = (project.findProperty("versionName") as String?) ?: "1.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Test servers for instrumented e2e tests (see .github/workflows).
        testInstrumentationRunnerArguments += mapOf(
            "e2eHost" to (System.getenv("E2E_HOST") ?: ""),
        )
        buildConfigField("boolean", "UPDATES", "$updates")
        // Another place to look for releases, for the emulator tests.
        buildConfigField("String", "UPDATE_HOST", "\"${project.findProperty("updateHost") ?: ""}\"")
    }

    signingConfigs {
        val storeFile = signingValue("storeFile", "WGC_KEYSTORE_FILE")
        if (storeFile != null && file(storeFile).exists()) {
            create("release") {
                this.storeFile = file(storeFile)
                storePassword = signingValue("storePassword", "WGC_KEYSTORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "WGC_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "WGC_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            // e2e/update.sh updates the debug app to a release build.
            applicationIdSuffix = project.findProperty("idSuffix") as String?
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
            isUniversalApk = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets {
        getByName("main") {
            // game-servers.json and iran-ips.txt, shared with the core tests.
            assets.directories.add(rootProject.file("data").path)
        }
        // The permission to open the installer.
        if (updates) listOf("debug", "release").forEach { getByName(it).manifest.srcFile("src/updates/AndroidManifest.xml") }
    }

    packaging {
        // libovpnexec.so is an executable: it must be extracted to the
        // native library dir to be runnable.
        jniLibs.useLegacyPackaging = true
        resources.excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/9/previous-compilation-data.bin")
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
        disable += setOf("MissingTranslation")
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
        unitTests.all { test ->
            test.systemProperty("robolectric.graphicsMode", "NATIVE")
            test.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
            // Screenshots of every screen land in build/outputs/roborazzi.
            test.systemProperty("roborazzi.test.record", "true")
            providers.gradleProperty("robolectricRepo").orNull?.let { test.systemProperty("robolectric.dependency.repo.url", it) }
            test.maxHeapSize = "3g"
            // Real AmneziaWG engine for EngineIntegrationTest (native/build-host.sh).
            val host = rootProject.layout.projectDirectory.dir("build/host").asFile
            if (host.resolve("libawg.so").exists()) {
                test.systemProperty("java.library.path", host.path)
                test.systemProperty("awgTestServer", host.resolve("awg-testserver").path)
            }
            // A fresh JVM per test class keeps Compose/Robolectric state from leaking between screens.
            test.forkEvery = 1
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        optIn.addAll("kotlinx.coroutines.ExperimentalCoroutinesApi")
    }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.splashscreen)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.zxing.core)
    implementation(libs.backdrop)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.uiautomator)
    androidTestImplementation(libs.kotlin.test.junit)
}
