plugins {
    id("notes.kmp.compose")
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

// Checklisten: the Android app's module (checklistsApp), including its database. The desktop target only runs the tests.
kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(projects.core.data)
            implementation(projects.core.ui)
            api(libs.kotlinx.datetime)
            implementation(libs.sqlite.bundled)
        }
        // Icons (SVG from the server), drawn like the idea icons.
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
