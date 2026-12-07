import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
}

// The desktop app "Aufgaben": its own directories, database, keyring entry and socket; shares the desktop platform
// (core/desktop) with Stickies and the screens and database with the Android app (feature/tasks).
kotlin {
    jvmToolchain(21)
    jvm()
    sourceSets {
        jvmMain.dependencies {
            implementation(projects.core.desktop)
            implementation(projects.feature.tasks)
            implementation(compose.desktop.currentOs)
            implementation(libs.kotlinx.coroutines.swing)
            implementation(libs.koin.core)
            implementation(libs.cmp.runtime)
            implementation(libs.cmp.ui)
        }
        jvmTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

compose.desktop {
    application {
        mainClass = "dev.welles.notes.tasks.desktop.MainKt"
        jvmArgs += listOf("--add-opens", "java.desktop/sun.awt.X11=ALL-UNNAMED", "-Dnotes.version=" + providers.gradleProperty("notes.versionName").orElse("dev").get())
        nativeDistributions {
            targetFormats(TargetFormat.AppImage)
            packageName = "notes-tasks"
            // jpackage wants MAJOR.MINOR.PATCH with MAJOR > 0; the real version is the commit (notes.version)
            packageVersion = "1.0.0"
        }
    }
}

// All runtime jars in one directory – used by the Nix package (nix/tasks-desktop.nix), which wraps them with the system JDK.
tasks.register<Sync>("nixDistribution") {
    from(tasks.named("jvmJar"))
    from(configurations.named("jvmRuntimeClasspath"))
    into(layout.buildDirectory.dir("nix/lib"))
    // Different artifacts can share a file name (androidx vs. org.jetbrains.androidx) – prefix with the Maven group.
    eachFile {
        val path = file.absolutePath
        val marker = "/files-2.1/"
        val i = path.indexOf(marker)
        if (i >= 0) name = path.substring(i + marker.length).substringBefore('/') + "__" + name
    }
}
