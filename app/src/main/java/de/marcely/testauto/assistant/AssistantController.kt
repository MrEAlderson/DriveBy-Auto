package de.marcely.testauto.assistant

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.util.Log
import android.view.Display

/** Starts the assistant screen when the system calls the assistant. */
object AssistantController {
    private const val TAG = "AssistantController"

    fun invoke(context: Context, showFlags: Int) {
        Log.i(TAG, "assistant called, flags=$showFlags")
        // Always on the phone's real screen. Without a display the system picks the focused one,
        // which with several car apps open is the virtual display of one of them: the scrim and
        // the plate would then cover that single app only.
        context.startActivity(
            Intent(context, AssistantActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
            ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle(),
        )
    }
}
