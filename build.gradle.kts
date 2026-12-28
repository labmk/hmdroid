plugins {
    base
    id("com.android.application") version "9.2.1" apply false
    kotlin("jvm") version "2.3.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.21" apply false
}
tasks.named("check") { dependsOn(":sdk:check", ":app:check") }
