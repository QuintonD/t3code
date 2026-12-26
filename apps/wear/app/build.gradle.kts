plugins {
  id("com.android.application")
  id("org.jetbrains.kotlin.android")
  id("org.jetbrains.kotlin.plugin.compose")
}

android {
  namespace = "io.github.quintond.wristline"
  compileSdk = 36
  defaultConfig {
    applicationId = "io.github.quintond.wristline"
    minSdk = 30
    targetSdk = 36
    versionCode = 16
    versionName = "0.1"
  }
  buildTypes {
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
      // Unpublished: the local debug key makes the fast build installable.
      signingConfig = signingConfigs.getByName("debug")
    }
  }
  testOptions.unitTests {
    isIncludeAndroidResources = true
    // The tests are over before the slower, optimising compiler pays off.
    all { it.jvmArgs("-XX:TieredStopAtLevel=1", "-XX:+UseSerialGC") }
  }
}

kotlin { jvmToolchain(21) }

dependencies {
  implementation("androidx.activity:activity-compose:1.11.0")
  // 1.7 needs compileSdk 37.
  implementation("androidx.wear.compose:compose-material3:1.6.2")
  implementation("androidx.wear.protolayout:protolayout-material3:1.4.2")
  implementation("androidx.wear.tiles:tiles:1.6.2")
  implementation("androidx.wear:wear-ongoing:1.1.1")
  implementation("androidx.wear.watchface:watchface-complications-data-source:1.3.0")
  implementation("com.squareup.okhttp3:okhttp:4.12.0")
  testImplementation("androidx.compose.ui:ui-test-junit4:1.9.0")
  testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
  testImplementation("junit:junit:4.13.2")
  testImplementation("org.robolectric:robolectric:4.16.1")
}
