package de.marcely.testauto.assistant

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.Log
import de.marcely.testauto.install.AndroidAutoInstaller
import de.marcely.testauto.ui.CarRail
import de.marcely.testauto.util.RootShell

/** Whether this app is the phone's digital assistant, and making it one. */
object AssistantRegistration {
    private const val TAG = "AssistantRegistration"

    /** Set by [CarAssistService] while the system has it bound. */
    @Volatile var ready = false

    private fun component(ctx: Context) = ComponentName(ctx, CarAssistService::class.java)

    fun isDefault(ctx: Context): Boolean {
        val current = Settings.Secure.getString(ctx.contentResolver, "voice_interaction_service")
            ?: return false
        return ComponentName.unflattenFromString(current) == component(ctx)
    }

    /**
     * Makes this app the assistant if the setting asks for it and it is not one yet. With root
     * that is done at once; without, [roleRequest] is what the user is to confirm (null if there
     * is nothing to ask). Blocking: not for the main thread.
     */
    fun ensure(ctx: Context): Boolean {
        // With Android Auto installed the Google app talks to that, not to us: leave the phone's
        // assistant as it is.
        if (AndroidAutoInstaller.isInstalled(ctx)) return isDefault(ctx)
        if (!CarRail.Settings.registerAssistant(ctx) || isDefault(ctx)) return isDefault(ctx)
        return try {
            val flat = component(ctx).flattenToString()
            val result = RootShell.run(
                "settings put secure voice_interaction_service $flat && settings put secure assistant $flat", 8)
            Log.i(TAG, "root registration: ${result.code} ${result.output.trim()}")
            result.code == 0 && isDefault(ctx)
        } catch (e: Exception) {
            Log.i(TAG, "no root to register the assistant", e)
            false
        }
    }

    /** The system's own question for the user, where root can't do it. Null where there is none. */
    fun roleRequest(ctx: Context): Intent? {
        // Android 9 knows no roles; there the user chooses in the system's settings.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        if (AndroidAutoInstaller.isInstalled(ctx)) return null
        val roles = ctx.getSystemService(RoleManager::class.java) ?: return null
        if (!roles.isRoleAvailable(RoleManager.ROLE_ASSISTANT) || roles.isRoleHeld(RoleManager.ROLE_ASSISTANT)) return null
        return roles.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT)
    }

    /** Gives the assistant back to what it was: only what is ours is let go. */
    fun release(ctx: Context) {
        if (!isDefault(ctx)) return
        try {
            RootShell.run("settings delete secure voice_interaction_service; settings delete secure assistant", 8)
        } catch (e: Exception) {
            Log.i(TAG, "can't give the assistant back", e)
        }
    }
}
