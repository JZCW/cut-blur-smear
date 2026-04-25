import java.util.Properties
import java.io.FileInputStream
import java.io.FileOutputStream

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

// 版本号管理
val versionPropsFile = rootProject.file("version.properties")
// 在配置阶段读取当前版本（用于 android.defaultConfig）
val versionCodeFromFile: Int = Properties().apply {
  FileInputStream(versionPropsFile).use { load(it) }
}.getProperty("VERSION_CODE").toInt()

tasks.register("incrementVersionCode") {
  doLast {
    val props = Properties().apply {
      FileInputStream(versionPropsFile).use { load(it) }
    }
    val newCode = props.getProperty("VERSION_CODE").toInt() + 1
    props.setProperty("VERSION_CODE", newCode.toString())
    FileOutputStream(versionPropsFile).use { props.store(it, null) }
    println("Bumped VERSION_CODE -> $newCode")
  }
}

// 依赖 preBuild
tasks.named("preBuild") {
    dependsOn("incrementVersionCode")
}

// 配置签名
val keystorePropertiesFile = rootProject.file("key/keystore.properties")
val keystoreProperties = Properties()
keystoreProperties.load(FileInputStream(keystorePropertiesFile))

android {
    namespace = "com.upo.cbs"
    compileSdk {
        version = release(36)
    }

    defaultConfig {
        applicationId = "com.upo.cbs"
        minSdk = 34
        targetSdk = 36
        versionCode = versionCodeFromFile
        versionName = "0.8.${versionCodeFromFile}"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("config") {
            keyAlias = keystoreProperties["keyAlias"] as String
            keyPassword = keystoreProperties["keyPassword"] as String
            storeFile = file(keystoreProperties["storeFile"] as String)
            storePassword = keystoreProperties["storePassword"] as String
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("config")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("config")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
    buildFeatures {
        viewBinding = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.documentfile)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}