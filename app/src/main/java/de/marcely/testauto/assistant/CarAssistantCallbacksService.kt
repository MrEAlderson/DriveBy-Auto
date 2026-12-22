package de.marcely.testauto.assistant

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Log
import io.grpc.Metadata
import io.grpc.MethodDescriptor.MethodType
import io.grpc.Server
import io.grpc.ServerCall
import io.grpc.ServerCallHandler
import io.grpc.ServerInterceptors
import io.grpc.ServerInterceptor
import io.grpc.ServerServiceDefinition
import io.grpc.Status
import io.grpc.binder.AndroidComponentAddress
import io.grpc.binder.BinderServerBuilder
import io.grpc.binder.IBinderReceiver
import io.grpc.binder.InboundParcelablePolicy
import io.grpc.binder.ParcelableUtils
import io.grpc.binder.SecurityPolicy
import io.grpc.binder.ServerSecurityPolicy
import io.grpc.stub.ServerCalls
import io.grpc.stub.StreamObserver

/**
 * What Android Auto's `CarAssistantCallbacksService` is for the Google app: where the assistant
 * tells the car what it has done (a result, the end of the session) and asks what the car has.
 * The Google app finds it by Android Auto's name; the module sends it here.
 */
class CarAssistantCallbacksService : Service() {
    private val receiver = IBinderReceiver()
    private var server: Server? = null

    override fun onCreate() {
        super.onCreate()
        val definition = ServerServiceDefinition.builder(SERVICE).apply {
            for (name in METHODS) {
                addMethod(GrpcBytes.method(SERVICE, name, MethodType.UNARY),
                    ServerCalls.asyncUnaryCall<ByteArray, ByteArray> { request, observer -> handle(name, request, observer) })
            }
        }.build()
        server = BinderServerBuilder.forAddress(AndroidComponentAddress.forContext(this), receiver)
            .securityPolicy(ServerSecurityPolicy.newBuilder().servicePolicy(SERVICE, object : SecurityPolicy() {
                // Only the Google app: a result is an intent that this app then starts.
                override fun checkAuthorization(uid: Int) =
                    if (packageManager.getPackagesForUid(uid)?.contains(GoogleApps.chosen(this@CarAssistantCallbacksService)) == true) Status.OK
                    else Status.PERMISSION_DENIED
            }).build())
            // The Google app sends the intent of a result in the call's headers (Intent-bin).
            .inboundParcelablePolicy(InboundParcelablePolicy.newBuilder().setAcceptParcelableMetadataValues(true).build())
            .addService(ServerInterceptors.intercept(definition, headers))
            .build().start()
    }

    override fun onBind(intent: Intent?): IBinder? = receiver.get()

    override fun onDestroy() {
        server?.let(::shutDownGently)
        server = null
        super.onDestroy()
    }

    /** The intent of a result travels in the call's headers. */
    private val headers = object : ServerInterceptor {
        override fun <Q, R> interceptCall(call: ServerCall<Q, R>, metadata: Metadata, next: ServerCallHandler<Q, R>):
            ServerCall.Listener<Q> {
            pendingIntent.set(metadata.get(INTENT_KEY))
            return next.startCall(call, metadata)
        }
    }

    private fun handle(name: String, request: ByteArray, observer: StreamObserver<ByteArray>) {
        Log.i(TAG, "$name <- ${runCatching { Wire.parse(request) }.getOrNull()}")
        val intent = pendingIntent.get().also { pendingIntent.remove() }
        val answer = AssistantEvents.onCallback(this, name, request, intent)
        observer.onNext(answer)
        observer.onCompleted()
    }

    private companion object {
        const val TAG = "AssistantCallbacks"
        const val SERVICE = "wireless.android.auto.proto.assistant.CarAssistantCallbacksService"
        val METHODS = listOf(
            "AssistantSessionEnded", "AssistantSessionResult", "GeminiStateUpdate", "GetCarActions",
            "GetCarProperties", "GetDirectActions", "GetSessionData", "ModifySettings", "PerformCarControl",
            "PerformDirectAction", "PostAssistantSuggestions", "PostMediaRecommendations",
            "RequestAssistantSession", "SendTranscriptionSessionEvent", "VoiceSessionTypeUpdate",
        )
        val INTENT_KEY: Metadata.Key<Intent> = ParcelableUtils.metadataKey("Intent-bin", Intent.CREATOR)
        val pendingIntent = ThreadLocal<Intent?>()
    }
}
