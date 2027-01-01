import java.io.ByteArrayOutputStream
import java.net.URI
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
}

/**
 * Which processors the APK is for: "arm" (head units and phones), "x86" (emulators) or "all". Only
 * ONNX Runtime's native library makes the difference, but it takes 60 to 90 MB for each.
 * -Ptestauto.abi=all runs on anything. The release workflow publishes one APK for ARM and one for x86.
 */
val abi = providers.gradleProperty("testauto.abi").getOrElse("arm")
val excludedAbis = when (abi) {
    "arm" -> listOf("x86", "x86_64")
    "x86" -> listOf("armeabi-v7a", "arm64-v8a")
    "all" -> emptyList()
    else -> error("testauto.abi must be arm, x86 or all, not $abi")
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
        versionCode = rootProject.extra["appVersionCode"] as Int
        versionName = rootProject.extra["appVersionName"] as String

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
            // The key of keystore.properties, where there is one (see the root build file).
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    // A text that isn't translated yet is shown in English, which is no reason to fail a release.
    lint { warning += "MissingTranslation" }
    // The voice models (see VoiceModels below; assets/voice in the APK): the one for telling the
    // spoken language is read in place, so stored uncompressed.
    androidResources {
        noCompress += "onnx"
    }
    // Without the library for its processor, voice input listens in one language (see LanguageId).
    packaging {
        jniLibs {
            excludes += excludedAbis.map { "lib/$it/**" }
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
    testImplementation(libs.json)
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

/**
 * The models voice input runs on the phone, as assets:
 *
 * - The one that tells which of the chosen languages is spoken (VoiceInput's LanguageId):
 *   SpeechBrain's VoxLingua107 ECAPA-TDNN (Apache-2.0), as converted to ONNX for Kesha Voice Kit. It
 *   comes as a graph and its weights apart (ONNX "external data"), which ONNX Runtime can't read
 *   from inside an APK; so the weights are put into the graph here.
 * - The one that tells speech from noise (VoiceInput's VoiceActivity): Silero VAD (MIT), 2 MB.
 *
 * Too large for git, so downloaded once and kept in model-cache, ignored by git. Each is of a pinned
 * revision and checked against its SHA-256, also when it is there already.
 */
abstract class VoiceModels : DefaultTask() {
    /** Where each file is downloaded from, by its name in [cache]. */
    @get:Input
    abstract val urls: MapProperty<String, String>

    /** The SHA-256 of each. */
    @get:Input
    abstract val checksums: MapProperty<String, String>

    /** Outside the build folder, so that a clean build doesn't download them again. */
    @get:Internal
    abstract val cache: DirectoryProperty

    @get:OutputDirectory
    abstract val outDir: DirectoryProperty

    @TaskAction
    fun make() {
        val voice = File(outDir.get().asFile, "voice").apply { mkdirs() }
        File(voice, "lang-id.onnx").writeBytes(OnnxEmbed.embed(
            fetch(LANGUAGE_GRAPH).readBytes(), fetch(LANGUAGE_WEIGHTS).readBytes()))
        fetch(VAD).copyTo(File(voice, "vad.onnx"), overwrite = true)
    }

    private fun fetch(name: String): File {
        val file = File(cache.get().asFile, name)
        val checksum = checksums.get().getValue(name)
        if (file.isFile && sha256(file) == checksum) return file
        val url = urls.get().getValue(name)
        logger.lifecycle("Downloading $url")
        file.parentFile.mkdirs()
        // Into a part file first: a download cut short is not taken for the whole file next time.
        val part = File(file.path + ".part")
        val connection = URI(url).toURL().openConnection().apply {
            connectTimeout = 30_000
            readTimeout = 60_000
        }
        connection.getInputStream().use { input -> part.outputStream().use { output -> input.copyTo(output) } }
        check(sha256(part) == checksum) { "Unexpected checksum for $name" }
        part.copyTo(file, overwrite = true)
        part.delete()
        return file
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val LANGUAGE_GRAPH = "lang-id-ecapa.onnx"
        const val LANGUAGE_WEIGHTS = "lang-id-ecapa.onnx.data"
        // The version is in the name: a new one is not taken for the one kept.
        const val VAD = "silero_vad-v6.3.onnx"
    }
}

val voiceModels = tasks.register<VoiceModels>("voiceModels") {
    val language = "https://huggingface.co/aoiandroid/SpeechBrain-coreml/resolve/3b2760ebce584c5f2af0872e8b8b1e39b612bd91"
    urls.set(mapOf(
        VoiceModels.LANGUAGE_GRAPH to "$language/${VoiceModels.LANGUAGE_GRAPH}",
        VoiceModels.LANGUAGE_WEIGHTS to "$language/${VoiceModels.LANGUAGE_WEIGHTS}",
        VoiceModels.VAD to "https://raw.githubusercontent.com/snakers4/silero-vad/v6.3/src/silero_vad/data/silero_vad.onnx",
    ))
    checksums.set(mapOf(
        VoiceModels.LANGUAGE_GRAPH to "4af3b6a5b4165f78715fe363ed6b7650d5f77ed0a6e2966c500eadc46252a288",
        VoiceModels.LANGUAGE_WEIGHTS to "78fefd776536f4a686bcf705dedb8e9a497b924a2107a949b42a24b2b90174a2",
        VoiceModels.VAD to "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31",
    ))
    cache.set(layout.projectDirectory.dir("model-cache"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(voiceModels, VoiceModels::outDir)
    }
}
