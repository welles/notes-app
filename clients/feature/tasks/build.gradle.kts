plugins {
    id("notes.kmp.compose")
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

// Aufgaben: shared by the Android app (tasksApp) and the desktop app (tasksDesktopApp), including their database.
// Android-only parts live in androidMain and are skipped with -Pnotes.desktopOnly=true (no Android target then).
kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(projects.core.data)
            implementation(projects.core.ui)
            implementation(libs.reorderable)
            api(libs.kotlinx.datetime)
            implementation(libs.sqlite.bundled)
        }
        // Task icons (SVG from the server), drawn like the shopping app's product icons.
        findByName("androidMain")?.dependencies {
            implementation(libs.androidsvg)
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
