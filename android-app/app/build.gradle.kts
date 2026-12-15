plugins { id("com.android.application"); id("org.jetbrains.kotlin.plugin.compose") }
android {
    namespace = "app.ridesync"
    compileSdk { version = release(37) { minorApiLevel = 0 } }
    defaultConfig {
        applicationId = "app.ridesync.prototype"
        manifestPlaceholders["rideLabel"] = "RideSync"
        minSdk = 34
        targetSdk = 36
        versionCode = 12
        versionName = "0.6.0-gmaps"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    flavorDimensions += "navigation"
    productFlavors {
        create("gmaps") {
            dimension = "navigation"
            minSdk = 34
            versionName = "0.6.0-gmaps"
            proguardFile("proguard-gmaps.pro")
            manifestPlaceholders["rideLabel"] = "RideSync"
        }
        create("demo") { dimension = "navigation"; applicationIdSuffix = ".demo"; manifestPlaceholders["rideLabel"] = "RideSync Demo" }
    }
    buildFeatures { compose = true; buildConfig = true; aidl = true }
    testOptions { unitTests.isIncludeAndroidResources = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17; isCoreLibraryDesugaringEnabled = true }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}
dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
    implementation(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:5.5.1")
    "gmapsImplementation"("dev.rikka.shizuku:api:13.1.5")
    "gmapsImplementation"("dev.rikka.shizuku:provider:13.1.5")
    debugImplementation("androidx.compose.ui:ui-tooling")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.17")
    testImplementation("com.squareup.okhttp3:mockwebserver3:5.5.1")
    testImplementation("com.squareup.okhttp3:okhttp-tls:5.5.1")
}
