plugins { id("java-library") }
java { sourceCompatibility=JavaVersion.VERSION_17;targetCompatibility=JavaVersion.VERSION_17 }
sourceSets.main {
    java.srcDirs(listOf("core","mapaccess","util","expressions","codec").map { "vendor/brouter-$it/src/main/java" })
}
