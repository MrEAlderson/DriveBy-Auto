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

    // Encrypted differently on every build, so identical code would yield different APKs.
    dependenciesInfo { includeInApk = false }
    // Built with every build of :app: keep it quick.
    lint { checkReleaseBuilds = false }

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

/** Offers this module's release APK to :app, which bundles it as an asset. */
val bundledApk = configurations.create("bundledApk") {
    isCanBeConsumed = true
    isCanBeResolved = false
}

/**
 * Android Studio's Run injects `testOnly="true"` into every module it builds, which the installer
 * on the device then refuses. This APK is installed on the device, so the flag must not be set.
 */
abstract class ClearTestOnly : DefaultTask() {
    @get:InputFile
    abstract val input: RegularFileProperty

    @get:OutputFile
    abstract val output: RegularFileProperty

    @TaskAction
    fun run() {
        val manifest = input.get().asFile.readText()
        output.get().asFile.writeText(manifest.replace(Regex("""\s+android:testOnly="[^"]*""""), ""))
    }
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        val clear = tasks.register<ClearTestOnly>("clearTestOnly")
        variant.artifacts.use(clear)
            .wiredWithFiles(ClearTestOnly::input, ClearTestOnly::output)
            .toTransform(com.android.build.api.artifact.SingleArtifact.MERGED_MANIFEST)
        bundledApk.outgoing.artifact(variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.APK))
    }
}
