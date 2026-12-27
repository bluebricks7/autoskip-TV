import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  id("com.android.application")
  id("org.jetbrains.kotlin.android")
}

android {
  namespace = "io.github.bluebricks7.autoskip"
  compileSdk = 36

  defaultConfig {
    applicationId = "io.github.bluebricks7.autoskip"
    minSdk = 29
    targetSdk = 36
    versionCode = 5
    versionName = "0.5.0"
  }

  signingConfigs {
    // A shared debug key, so a newer build installs over an older one. It isn't secret:
    // only install APKs you built yourself or got from this repository.
    getByName("debug") {
      storeFile = rootProject.file("keystore/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
    // The private release key. It is never in this repository: the Release workflow supplies it
    // from GitHub secrets. Without it, release builds come out unsigned.
    System.getenv("RELEASE_KEYSTORE_FILE")?.let { path ->
      create("release") {
        storeFile = file(path)
        storePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")
        keyAlias = "autoskip-tv"
        keyPassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")
      }
    }
  }

  buildTypes { release { signingConfig = signingConfigs.findByName("release") } }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
}

kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_17 } }

dependencies {
  implementation("com.squareup.okhttp3:okhttp:4.12.0")

  testImplementation("junit:junit:4.13.2")
  testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
  testImplementation("org.json:json:20240303") // Android's own org.json is only a stub in unit tests
}
