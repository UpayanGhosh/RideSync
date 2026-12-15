plugins { id("com.android.library") }
android {
    namespace = "app.ridesync.core"
    compileSdk { version = release(37) { minorApiLevel = 0 } }
    defaultConfig { minSdk = 31 }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
dependencies {
    implementation(project(":brouter"))
    testImplementation("junit:junit:4.13.2")
    testImplementation(project(":routing-fixtures"))
}
