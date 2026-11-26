plugins {
    alias(libs.plugins.android.application)
}

/**
 * Standalone Xposed/Vector(LSPosed) module. It is its own APK, enabled in Vector and scoped to
 * the media apps. It makes those apps see our media browser client as Android Auto (gearhead),
 * so they expose their full browsable library exactly as they do to a real car.
 *
 * It shares no code with :app — the hook is pure platform/Xposed API — so nothing is duplicated.
 */
android {
    namespace = "de.marcely.aahook"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "de.marcely.aahook"
        minSdk = 28
        targetSdk = 37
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

dependencies {
    // Provided by the Xposed framework at runtime; never packaged into the APK.
    compileOnly(libs.xposed.api)
}
