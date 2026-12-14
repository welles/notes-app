plugins {
    id("notes.kmp.compose")
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

// Ideen: the Android app's module (ideasApp), including its database. The desktop target only runs the tests.
kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(projects.core.data)
            implementation(projects.core.ui)
            api(libs.kotlinx.datetime)
            implementation(libs.sqlite.bundled)
        }
        // Idea icons (SVG from the server), drawn like the task icons.
        findByName("androidMain")?.dependencies {
            implementation(libs.androidsvg)
            // Speech input in the "Neue Idee" field.
            implementation(libs.androidx.activity.compose)
        }
    }
}

room {
    // Exported and committed: basis for migration tests from every published schema.
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    if (providers.gradleProperty("notes.desktopOnly").orNull != "true") add("kspAndroid", libs.room.compiler)
    add("kspDesktop", libs.room.compiler)
}
