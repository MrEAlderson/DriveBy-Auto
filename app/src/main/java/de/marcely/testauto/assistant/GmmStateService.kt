package de.marcely.testauto.assistant

import android.app.Service
import android.content.Intent
import android.os.IBinder
import io.grpc.MethodDescriptor.MethodType
import io.grpc.Server
import io.grpc.ServerServiceDefinition
import io.grpc.Status
import io.grpc.binder.AndroidComponentAddress
import io.grpc.binder.BinderServerBuilder
import io.grpc.binder.IBinderReceiver
import io.grpc.binder.SecurityPolicy
import io.grpc.binder.ServerSecurityPolicy
import io.grpc.stub.ServerCalls

/**
 * Stands in for the assistant endpoint of Google Maps (`AssistantEndpointService`), where the
 * Google app can't reach one: it asks Maps for the state of the navigation ("Gmm state") before it
 * answers, and without an answer it fails the whole request ("something went wrong"). Ours says
 * what the Maps there is says ([MapState]). The module sends the Google app's request here ([:aahook]).
 */
class GmmStateService : Service() {
    private val receiver = IBinderReceiver()
    private var server: Server? = null

    override fun onCreate() {
        super.onCreate()
        val definition = ServerServiceDefinition.builder(SERVICE).addMethod(
            GrpcBytes.method(SERVICE, MapState.METHOD, MethodType.UNARY),
            ServerCalls.asyncUnaryCall<ByteArray, ByteArray> { _, observer ->
                observer.onNext(MapState.now(this))
                observer.onCompleted()
            },
        ).build()
        server = BinderServerBuilder.forAddress(AndroidComponentAddress.forContext(this), receiver)
            .securityPolicy(ServerSecurityPolicy.newBuilder().servicePolicy(SERVICE, object : SecurityPolicy() {
                // Only the Google app is told anything.
                override fun checkAuthorization(uid: Int) =
                    if (packageManager.getPackagesForUid(uid)?.any { GoogleApps.isGoogleApp(it) } == true) Status.OK
                    else Status.PERMISSION_DENIED
            }).build())
            .addService(definition)
            .build().start()
    }

    override fun onBind(intent: Intent?): IBinder? = receiver.get()

    override fun onDestroy() {
        server?.let(::shutDownGently)
        server = null
        super.onDestroy()
    }

    private companion object {
        const val SERVICE = MapState.SERVICE
    }
}
