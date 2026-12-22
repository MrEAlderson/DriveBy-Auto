package de.marcely.testauto.assistant

import android.content.Context
import android.util.Log
import de.marcely.testauto.projection.CarProjection
import de.marcely.testauto.projection.Guidance
import io.grpc.CallOptions
import io.grpc.ManagedChannel
import io.grpc.MethodDescriptor.MethodType
import io.grpc.Status
import io.grpc.binder.AndroidComponentAddress
import io.grpc.binder.BinderChannelBuilder
import io.grpc.binder.SecurityPolicy
import io.grpc.stub.ClientCalls
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * What Google Maps tells the Google app's assistant about the navigation under way ("Gmm state"):
 * the route, for "when do I arrive?" and the like. The Google app only asks Google's own Maps; we ask
 * the Maps there is, patched or not, and pass its answer on as it is. Maps offers that to any app
 * declaring its permission for it, but answers the Google app alone: :aahook has it take us for that.
 */
internal object MapState {
    private const val TAG = "MapState"
    const val SERVICE = "java.com.google.android.libraries.assistant.auto.tng.gmm.grpc.staterequest.proto.GmmStateService"
    const val METHOD = "FetchGmmState"
    private const val ENDPOINT = "com.google.android.apps.gmm.car.assistant.service.AssistantEndpointService"
    /** The assistant waits for this before it answers. */
    private const val WAIT_MS = 1_000L
    /** Maps is let go this long after the last question: being bound keeps it running. */
    private const val IDLE_S = 60L

    /** The state (1): the kind of navigation (2) is none (1) or guidance (2). */
    private const val NO_NAVIGATION = 1
    private const val GUIDANCE = 2
    private fun state(kind: Int) = Wire.Writer().message(1) { int(2, kind) }.toByteArray()

    /** As the Google app asks: for everything (3), and not for glasses. */
    private val request = Wire.Writer().int(1, 3).message(3) { bool(1, false) }.toByteArray()

    private val channels = ConcurrentHashMap<String, ManagedChannel>()

    /** The state now. Blocks for a moment: not on the main thread. */
    fun now(context: Context): ByteArray {
        val ctx = context.applicationContext
        if (!runCatching { Guidance.isActive(ctx) }.getOrDefault(false)) return state(NO_NAVIGATION)
        for (maps in CarProjection.projectionPackages(ctx)) {
            val answer = ask(ctx, maps) ?: continue
            // Another copy of Maps may be the one guiding.
            if (kindOf(answer) == GUIDANCE) return answer
        }
        return state(GUIDANCE)
    }

    private fun kindOf(state: ByteArray): Int? =
        runCatching { Wire.parse(state).message(1)?.int(2)?.toInt() }.getOrNull()

    private fun ask(ctx: Context, maps: String): ByteArray? = try {
        val channel = channels.getOrPut(maps) {
            BinderChannelBuilder.forAddress(AndroidComponentAddress.forRemoteComponent(maps, ENDPOINT), ctx)
                // Only Maps is ever bound: that is what the address names.
                .securityPolicy(object : SecurityPolicy() {
                    override fun checkAuthorization(uid: Int) = Status.OK
                })
                .idleTimeout(IDLE_S, TimeUnit.SECONDS)
                .build()
        }
        ClientCalls.blockingUnaryCall(channel, GrpcBytes.method(SERVICE, METHOD, MethodType.UNARY),
            CallOptions.DEFAULT.withDeadlineAfter(WAIT_MS, TimeUnit.MILLISECONDS), request)
            .also { Log.i(TAG, "$maps answered with ${it.size} bytes, navigation ${kindOf(it)}") }
    } catch (e: Exception) {
        Log.w(TAG, "$maps doesn't say: $e")
        null
    }
}
