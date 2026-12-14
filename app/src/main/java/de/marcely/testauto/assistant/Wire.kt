package de.marcely.testauto.assistant

import java.io.ByteArrayOutputStream

/**
 * Just enough of protobuf's wire format for the messages that the Google app and this app
 * exchange (see [GoogleAssistantLink]): their schemas come from Android Auto, whose generated
 * classes are not part of this app.
 */
object Wire {
    class Writer {
        private val out = ByteArrayOutputStream()

        private fun varint(value: Long) {
            var v = value
            while (v and 0x7FL.inv() != 0L) {
                out.write(((v and 0x7F) or 0x80).toInt())
                v = v ushr 7
            }
            out.write(v.toInt())
        }

        private fun tag(field: Int, type: Int) = varint((field.toLong() shl 3) or type.toLong())

        fun int(field: Int, value: Long) = apply { tag(field, 0); varint(value) }
        fun int(field: Int, value: Int) = int(field, value.toLong())
        fun bool(field: Int, value: Boolean) = int(field, if (value) 1L else 0L)
        fun bytes(field: Int, value: ByteArray) = apply { tag(field, 2); varint(value.size.toLong()); out.write(value) }
        fun string(field: Int, value: String) = bytes(field, value.toByteArray())
        fun message(field: Int, build: Writer.() -> Unit) = bytes(field, Writer().apply(build).toByteArray())
        fun toByteArray(): ByteArray = out.toByteArray()
    }

    /** A message read: each field number with its values (numbers as Long, the rest as bytes). */
    class Message(val fields: Map<Int, List<Any>>) {
        fun int(field: Int): Long? = fields[field]?.firstOrNull() as? Long
        fun bool(field: Int): Boolean? = int(field)?.let { it != 0L }
        fun bytes(field: Int): ByteArray? = fields[field]?.firstOrNull() as? ByteArray
        fun string(field: Int): String? = bytes(field)?.toString(Charsets.UTF_8)
        fun message(field: Int): Message? = bytes(field)?.let { parse(it) }
        fun messages(field: Int): List<Message> = fields[field].orEmpty().mapNotNull { (it as? ByteArray)?.let(::parse) }

        override fun toString(): String = fields.entries.joinToString(", ", "{", "}") { (k, v) ->
            "$k=" + v.joinToString("|") { x ->
                when (x) {
                    is ByteArray -> runCatching { parse(x).takeIf { it.fields.isNotEmpty() } }.getOrNull()?.toString()
                        ?: "\"" + x.toString(Charsets.UTF_8).filter { it.code in 32..126 } + "\""
                    else -> x.toString()
                }
            }
        }
    }

    fun parse(data: ByteArray): Message {
        val fields = LinkedHashMap<Int, MutableList<Any>>()
        var at = 0
        fun varint(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                val b = data[at++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b < 0x80) return result
                shift += 7
            }
        }
        while (at < data.size) {
            val key = varint()
            val field = (key ushr 3).toInt()
            val value: Any = when ((key and 7).toInt()) {
                0 -> varint()
                1 -> { val v = data.copyOfRange(at, at + 8); at += 8; v }
                2 -> { val n = varint().toInt(); val v = data.copyOfRange(at, at + n); at += n; v }
                5 -> { val v = data.copyOfRange(at, at + 4); at += 4; v }
                else -> error("unsupported wire type")
            }
            fields.getOrPut(field) { ArrayList() }.add(value)
        }
        return Message(fields)
    }
}
