rootProject.name = "notes-clients"
enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

pluginManagement {
    includeBuild("build-logic")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

include(
    ":core:model",
    ":core:data",
    ":core:sync",
    ":core:ui",
    ":core:desktop",
    ":feature:stickies",
    ":feature:tasks",
    ":app",
    ":desktopApp",
    ":tasksDesktopApp",
)
// The Nix packages build the desktop apps only (no Android SDK; the shopping list has no desktop app): -Pnotes.desktopOnly=true
if (providers.gradleProperty("notes.desktopOnly").orNull != "true") include(":core:android", ":androidApp", ":feature:shopping", ":shoppingApp", ":tasksApp", ":feature:ideas", ":ideasApp", ":feature:checklists", ":checklistsApp")
