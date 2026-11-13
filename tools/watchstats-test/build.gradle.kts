// JVM tests of player/WatchStats.kt and player/RoomWatch.kt (profile statistics / watch-event / history rules). Plain Kotlin, Maven Central only:
//   cd tools/watchstats-test && gradle test
plugins { kotlin("jvm") version "2.0.21" }
sourceSets {
    main {
        kotlin {
            srcDir("src/main/kotlin")
            // the real class from the app, compiled unchanged (it only needs coroutines, org.json and ApiException)
            srcDir("../../app/src/main/java/cc/animeon/tv/player")
            include("WatchStats.kt", "RoomWatch.kt", "cc/animeon/tv/data/**")
        }
    }
}
dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("org.json:json:20240303")
    testImplementation(kotlin("test"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}
tasks.test {
    useJUnitPlatform()
    testLogging { events("passed", "failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
