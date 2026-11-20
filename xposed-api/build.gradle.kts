// Compile-only stubs of the legacy Xposed API (not packaged into the APK;
// the real classes are provided by LSPosed at runtime).
plugins { id("com.android.library") }
android {
    namespace = "de.robv.android.xposed.stub"
    compileSdk = 34
    defaultConfig { minSdk = 28 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
