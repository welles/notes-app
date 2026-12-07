plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
}

// The Linux desktop platform shared by the desktop apps (Stickies, Aufgaben): directories, keyring, single instance,
// main window. JVM only; every app passes its own DesktopAppSpec so the apps never share data.
kotlin {
    jvmToolchain(21)
    jvm("desktop")
    compilerOptions {
        freeCompilerArgs.addAll("-opt-in=kotlin.uuid.ExperimentalUuidApi", "-opt-in=kotlin.time.ExperimentalTime")
    }
    sourceSets {
        getByName("desktopMain").dependencies {
            api(projects.core.ui)
            implementation(libs.cmp.runtime)
            implementation(libs.cmp.foundation)
            implementation(libs.cmp.ui)
            implementation(libs.cmp.material3)
            implementation(libs.cmp.icons.extended)
            implementation(libs.kotlinx.coroutines.swing)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.koin.core)
            // Tray icon as StatusNotifierItem (Cinnamon via xapp, KDE Plasma); pure Java, no native code.
            implementation(libs.dbus.java.core)
            implementation(libs.dbus.java.transport)
        }
        getByName("desktopTest").dependencies {
            implementation(kotlin("test"))
        }
    }
}
