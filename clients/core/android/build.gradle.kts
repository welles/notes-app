plugins {
    id("notes.kmp.library")
}

// Android-only building blocks every client app shares: self-update, credentials, QR pairing, background sync,
// the application start. Not part of the desktop-only (Nix) build.
kotlin {
    sourceSets {
        androidMain.dependencies {
            api(projects.core.ui)
            api(libs.androidx.work)
            api(libs.lifecycle.process)
            implementation(libs.androidx.activity.compose)
            implementation(libs.koin.android)
            implementation(libs.koin.androidx.workmanager)
            implementation(libs.kotlinx.coroutines.android)
            implementation(libs.androidx.datastore)
            implementation(libs.tink.android)
            implementation(libs.code.scanner)
        }
    }
    // Ships the backup rules for the credentials (res/xml).
    extensions.configure<com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget>("android") {
        androidResources { enable = true }
        optimization { consumerKeepRules.apply { publish = true; file("consumer-rules.pro") } }
    }
}
