// Låtsasappar för test i emulator: samma paketnamn och notiser som Samsungs skärminspelare och klocka. Ingår inte i dappri.
plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "prov"; compileSdk = 35
    defaultConfig { minSdk = 31; targetSdk = 35; versionCode = 1; versionName = "1" }
    flavorDimensions += "app"
    productFlavors {
        create("inspelare") { dimension = "app"; applicationId = "com.samsung.android.app.smartcapture" }
        create("klocka") { dimension = "app"; applicationId = "com.sec.android.app.clockpackage" }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
