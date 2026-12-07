plugins {
    id("notes.kmp.compose")
    alias(libs.plugins.ksp)
}

// Aufgaben: shared by the Android app (tasksApp) and, later, a desktop app. Android-only parts live in androidMain and
// are skipped with -Pnotes.desktopOnly=true (no Android target then).
kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(projects.core.data)
            implementation(projects.core.ui)
            implementation(libs.reorderable)
        }
        // Task icons (SVG from the server), drawn like the shopping app's product icons.
        findByName("androidMain")?.dependencies {
            implementation(libs.androidsvg)
        }
        getByName("desktopTest").dependencies {
            implementation(libs.sqlite.bundled)
        }
    }
}

// The repository tests run against a real in-memory Room database (desktopTest only; the app has its own).
dependencies {
    add("kspDesktopTest", libs.room.compiler)
}
