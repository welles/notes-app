plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

// The to-do app "Aufgaben": its own APK, database, contexts (tasks.context) and update channel; shares the core with Stickies.
android {
    namespace = "dev.welles.notes.tasks"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "dev.welles.notes.tasks"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        // Set by CI for every commit on main, like the Stickies app.
        versionCode = providers.gradleProperty("notes.versionCode").orElse("1").get().toInt()
        versionName = providers.gradleProperty("notes.versionName").orElse("dev").get()
    }

    // Release signing from environment (CI secrets), the same key as Stickies.
    val keystoreFile = providers.environmentVariable("NOTES_KEYSTORE_FILE").orNull
    signingConfigs {
        if (keystoreFile != null) create("release") {
            storeFile = file(keystoreFile)
            storePassword = providers.environmentVariable("NOTES_KEYSTORE_PASSWORD").get()
            keyAlias = providers.environmentVariable("NOTES_KEY_ALIAS").get()
            keyPassword = providers.environmentVariable("NOTES_KEY_PASSWORD").get()
        }
    }

    buildTypes {
        release {
            if (keystoreFile != null) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources.excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/9/OSGI-INF/MANIFEST.MF")
    }
}

kotlin {
    jvmToolchain(21)
}

room {
    // Exported and committed: basis for migration tests from every published schema.
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    implementation(projects.feature.tasks)
    implementation(projects.core.android)
    implementation(libs.room.runtime)
    implementation(libs.sqlite.bundled)
    implementation(libs.androidx.activity.compose)
    implementation(libs.koin.android)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.appfunctions)
    implementation(libs.androidx.glance)
    // The widget's configuration screen.
    implementation(libs.cmp.foundation)
    implementation(libs.cmp.material3)
    ksp(libs.room.compiler)
    ksp(libs.androidx.appfunctions.compiler)
}

// Release APK: tasks-<version>.apk
androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        variant.outputs.forEach { output ->
            (output as? com.android.build.api.variant.impl.VariantOutputImpl)?.outputFileName?.set("tasks-${output.versionName.get()}.apk")
        }
    }
}
