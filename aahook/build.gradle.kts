plugins {
    alias(libs.plugins.android.application)
}

/**
 * Standalone Xposed/Vector(LSPosed) module. It is its own APK, enabled in Vector and scoped to
 * the media apps. It makes those apps see our media browser client as Android Auto (gearhead),
 * so they expose their full browsable library exactly as they do to a real car.
 *
 * :app bundles the release APK and installs it on the device, so it never has to be built, signed or
 * installed by hand. The app compares it byte by byte with the installed one (SpoofModule), hence
 * nothing that changes without a code change (like the git revision) may end up in it.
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
        versionCode = providers.gradleProperty("testauto.versionCode").get().toInt()
        versionName = providers.gradleProperty("testauto.versionName").get()
    }

    // Encrypted differently on every build, so identical code would yield different APKs.
    dependenciesInfo { includeInApk = false }
    // Built with every build of :app: keep it quick.
    lint { checkReleaseBuilds = false }

    buildTypes {
        release {
            optimization { enable = false }
            // Signed with the debug key, unless a signed build of :app injects its release key.
            signingConfig = signingConfigs.getByName("debug")
            vcsInfo { include = false }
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

// Pure Java: keep the Kotlin runtime (added to every module by default) out of the module.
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
