package de.marcely.testauto.assistant

import io.grpc.MethodDescriptor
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
