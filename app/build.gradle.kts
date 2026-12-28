plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
val artifactVersion = rootProject.file("VERSION").readText().trim()
val versionParts = artifactVersion.split('.').map(String::toInt)
val releaseStore = providers.environmentVariable("HMDROID_SIGNING_STORE").orNull
val releasePassword = providers.environmentVariable("HMDROID_SIGNING_PASSWORD").orNull
val releaseSigningAvailable = !releaseStore.isNullOrBlank() && !releasePassword.isNullOrBlank()
android {
    namespace = "com.arzumani.hmdroid"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "com.arzumani.hmdroid"
        minSdk = 37
        targetSdk = 37
        versionCode = versionParts[0] * 1000 + versionParts[1] * 10 + versionParts[2]
        versionName = artifactVersion
    }
    buildFeatures { compose = true; buildConfig = true }
    bundle { language { enableSplit = false } } // Household locale can differ from device locale.
    signingConfigs {
        if (releaseSigningAvailable) create("distribution") {
            storeFile = file(requireNotNull(releaseStore))
            storePassword = releasePassword
            keyAlias = "hmdroid"
            keyPassword = releasePassword
        }
    }
    buildTypes {
        getByName("release") {
            isDebuggable = false
            if (releaseSigningAvailable) signingConfig = signingConfigs.getByName("distribution")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint { abortOnError = true; warningsAsErrors = true }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    doFirst {
        check(releaseSigningAvailable) { "Release signing is required; use scripts/package-release." }
    }
}
dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation(project(":sdk"))
    implementation("com.caverock:androidsvg-aar:1.4")
    implementation("androidx.work:work-runtime:2.12.0")
    implementation("androidx.core:core:1.20.0")
    implementation("androidx.glance:glance-appwidget:1.2.0")
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    implementation("androidx.webkit:webkit:1.18.0")
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("com.google.android.gms:play-services-mlkit-document-scanner:16.0.0")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui")
}
