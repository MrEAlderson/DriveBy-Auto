package de.marcely.testauto.assistant

import android.content.Context
import android.content.Intent
import android.util.Log

/** What the Google app tells the car while a session runs, and the answers the car gives. */
object AssistantEvents {
    private const val TAG = "AssistantEvents"

    interface Listener {
        fun onResult(intent: Intent?)
        fun onEnded()
        /** The words are in; what is left is the assistant's answer. */
        fun onHeard()
    }

    @Volatile var listener: Listener? = null

    /** Handles [method] of the callbacks service; returns the bytes of the response. */
    fun onCallback(context: Context, method: String, request: ByteArray, intent: Intent?): ByteArray {
        when (method) {
            "AssistantSessionResult" -> {
                Log.i(TAG, "result: $intent")
                listener?.onResult(intent)
                return Wire.Writer().bool(1, true).toByteArray() // taken care of
            }
            "AssistantSessionEnded" -> listener?.onEnded()
            // The transcription: field 2 of the event is its final text.
            "SendTranscriptionSessionEvent" ->
                if (Wire.parse(request).message(103)?.message(2) != null) listener?.onHeard()
            "GetSessionData" -> return Wire.Writer().string(3, android.os.Build.MANUFACTURER).string(4, android.os.Build.MODEL).toByteArray()
        }
        return ByteArray(0)
    }
}
