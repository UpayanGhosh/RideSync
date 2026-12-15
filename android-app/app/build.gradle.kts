plugins { id("com.android.application"); id("org.jetbrains.kotlin.plugin.compose") }
android {
    namespace = "app.ridesync"
    compileSdk { version = release(37) { minorApiLevel = 0 } }
    defaultConfig {
        applicationId = "app.ridesync.prototype"
        manifestPlaceholders["rideLabel"] = "RideSync"
        minSdk = 31
        targetSdk = 36
        versionCode = 11
        versionName = "0.4.0-online-prototype"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    flavorDimensions += "navigation"
    productFlavors {
        create("gmaps") { dimension = "navigation"; applicationIdSuffix = ".gmaps"; minSdk = 34; versionName = "0.5.0-gmaps"; proguardFile("proguard-gmaps.pro"); manifestPlaceholders["rideLabel"] = "RideSync Maps" }
        create("demo") { dimension = "navigation"; applicationIdSuffix = ".demo" }
        create("offline") {
            dimension = "navigation"
            versionCode = 4
            versionName = "0.2.0-offline-prototype"
        }
        create("online") {
            dimension = "navigation"
            if (providers.gradleProperty("ridesyncSideBySide").orNull == "true") {
                applicationIdSuffix = ".trial"
                manifestPlaceholders["rideLabel"] = "RideSync Test"
            }
            val routeUrl = providers.gradleProperty("ridesyncRouteUrl").orElse("https://valhalla1.openstreetmap.de/route").get()
            require(routeUrl.startsWith("https://") && routeUrl.none { it in "\"\\\r\n" })
            buildConfigField("String", "ROUTE_URL", "\"$routeUrl\"")
        }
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
    "offlineImplementation"("org.mapsforge:mapsforge-map-android:0.25.0")
    "offlineImplementation"("org.mapsforge:mapsforge-map-reader:0.25.0")
    "offlineImplementation"("org.mapsforge:mapsforge-themes:0.25.0")
    "offlineImplementation"("com.caverock:androidsvg:1.4")
    debugImplementation("androidx.compose.ui:ui-tooling")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.17")
    testImplementation("com.squareup.okhttp3:mockwebserver3:5.5.1")
    testImplementation("com.squareup.okhttp3:okhttp-tls:5.5.1")
}
