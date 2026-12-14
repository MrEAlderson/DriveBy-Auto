package de.marcely.testauto.virtualdisplay

import android.os.IBinder

/** What [RootBridge] (the app) and [RootHelper] (its root process) say to each other. */
internal object RootProtocol {
    const val ACTION_CONNECTED = "de.marcely.testauto.virtualdisplay.ROOT_CONNECTED"
    const val EXTRA_BUNDLE = "bundle"
    const val KEY_BINDER = "binder"
    const val KEY_TOKEN = "token"

    /** int uid of the client, IBinder whose death ends the helper. */
    const val ATTACH = IBinder.FIRST_CALL_TRANSACTION
    /**
     * int displayId, int ownTask (1 or 0), int followHandOff (1 or 0), int kind, then an Intent or
     * a PendingIntent. Replies int: 1 if started.
     */
    const val START = IBinder.FIRST_CALL_TRANSACTION + 1
    /** int displayId, MotionEvent. One way. */
    const val MOTION = IBinder.FIRST_CALL_TRANSACTION + 2
    /** int displayId, int keyCode. One way. */
    const val KEY = IBinder.FIRST_CALL_TRANSACTION + 3
    /** int displayId. Replies int: the number of tasks showing there, or -1 if unknown. */
    const val TASKS = IBinder.FIRST_CALL_TRANSACTION + 4

    /** How long after a start a hand-off to the default display is followed. */
    const val HAND_OFF_MS = 5_000L

    const val KIND_INTENT = 0
    const val KIND_PENDING_INTENT = 1
}
