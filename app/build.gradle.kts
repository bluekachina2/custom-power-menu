plugins { id("com.android.application") }
android {
    namespace = "com.custom.powermenu"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.custom.powermenu"
        minSdk = 28
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            // debug key so the release APK is directly installable
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
dependencies { compileOnly(project(":xposed-api")) }
