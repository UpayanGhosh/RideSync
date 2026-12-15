plugins { id("java-library") }
java { sourceCompatibility=JavaVersion.VERSION_17;targetCompatibility=JavaVersion.VERSION_17 }
sourceSets.main {
    java.srcDir("../brouter/vendor/brouter-map-creator/src/main/java")
    resources.srcDir("../brouter/vendor/brouter-map-creator/src/test/resources")
}
dependencies {
    implementation(project(":brouter"))
    implementation("org.openstreetmap.osmosis:osmosis-osm-binary:0.48.3")
}
