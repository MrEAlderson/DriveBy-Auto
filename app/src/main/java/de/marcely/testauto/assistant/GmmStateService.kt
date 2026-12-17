package de.marcely.testauto.assistant

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Log
import io.grpc.MethodDescriptor.MethodType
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
 * there is nothing to report. The module sends the Google app's request here ([:aahook]).
 */
class GmmStateService : Service() {
    private val receiver = IBinderReceiver()

    override fun onCreate() {
        super.onCreate()
        val definition = ServerServiceDefinition.builder(SERVICE).addMethod(
            GrpcBytes.method(SERVICE, "FetchGmmState", MethodType.UNARY),
            ServerCalls.asyncUnaryCall<ByteArray, ByteArray> { _, observer ->
                Log.i(TAG, "state asked for: nothing to report")
                observer.onNext(ByteArray(0))
                observer.onCompleted()
            },
        ).build()
        BinderServerBuilder.forAddress(AndroidComponentAddress.forContext(this), receiver)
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

    private companion object {
        const val TAG = "GmmState"
        const val SERVICE = "java.com.google.android.libraries.assistant.auto.tng.gmm.grpc.staterequest.proto.GmmStateService"
    }
}
