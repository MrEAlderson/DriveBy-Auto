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
        versionCode = providers.gradleProperty("testauto.versionCode").get().toInt()
        versionName = providers.gradleProperty("testauto.versionName").get()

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
    implementation(libs.androidx.activity)
    implementation(libs.androidx.lifecycle.common)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.media)
    implementation(libs.androidx.car.app)
    implementation(libs.zxing.core)
    implementation(libs.androidx.palette)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)
}

/**
 * APKs that ship inside this app as assets: the :carstub template for "Install as app" (see
 * CarAppPackages) and the :aahook module (see SpoofModule). Building or releasing :app builds both.
 */
val bundledModules = listOf("aahook", "carstub")

abstract class CopyBundledApks : DefaultTask() {
    /** One APK output directory per entry of [names], in the same order. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val apkDirs: ListProperty<Directory>

    @get:Input
    abstract val names: ListProperty<String>

    @get:OutputDirectory
    abstract val outDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val out = outDir.get().asFile.apply { deleteRecursively(); mkdirs() }
        names.get().zip(apkDirs.get()).forEach { (name, dir) ->
            val apk = dir.asFile.listFiles { f -> f.extension == "apk" }!!.single()
            apk.copyTo(File(out, "$name.apk"))
        }
    }
}

val bundledApkDirs = bundledModules.map { name ->
    val config = configurations.create("${name}Apk") {
        isCanBeConsumed = false
        isCanBeResolved = true
    }
    dependencies.add(config.name, dependencies.project(mapOf("path" to ":$name", "configuration" to "bundledApk")))
    layout.dir(config.elements.map { it.single().asFile })
}

val copyBundledApks = tasks.register<CopyBundledApks>("copyBundledApks") {
    names.set(bundledModules)
    bundledApkDirs.forEach { apkDirs.add(it) }
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(copyBundledApks, CopyBundledApks::outDir)
    }
}
