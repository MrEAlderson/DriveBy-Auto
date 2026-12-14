package de.marcely.testauto.assistant

import android.content.Context
import android.content.Intent
import android.util.Log

/** Starts the assistant screen when the system calls the assistant. */
object AssistantController {
    private const val TAG = "AssistantController"

    fun invoke(context: Context, showFlags: Int) {
        Log.i(TAG, "assistant called, flags=$showFlags")
        context.startActivity(
            Intent(context, AssistantActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
        )
    }
}
