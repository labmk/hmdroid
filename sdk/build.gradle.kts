plugins { kotlin("jvm"); `java-library` }
kotlin { jvmToolchain(17) }
dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    testImplementation("org.junit.jupiter:junit-jupiter:5.12.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
tasks.processResources {
    from(rootProject.file("contract/2.30")) { include("hm-app.schema.json", "hm-views.schema.json") }
}
tasks.test {
    useJUnitPlatform()
    outputs.upToDateWhen { false } // Each check proves a fresh pinned mock actually ran.
    systemProperty("hmdroid.root", rootProject.projectDir.absolutePath)
    testLogging { events("failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.SHORT }
}
