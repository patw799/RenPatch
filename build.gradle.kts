plugins {
  id("com.android.application")
  id("org.jetbrains.kotlin.android")
}

android {
  namespace = "app.renpatch"
  compileSdk = 34
  defaultConfig {
    applicationId = "app.renpatch"
    minSdk = 26
    targetSdk = 34
    versionCode = 1
    versionName = "0.1"
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  kotlinOptions {
    jvmTarget = "17"
  }
}

dependencies {
  implementation("com.android.tools.build:apksig:8.5.2")
}
