import java.util.Properties

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
}

val keystoreProps = Properties().apply {
  val f = rootProject.file("keystore.properties")
  if (f.exists()) f.inputStream().use { load(it) }
}

fun resolveKeystoreFile() =
  (System.getenv("DESKPAD_STORE_FILE") ?: keystoreProps.getProperty("storeFile"))
    ?.let { rootProject.file(it) }
    ?: rootProject.file("deskpad-release.jks")

android {
  namespace = "me.kelstar.deskpad"
  compileSdk = 36

  defaultConfig {
    applicationId = "me.kelstar.deskpad"
    minSdk = 31
    targetSdk = 36
    versionCode = 3
    versionName = "1.0.2"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  signingConfigs {
    create("release") {
      val ksFile = resolveKeystoreFile()
      if (ksFile.exists()) {
        storeFile = ksFile
        storePassword = System.getenv("DESKPAD_STORE_PASSWORD")
          ?: keystoreProps.getProperty("storePassword")
          ?: "deskpad-release"
        keyAlias = System.getenv("DESKPAD_KEY_ALIAS")
          ?: keystoreProps.getProperty("keyAlias")
          ?: "deskpad"
        keyPassword = System.getenv("DESKPAD_KEY_PASSWORD")
          ?: keystoreProps.getProperty("keyPassword")
          ?: "deskpad-release"
      }
    }
  }

  buildTypes {
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      val ksFile = resolveKeystoreFile()
      signingConfig = if (ksFile.exists()) {
        signingConfigs.getByName("release")
      } else {
        signingConfigs.getByName("debug")
      }
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }

  buildFeatures {
    compose = true
    buildConfig = true
    shaders = false
  }

  packaging {
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
      excludes += "/META-INF/versions/**"
      excludes += "META-INF/BCKEY.*"
    }
  }
}

dependencies {
  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)
  androidTestImplementation(composeBom)

  // Core Android dependencies
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.activity.compose)
  implementation(libs.kotlinx.coroutines.android)

  // Arch Components
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)

  // Compose
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.material.icons)

  // Built-in Wireless Debugging ADB client (no PC / no extra apps needed)
  implementation(libs.libadb.android)
  implementation(libs.conscrypt.android)
  implementation(libs.bouncycastle.bcprov)
  implementation(libs.bouncycastle.bcpkix)

  // Tooling
  debugImplementation(libs.androidx.compose.ui.tooling)

  // Local tests
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)

  // Instrumented tests
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  androidTestImplementation(libs.androidx.test.core)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.test.espresso.core)
}
