package de.marcely.testauto.assistant

import com.google.android.gearhead.sdk.assistant.MessagingInfo
import de.marcely.testauto.apps.MediaApp
import de.marcely.testauto.assistant.actions.PhoneActions
import de.marcely.testauto.ui.CarRail
import de.marcely.testauto.voice.CarScreens
import java.util.concurrent.TimeUnit
import de.marcely.testauto.assistant.actions.NotifSyncBridge
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.grpc.CallOptions
import io.grpc.ManagedChannel
import io.grpc.MethodDescriptor.MethodType
import io.grpc.Status
import io.grpc.binder.AndroidComponentAddress
import io.grpc.binder.BinderChannelBuilder
import io.grpc.binder.SecurityPolicy
import io.grpc.stub.ClientCalls
import io.grpc.stub.StreamObserver
import java.util.concurrent.Executors
import kotlin.random.Random

/**
 * The connection to the assistant in the Google app, the way Android Auto makes it (as of Google
 * app 17.x and Android Auto 18.x: gRPC over binder to `CarAssistantService`). The Google app
 * answers the car: its events come back through [CarAssistantCallbacksService].
 *
 * Messages are written and read with [Wire]; the field numbers are those of Android Auto's own.
 */
class GoogleAssistantLink private constructor(
    private val context: Context,
    /** The copy of the Google app talked to ([GoogleApps]). */
    val googleApp: String,
) {

    interface Listener {
        /** The assistant has the car: a session can be started. */
        fun onConnected()
        fun onFailure(what: String, error: Throwable)
    }

    private val executor = Executors.newCachedThreadPool()
    private val main = Handler(Looper.getMainLooper())
    private var channel: ManagedChannel? = null
    private var requests: StreamObserver<ByteArray>? = null
    /** The screen now waiting on the assistant; the latest one. */
    private var listener: Listener? = null

    /** What the Google app knows this app by; the callbacks it makes carry it. */
    private val clientId: Int = Random.nextInt(1, Int.MAX_VALUE)

    private fun open(): ManagedChannel = channel ?: BinderChannelBuilder.forAddress(
        AndroidComponentAddress.forRemoteComponent(googleApp, GoogleApps.CAR_ASSISTANT_SERVICE), context,
    ).securityPolicy(object : SecurityPolicy() {
        // Only the Google app is ever bound: that is what the address names.
        override fun checkAuthorization(uid: Int) = Status.OK
    }).executor(executor).build().also { channel = it }

    private fun unary(
        name: String,
        request: ByteArray,
        conversation: MessagingInfo? = null,
        /** False: a failure is only logged, the link stays (what the call was for is merely missing). */
        essential: Boolean = true,
        onResponse: (Wire.Message) -> Unit,
    ) {
        // A conversation rides along in the call's metadata, as with Android Auto.
        val channel: io.grpc.Channel = if (conversation == null) open() else io.grpc.ClientInterceptors.intercept(
            open(),
            io.grpc.stub.MetadataUtils.newAttachHeadersInterceptor(io.grpc.Metadata().apply {
                put(MessagingInfo.METADATA, conversation)
            }),
        )
        val call = channel.newCall(GrpcBytes.method(SERVICE, name, MethodType.UNARY), CallOptions.DEFAULT)
        ClientCalls.asyncUnaryCall(call, request, object : StreamObserver<ByteArray> {
            override fun onNext(value: ByteArray) {
                val response = runCatching { Wire.parse(value) }.getOrNull() ?: return
                Log.i(TAG, "$name -> $response")
                main.post { onResponse(response) }
            }
            override fun onError(t: Throwable) {
                if (essential) failed(name, t) else Log.w(TAG, "$name failed", t)
            }
            override fun onCompleted() {}
        })
    }

    private fun failed(what: String, error: Throwable) {
        main.post {
            // The next call of the assistant starts over.
            drop()
            listener?.onFailure(what, error)
        }
    }

    /**
     * Tells [listener] once the assistant has this app as its car. Android Auto registers once
     * and keeps that for every session: the Google app refuses a second registration while the
     * first one lasts. Main thread.
     */
    fun connect(listener: Listener) {
        this.listener = listener
        if (requests != null) return listener.onConnected()
        unary("GetAssistantFeatureFlags", ByteArray(0)) { register() }
    }

    /** [listener] is gone and must not be told anything more. */
    fun release(listener: Listener) {
        if (this.listener !== listener) return
        this.listener = null
        starts++
        // The Google app takes one car at a time: a real Android Auto must find it free.
        drop()
    }

    private fun register() {
        if (requests != null) return
        val config = Wire.Writer()
            .int(1, API_VERSION)
            .also { writer -> carApps().forEach { writer.string(2, it) } }
            .string(4, Build.MANUFACTURER)
            .string(5, Build.MODEL)
            .message(6) { // what this host can do, as Android Auto's flags have it
                for (flag in listOf(1, 3, 5, 7, 9, 10, 11)) bool(flag, true)
            }
        val first = Wire.Writer().message(1) { // the registration
            message(1) { bytes(1, config.toByteArray()); int(2, clientId) }
        }.toByteArray()
        val call = open().newCall(GrpcBytes.method(SERVICE, "Connection", MethodType.CLIENT_STREAMING), CallOptions.DEFAULT)
        val stream = ClientCalls.asyncClientStreamingCall(call, object : StreamObserver<ByteArray> {
            override fun onNext(value: ByteArray) {}
            override fun onError(t: Throwable) = failed("Connection", t)
            override fun onCompleted() {
                Log.i(TAG, "connection closed")
                main.post { drop() }
            }
        })
        stream.onNext(first)
        requests = stream
        // Nothing answers a registration: give the assistant a moment to take it.
        main.postDelayed({ listener?.onConnected() }, REGISTER_MS)
    }

    private fun installed(packageName: String): Boolean =
        runCatching { context.packageManager.getApplicationInfo(packageName, 0).enabled }.getOrDefault(false)

    private fun defaultApp(candidates: List<String>): String? = candidates.firstOrNull(::installed)

    /**
     * The map in front of the driver: the one on a car screen, else the standard one. The assistant
     * asks that app what it can do (mute, stop, other routes, ...) and sends it there. Main thread.
     */
    private fun navigationApp(): String? {
        val since = android.os.SystemClock.elapsedRealtime() - SCREEN_COVERED_MS
        val shown = CarScreens.seen(since).sortedByDescending { it.resumedAt }
            .firstNotNullOfOrNull { entry -> entry.screen.shownApp?.takeIf { it.isNav } }
        // A patched or renamed copy of Maps shown here is Maps to the assistant.
        if (shown?.projection == true && installed(MediaApp.MAPS_PACKAGE)) return MediaApp.MAPS_PACKAGE
        return shown?.packageName ?: CarRail.Settings.navigationApp(context)?.takeIf(::installed)
            ?: defaultApp(NAVIGATION_APPS)
    }

    /** The apps the car offers: those with a car screen or a media library of their own. */
    private fun carApps(): List<String> {
        val pm = context.packageManager
        val media = pm.queryIntentServices(Intent("android.media.browse.MediaBrowserService"), 0)
        val car = pm.queryIntentServices(Intent("androidx.car.app.CarAppService"), 0)
        return ((media + car).map { it.serviceInfo.packageName } + (NAVIGATION_APPS + MEDIA_APPS).filter(::installed))
            .distinct()
    }

    /** Lets the registration go (with the goodbye Android Auto says) and the channel with it. */
    private fun drop() {
        val stream = requests
        requests = null
        runCatching {
            stream?.onNext(Wire.Writer().message(2) {}.toByteArray())
            stream?.onCompleted()
        }
        channel?.shutdown()
        channel = null
    }

    /**
     * Starts a voice session; the Google app opens the microphone itself, at [microphone]. Like
     * Android Auto, it hands the assistant the unread conversations with it (InsaneNotifSync's),
     * for "read my messages": the first with the start, the others as the assistant asks for them.
     */
    fun startSession(microphone: String, sessionType: Int = 1, trigger: Int = 1) {
        val start = ++starts
        // InsaneNotifSync may have to start first: the microphone doesn't wait long for it.
        val fetch = executor.submit<List<MessagingInfo>> { conversationsFor() }
        executor.execute {
            val conversations = try {
                fetch.get(CONVERSATIONS_WAIT_MS, TimeUnit.MILLISECONDS)
            } catch (e: Exception) {
                Log.i(TAG, "no conversations for the assistant: $e")
                fetch.cancel(true)
                emptyList()
            }
            main.post {
                // Stopped or let go in the meantime.
                if (start == starts && listener != null) startSession(microphone, sessionType, trigger, conversations)
            }
        }
    }

    /** Counts session starts and their ends: a start still fetching sees that it's no longer wanted. Main thread. */
    private var starts = 0

    private fun conversationsFor(): List<MessagingInfo> {
        if (PhoneActions.target(context) == null) return emptyList()
        val all = NotifSyncBridge.conversations(context)
        // Debug builds: with this file, only the debug test conversation (no real chat is answered in tests).
        val testOnly = context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0 &&
            java.io.File(context.filesDir, "assistant-test-conversation-only").exists()
        return if (testOnly) all.filter { it.packageName == context.packageName } else all
    }

    /** The conversations of the session now starting; the assistant asks for them by number. */
    private var conversations: List<MessagingInfo> = emptyList()
    private var conversationsId = 0

    /** The conversation the assistant asks for next (a page token in [response]'s field 1). */
    private fun sendConversation(response: Wire.Message) {
        val page = response.message(1) ?: return
        val list = conversations
        if (page.int(1)?.toInt() != conversationsId) return
        val index = page.int(2)?.toInt() ?: return
        val conversation = list.getOrNull(index) ?: return
        unary("SendActiveNotification", activeConversation(index, list.size), conversation, essential = false) { sendConversation(it) }
    }

    /** Android Auto's "active notification": one conversation in the metadata, and where the next is. */
    private fun activeConversation(index: Int, count: Int): ByteArray = Wire.Writer()
        .bool(1, true)
        .also { if (index + 1 < count) it.message(2) { int(1, conversationsId); int(2, index + 1) } }
        .toByteArray()

    private fun startSession(
        microphone: String,
        sessionType: Int,
        trigger: Int,
        conversations: List<MessagingInfo>,
    ) {
        this.conversations = conversations
        conversationsId = Random.nextInt(1, Int.MAX_VALUE)
        if (conversations.isNotEmpty()) Log.i(TAG, "${conversations.size} conversations for the assistant")
        val now = System.currentTimeMillis()
        val request = Wire.Writer()
            .message(1) { // the session
                int(1, sessionType)
                int(2, trigger)
                string(3, microphone)
                int(4, 16000)
                message(5) { int(1, now / 1000); int(2, ((now % 1000) * 1_000_000).toInt()) }
                string(6, "18.2.664624-release")
                bool(14, true)
                bool(15, true)
            }
            .message(2) { // the car's state: where the user is in it
                // Categories as the Google app numbers them: 1 is media, 2 is navigation.
                val map = navigationApp()
                message(1) { int(1, 2); string(2, map.orEmpty()) }
                bool(2, false)
                int(3, 0)
                string(5, "")
                int(6, 0)
                // The car's usual app for each.
                map?.let { app -> message(4) { int(1, 2); string(2, app) } }
                defaultApp(MEDIA_APPS)?.let { app -> message(4) { int(1, 1); string(2, app) } }
                message(7) { }
            }
            .also { if (conversations.isNotEmpty()) it.bytes(3, activeConversation(0, conversations.size)) }
            .bool(4, false)
            .message(5) { message(1) { int(1, now / 1000); int(2, ((now % 1000) * 1_000_000).toInt()) }; int(3, 3) }
            .toByteArray()
        unary("StartAssistantSession", request, conversations.firstOrNull()) { sendConversation(it) }
    }

    /** The user is done with the session before the assistant is: its microphone closes. */
    fun stopSession() {
        starts++
        unary("StopAssistantSession", ByteArray(0)) {}
    }

    /** What the car tells the assistant (a gearhead signal). */
    fun signal(event: Int) {
        unary("SendGearheadSignal", Wire.Writer().message(1) { int(1, event) }.toByteArray()) {}
    }

    companion object {
        private var shared: GoogleAssistantLink? = null

        /** The one link of this process. Main thread. */
        /** The link to the Google app now chosen; one chosen before is let go. */
        fun of(context: Context): GoogleAssistantLink {
            val app = GoogleApps.chosen(context)
            shared?.takeIf { it.googleApp == app }?.let { return it }
            shared?.drop()
            return GoogleAssistantLink(context.applicationContext, app).also { shared = it }
        }

        private const val REGISTER_MS = 700L
        private const val CONVERSATIONS_WAIT_MS = 600L
        /** How long ago the assistant may have covered a car screen that still counts as on show. */
        private const val SCREEN_COVERED_MS = 5_000L
        private val NAVIGATION_APPS = listOf("com.google.android.apps.maps", "com.waze")
        private val MEDIA_APPS = listOf("com.spotify.music", "com.google.android.apps.youtube.music")
        private const val TAG = "GoogleAssistantLink"
        private const val SERVICE =
            "java.com.google.android.libraries.assistant.auto.jumpboost.gearhead.grpc.proto.CarAssistantService"
        /** What Android Auto 18.2 registers with (its log says "Api Version: 5"). */
        private const val API_VERSION = 5
    }
}
