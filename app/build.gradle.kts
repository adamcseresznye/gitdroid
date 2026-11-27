plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.gitdroid"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.gitdroid"
        // shortcut: only tested on Android 13; lower after testing older versions.
        minSdk = 33
        targetSdk = 34
        versionCode = 1
        versionName = "0.1"
    }
    buildTypes {
        // shortcut: debug-key signature for personal sideloading; needs a real key before any release.
        release { signingConfig = signingConfigs.getByName("debug") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint { checkReleaseBuilds = false }
    packaging { resources.excludes += listOf("OSGI-INF/**", "about.html", "plugin.properties", "META-INF/**") }
}

dependencies {
    implementation("org.eclipse.jgit:org.eclipse.jgit:6.10.1.202505221210-r")
}
