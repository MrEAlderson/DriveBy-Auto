package de.marcely.testauto.projection

import android.os.Parcel
import android.os.Parcelable

/**
 * Writer for Google Play Services' "SafeParcelable" wire format — the encoding its car-projection
 * objects (DrawingSpec, CarInfo, CarUiInfo) use. Those classes aren't in the Android SDK, so we
 * write their parcels by hand.
 *
 * Layout: a header (magic 0x4245 = 20293 in sized-tag form, then a back-patched 32-bit total size),
 * followed by tagged fields. Each field's 32-bit tag carries the field id in its low 16 bits:
 *  - an inline 4-byte value (int/boolean) uses the [INLINE] high bits, then the value;
 *  - a length-prefixed value (String/Parcelable) uses the [SIZED] high bits, then a back-patched
 *    32-bit size, then the bytes.
 * Every size counts "bytes after the size word": end - (start + 8).
 *
 * The wire format is a protocol fact documented by the prototux/AARE project's reverse-engineering
 * of com.google.android.gms.car; this is an independent implementation of it.
 */
internal object SafeParcel {

    private const val OBJECT_MAGIC = 20293
    const val SIZED = 0xffff0000.toInt()
    const val INLINE = 0x00040000

    fun begin(p: Parcel): Int {
        val start = p.dataPosition()
        p.writeInt(OBJECT_MAGIC or SIZED)
        p.writeInt(0) // total size, patched in end()
        return start
    }

    fun end(p: Parcel, start: Int) = patchSize(p, start)

    fun intField(p: Parcel, id: Int, value: Int) {
        p.writeInt(id or INLINE)
        p.writeInt(value)
    }

    fun booleanField(p: Parcel, id: Int, value: Boolean) = intField(p, id, if (value) 1 else 0)

    fun stringField(p: Parcel, id: Int, value: String?) = sizedField(p, id) { p.writeString(value) }

    fun parcelableField(p: Parcel, id: Int, value: Parcelable, flags: Int = 0) =
        sizedField(p, id) { value.writeToParcel(p, flags) }

    private inline fun sizedField(p: Parcel, id: Int, body: () -> Unit) {
        val start = p.dataPosition()
        p.writeInt(id or SIZED)
        p.writeInt(0)
        body()
        patchSize(p, start)
    }

    private fun patchSize(p: Parcel, start: Int) {
        val end = p.dataPosition()
        p.setDataPosition(start + 4)
        p.writeInt(end - (start + 8))
        p.setDataPosition(end)
    }
}
