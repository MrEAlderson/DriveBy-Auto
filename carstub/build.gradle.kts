plugins {
    alias(libs.plugins.android.application)
}

/**
 * Template for the stand-alone car apps TestAuto installs ("Install as app"). It is never
 * installed as is: TestAuto rewrites its package name, label, icon and target on the device,
 * signs the copy and installs it next to the original app. No dependencies, so it stays tiny.
 */
android {
    namespace = "de.marcely.carstub"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "de.marcely.carstub"
        minSdk = 28
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            optimization { enable = false }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

// Pure Java: keep the Kotlin runtime (added to every module by default) out of the template.
configurations.matching { it.name.endsWith("RuntimeClasspath") || it.name.endsWith("CompileClasspath") }.configureEach {
    exclude(group = "org.jetbrains.kotlin")
}
