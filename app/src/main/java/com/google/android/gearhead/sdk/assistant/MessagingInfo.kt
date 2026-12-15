package com.google.android.gearhead.sdk.assistant

import android.os.Bundle
import android.os.Parcel
import android.os.Parcelable
import io.grpc.Metadata
import io.grpc.binder.ParcelableUtils

/**
 * One conversation for the assistant, as Android Auto hands it over. Android Auto's own class: the
 * call's metadata names it, and the Google app reads it by that name (a Bundle with its class name
 * in it). Keep the name. Gemini reads them out ("read my messages") and answers through their reply and
 * mark-as-read PendingIntents. The bundle comes from InsaneNotifSync (NotifSyncBridge.conversations).
 */
class MessagingInfo(private val info: Bundle) : Parcelable {

    override fun describeContents() = 0

    /** The app the conversation is in. */
    val packageName: String? get() = info.getString("PACKAGE_NAME")

    /** For logs: nothing of who or what. */
    override fun toString() = "MessagingInfo($packageName)"

    override fun writeToParcel(dest: Parcel, flags: Int) {
        val bundle = Bundle(info)
        bundle.putString("BUNDLEABLE_CLASS_NAME", CLASS_NAME)
        dest.writeBundle(bundle)
    }

    companion object {
        private val CLASS_NAME = MessagingInfo::class.java.name

        @JvmField
        val CREATOR = object : Parcelable.Creator<MessagingInfo> {
            override fun createFromParcel(source: Parcel) =
                MessagingInfo(source.readBundle(MessagingInfo::class.java.classLoader) ?: Bundle())
            override fun newArray(size: Int) = arrayOfNulls<MessagingInfo>(size)
        }

        /** Where a call carries one conversation, as Android Auto names it. */
        val METADATA: Metadata.Key<MessagingInfo> = ParcelableUtils.metadataKey("MessagingInfo-bin", CREATOR)
    }
}
