// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

pluginManagement {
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

rootProject.name = "zheguang-ime"

include(":core")
include(":desktop-sync")
include(":ime-view")
include(":engine")
include(":engine-rime")
include(":engine-handwriting")
include(":engine-speech")
include(":engine-translate")
include(":app")
include(":settings")
