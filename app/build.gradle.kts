plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "de.marcely.testauto"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "de.marcely.testauto"
        minSdk = 28
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.media)
    implementation(libs.androidx.car.app)
    implementation(libs.zxing.core)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}
/** Bundles the :carstub template APK as an asset, for "Install as app" (see CarAppPackages). */
abstract class CopyCarStub : DefaultTask() {
    @get:InputFile
    abstract val stub: RegularFileProperty

    @get:OutputDirectory
    abstract val outDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val dir = outDir.get().asFile.apply { mkdirs() }
        stub.get().asFile.copyTo(File(dir, "carstub.apk"), overwrite = true)
    }
}

val copyCarStub = tasks.register<CopyCarStub>("copyCarStub") {
    dependsOn(":carstub:assembleRelease")
    stub.set(rootProject.layout.projectDirectory.file("carstub/build/outputs/apk/release/carstub-release-unsigned.apk"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(copyCarStub, CopyCarStub::outDir)
    }
}
