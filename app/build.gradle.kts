import java.io.ByteArrayOutputStream
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
}

/*
 * The model that tells which of the chosen languages is spoken (VoiceInput's LanguageId):
 * SpeechBrain's VoxLingua107 ECAPA-TDNN (Apache-2.0), as converted to ONNX for Kesha Voice Kit.
 * Too large for git, so downloaded once by the build (pinned to one revision) and kept, ignored by
 * git. Delete model-cache to download it again.
 *
 * It comes as a graph and its weights apart (ONNX "external data"), which ONNX Runtime can't
 * read from inside an APK; so the weights are put into the graph here: one file, in the assets.
 */
val modelRevision = "3b2760ebce584c5f2af0872e8b8b1e39b612bd91"
val modelCache = file("model-cache")
val modelAssets = file("model-assets")
val modelGraph = File(modelCache, "lang-id-ecapa.onnx")
val modelData = File(modelCache, "lang-id-ecapa.onnx.data")
val languageModel = File(modelAssets, "voice/lang-id.onnx")
for (target in listOf(modelGraph, modelData)) {
    if (target.isFile) continue
    val url = "https://huggingface.co/aoiandroid/SpeechBrain-coreml/resolve/$modelRevision/${target.name}"
    logger.lifecycle("Downloading $url")
    target.parentFile.mkdirs()
    // Into a part file first: a download cut short is not taken for the whole file next time.
    val part = File(target.path + ".part")
    uri(url).toURL().openStream().use { input -> part.outputStream().use { output -> input.copyTo(output) } }
    check(part.renameTo(target)) { "Could not move $part to $target" }
}
if (!languageModel.isFile || languageModel.lastModified() < modelData.lastModified()) {
    languageModel.parentFile.mkdirs()
    languageModel.writeBytes(OnnxEmbed.embed(modelGraph.readBytes(), modelData.readBytes()))
    logger.lifecycle("Wrote $languageModel")
}

/*
 * The model that tells speech from noise (VoiceInput's VoiceActivity): Silero VAD (MIT), 2 MB.
 * Downloaded once like the one above, from a pinned release, and checked against its SHA-256.
 */
val vadVersion = "v6.3"
val vadSha256 = "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31"
// The version is in the name: a new one is not taken for the one kept.
val vadSource = File(modelCache, "silero_vad-$vadVersion.onnx")
val vadModel = File(modelAssets, "voice/vad.onnx")
fun sha256(file: File) = MessageDigest.getInstance("SHA-256")
    .digest(file.readBytes()).joinToString("") { "%02x".format(it) }
if (!vadSource.isFile) {
    val url = "https://raw.githubusercontent.com/snakers4/silero-vad/$vadVersion/src/silero_vad/data/silero_vad.onnx"
    logger.lifecycle("Downloading $url")
    vadSource.parentFile.mkdirs()
    val part = File(vadSource.path + ".part")
    uri(url).toURL().openStream().use { input -> part.outputStream().use { output -> input.copyTo(output) } }
    check(sha256(part) == vadSha256) { "Unexpected checksum for the voice activity model" }
    check(part.renameTo(vadSource)) { "Could not move $part to $vadSource" }
}
if (!vadModel.isFile || vadModel.length() != vadSource.length()) {
    vadModel.parentFile.mkdirs()
    vadSource.copyTo(vadModel, overwrite = true)
    logger.lifecycle("Wrote $vadModel")
}

/**
 * Puts an ONNX model's external weights into it. ONNX is protobuf; just enough of it is read:
 * ModelProto.graph (7) -> GraphProto.initializer (5) -> TensorProto, whose external_data (13)
 * and data_location (14) give way to raw_data (9), the bytes they pointed to.
 */
object OnnxEmbed {
    private class Field(val number: Int, val raw: ByteArray, val payload: ByteArray?)

    fun embed(model: ByteArray, data: ByteArray): ByteArray = rewrite(model) { field ->
        if (field.number == 7) graph(field.payload!!, data) else null
    }

    private fun graph(graph: ByteArray, data: ByteArray) = rewrite(graph) { field ->
        if (field.number == 5) tensor(field.payload!!, data) else null
    }

    private fun tensor(tensor: ByteArray, data: ByteArray): ByteArray {
        val fields = fields(tensor)
        val external = fields.filter { it.number == 13 }.associate { entry ->
            val kv = fields(entry.payload!!)
            String(kv.first { it.number == 1 }.payload!!) to String(kv.first { it.number == 2 }.payload!!)
        }
        if (external.isEmpty()) return tensor
        val offset = external["offset"]?.toInt() ?: 0
        val length = external["length"]?.toInt() ?: (data.size - offset)
        val out = ByteArrayOutputStream()
        for (f in fields) if (f.number != 13 && f.number != 14 && f.number != 9) out.write(f.raw)
        writeLen(out, 9, data.copyOfRange(offset, offset + length))
        return out.toByteArray()
    }

    /** [message] with each field [change] gives new contents for rewritten, the rest as it was. */
    private fun rewrite(message: ByteArray, change: (Field) -> ByteArray?): ByteArray {
        val out = ByteArrayOutputStream(message.size)
        for (f in fields(message)) {
            val new = if (f.payload != null) change(f) else null
            if (new != null) writeLen(out, f.number, new) else out.write(f.raw)
        }
        return out.toByteArray()
    }

    private fun fields(b: ByteArray): List<Field> {
        val list = ArrayList<Field>()
        val at = intArrayOf(0)
        while (at[0] < b.size) {
            val start = at[0]
            val tag = varint(b, at)
            var payload: ByteArray? = null
            when ((tag and 7).toInt()) {
                0 -> varint(b, at)
                1 -> at[0] += 8
                5 -> at[0] += 4
                2 -> {
                    val length = varint(b, at).toInt()
                    payload = b.copyOfRange(at[0], at[0] + length)
                    at[0] += length
                }
                else -> error("Unexpected protobuf wire type in the ONNX model")
            }
            list += Field((tag ushr 3).toInt(), b.copyOfRange(start, at[0]), payload)
        }
        return list
    }

    private fun varint(b: ByteArray, at: IntArray): Long {
        var result = 0L
        var shift = 0
        while (true) {
            val x = b[at[0]++].toInt() and 0xFF
            result = result or ((x and 0x7F).toLong() shl shift)
            if (x < 0x80) return result
            shift += 7
        }
    }

    private fun writeVarint(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    private fun writeLen(out: ByteArrayOutputStream, number: Int, payload: ByteArray) {
        writeVarint(out, (number.toLong() shl 3) or 2)
        writeVarint(out, payload.size.toLong())
        out.write(payload)
    }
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
    // The model for telling the spoken language (made above; assets/voice in the APK): read in
    // place, so stored uncompressed.
    sourceSets["main"].assets.srcDir(modelAssets)
    androidResources {
        noCompress += "onnx"
    }
    // ONNX Runtime's native library for ARM only, which head units and phones are: the x86 builds
    // would add some 30 MB. On an x86 emulator voice input listens in one language (see LanguageId).
    packaging {
        jniLibs {
            // -Ptestauto.x86=true keeps them, to run on an x86 emulator.
            if (providers.gradleProperty("testauto.x86").orNull != "true") {
                excludes += setOf("lib/x86/**", "lib/x86_64/**")
            }
        }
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
    implementation(libs.onnxruntime.android)
    implementation(libs.grpc.binder)
    implementation(libs.grpc.stub)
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
