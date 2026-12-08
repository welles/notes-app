plugins {
    id("notes.kmp.compose")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.data)
            api(projects.core.sync)
            implementation(libs.cmp.ui.backhandler)
            implementation(libs.reorderable)
        }
        findByName("androidMain")?.dependencies { implementation(libs.androidx.activity.compose) }
        getByName("desktopTest").dependencies {
            implementation(kotlin("test"))
            // Skia's native library for the image codec tests.
            implementation(compose.desktop.currentOs)
        }
    }
}
