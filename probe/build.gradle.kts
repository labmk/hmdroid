plugins { id("com.android.application") }
android {
    namespace = "com.arzumani.hmdroid.probe"
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "com.arzumani.hmdroid.probe"
        minSdk = 37
        targetSdk = 37
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
