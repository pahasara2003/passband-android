plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.example.bandscope"
    compileSdk = 36
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "com.example.bandscope"
        minSdk = 29
        targetSdk = 36
        versionCode = 2
        versionName = "1.1"
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild { ndkBuild { arguments += "APP_STL=c++_static" } }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug") // sideloading only, not for the Play Store
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    externalNativeBuild {
        ndkBuild { path = file("src/main/cpp/Android.mk") }
    }
    packaging {
        jniLibs.useLegacyPackaging = true // the decoder finds its plugins as files
    }
    buildFeatures {
        compose = true
    }
}

// The orbit core is Rust; needs cargo-ndk and the aarch64-linux-android target
val orbitCore by tasks.registering(Exec::class) {
    val home = System.getProperty("user.home")
    val ndk = androidComponents.sdkComponents.ndkDirectory
    doFirst { environment("ANDROID_NDK_HOME", ndk.get().asFile.path) }
    workingDir = rootProject.file("core")
    environment("RUSTFLAGS", "--remap-path-prefix=$home=~") // no home folder names in the app
    commandLine("cargo", "ndk", "-t", "arm64-v8a", "-o", file("src/main/jniLibs"), "build", "--release", "--locked")
}
tasks.named("preBuild") { dependsOn(orbitCore) }

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    testImplementation(libs.junit)
}
