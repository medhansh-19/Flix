import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val flixVersion = Properties().apply { rootProject.file("version.properties").inputStream().use { load(it) } }
providers.gradleProperty("flixBuildDirectory").orNull?.let { layout.buildDirectory.set(file(it)) }

android {
    namespace = "com.flix.sender"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.flix.sender"
        minSdk = 26
        targetSdk = 36
        versionCode = providers.gradleProperty("flixVersionCode").orNull?.toInt() ?: flixVersion.getProperty("versionCode").toInt()
        versionName = providers.gradleProperty("flixVersionName").orNull ?: flixVersion.getProperty("versionName")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    sourceSets.getByName("androidTest").assets.srcDir("../../Sources/Flix/Resources")

    val stableSigning = File(System.getProperty("user.home"), "Library/Application Support/Flix/AndroidSigning/development.keystore")
    if (stableSigning.isFile) signingConfigs.getByName("debug").storeFile = stableSigning
    buildTypes.getByName("release") {
        isMinifyEnabled = false
        signingConfig = signingConfigs.getByName("debug")
    }

    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("androidx.camera:camera-view:1.4.2")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.10.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
}
