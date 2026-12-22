package de.marcely.testauto.assistant

import android.os.Handler
import android.os.Looper
import io.grpc.MethodDescriptor
import io.grpc.Server
import java.io.ByteArrayInputStream
import java.io.InputStream

/** gRPC methods whose messages are passed on as bytes: [Wire] reads and writes them. */
object GrpcBytes {
    private val marshaller = object : MethodDescriptor.Marshaller<ByteArray> {
        override fun stream(value: ByteArray): InputStream = ByteArrayInputStream(value)
        override fun parse(stream: InputStream): ByteArray = stream.readBytes()
    }

    fun method(service: String, name: String, type: MethodDescriptor.MethodType): MethodDescriptor<ByteArray, ByteArray> =
        MethodDescriptor.newBuilder(marshaller, marshaller)
            .setType(type)
            .setFullMethodName(MethodDescriptor.generateFullMethodName(service, name))
            .build()
}

private const val FINISH_MS = 5_000L

/**
 * For a service that goes: gRPC keeps every server it was not told to end, and with it the service.
 * What the Google app has just called is still answered.
 */
internal fun shutDownGently(server: Server) {
    server.shutdown()
    Handler(Looper.getMainLooper()).postDelayed({ server.shutdownNow() }, FINISH_MS)
}
