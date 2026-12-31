// Asks LiteRT-LM models the held-out talks on a computer. See src/Main.kt.
plugins {
    kotlin("jvm") version "2.5.0"
    application
}

dependencies {
    // The same version as the app's (gradle/libs.versions.toml).
    implementation("com.google.ai.edge.litertlm:litertlm-jvm:0.21.0")
    implementation("org.json:json:20250517")
}

// The app's own rules for her answers, not a copy.
val app = file("../../app/src/main/kotlin/app/pocketcalc/pet")
sourceSets.main { kotlin.setSrcDirs(listOf("src", app)); kotlin.include("Main.kt", "LfmTalk.kt", "LfmPrompt.kt") }
application { mainClass = "MainKt" }
