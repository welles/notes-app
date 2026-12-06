plugins {
    id("notes.kmp.compose")
    alias(libs.plugins.ksp)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(projects.core.data)
            implementation(projects.core.ui)
            implementation(libs.cmp.ui.backhandler)
        }
        // Product icons (SVG): small and without its own image pipeline; other targets show the emoji.
        androidMain.dependencies {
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
