plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "simple.cards.app"
    compileSdk = 34
    defaultConfig { applicationId = "simple.cards.app"; minSdk = 28; targetSdk = 34; versionCode = 1; versionName = "1.0" }
    signingConfigs {
        create("release") { storeFile = file("release.jks"); storePassword = "cards-release-key"; keyAlias = "cards"; keyPassword = "cards-release-key" }
    }
    buildTypes { release { signingConfig = signingConfigs.getByName("release"); isMinifyEnabled = false } }
    lint { checkReleaseBuilds = false }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("androidx.activity:activity-ktx:1.9.0")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
}
