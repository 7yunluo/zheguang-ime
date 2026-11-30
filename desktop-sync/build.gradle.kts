// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

plugins {
    kotlin("jvm")
    application
}

kotlin {
    jvmToolchain(21)
}

application {
    applicationName = "zheguang-sync"
    mainClass.set("dev.yunluo.zheguang.desktop.MainKt")
}

dependencies {
    implementation(project(":core"))
    testImplementation(kotlin("test"))
}
