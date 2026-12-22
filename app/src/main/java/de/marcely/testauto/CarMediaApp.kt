package de.marcely.testauto

import de.marcely.testauto.voice.CarScreens
import de.marcely.testauto.voice.Assistants
import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDelegate
import de.marcely.testauto.carapp.CarAppActivity
import de.marcely.testauto.carapp.CarModel
import de.marcely.testauto.carapp.map.OsmTiles
import de.marcely.testauto.messaging.MessagingActivity
import de.marcely.testauto.projection.CarProjectionActivity
import de.marcely.testauto.apps.MediaApp
import de.marcely.testauto.apps.Shortcuts
import de.marcely.testauto.session.CarSession
import de.marcely.testauto.session.CarSwitch
import de.marcely.testauto.setup.SpoofModule
import de.marcely.testauto.setup.SystemCheck
import de.marcely.testauto.ui.ArtLoader
import de.marcely.testauto.ui.CarRail
import de.marcely.testauto.util.CrashLog
import de.marcely.testauto.util.backgroundThread

/**
 * Once per app start (from the launcher or any shortcut): checks that the AA Spoof module matches
 * this app, and brings the pinned shortcuts up to date.
 */
class CarMediaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        if (CarRail.Settings.registerAssistant(this)) de.marcely.testauto.projection.Guidance.follow(this)
        de.marcely.testauto.headunit.PhoneBook.update(this)
        Thread { de.marcely.testauto.assistant.actions.ClockActivity.update(this) }.start()
        AppCompatDelegate.setDefaultNightMode(CarRail.Settings.appTheme(this).nightMode)
        registerActivityLifecycleCallbacks(CarSession.keepEntry)
        registerActivityLifecycleCallbacks(closeCarScreens)
        registerActivityLifecycleCallbacks(CarScreens)
        registerActivityLifecycleCallbacks(CarSwitch)
        registerActivityLifecycleCallbacks(de.marcely.testauto.media.PlaybackFollower)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                // Over another app, the assistant is no place for the app to look after itself.
                if (activity is de.marcely.testauto.assistant.AssistantActivity) return
                unregisterActivityLifecycleCallbacks(this)
                checkModule(activity)
                // It goes through every installed app, as the screen coming up does for its
                // sidebar: not both at once.
                Handler(Looper.getMainLooper()).postDelayed({ syncShortcuts() }, SHORTCUT_SYNC_DELAY_MS)
                Assistants.prepare(this@CarMediaApp, report = false)
                backgroundThread("assistant-registration") {
                    de.marcely.testauto.assistant.AssistantRegistration.ensure(this@CarMediaApp)
                }
            }
            override fun onActivityCreated(activity: Activity, state: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Newer Android only ever says "hidden" or "in the background"; the former is too early.
        @Suppress("DEPRECATION")
        if (level >= TRIM_MEMORY_BACKGROUND || level == TRIM_MEMORY_RUNNING_CRITICAL) {
            ArtLoader.trimMemory()
            CarModel.trimMemory()
            OsmTiles.trimMemory()
        }
    }

    /**
     * A car screen that was open already when a later check failed: built again, it ends up
     * behind the warning like any other.
     */
    private val closeCarScreens = object : ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) {
            val state = SystemCheck.last ?: return
            if (state == SystemCheck.State.OK) return
            if (activity is CarActivity || activity is AndroidAppActivity || activity is CarAppActivity ||
                activity is MessagingActivity || activity is CarProjectionActivity) activity.recreate()
        }
        override fun onActivityCreated(activity: Activity, state: Bundle?) {}
        override fun onActivityStarted(activity: Activity) {}
        override fun onActivityPaused(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }

    /** Pinned shortcuts follow apps that were renamed or got another icon meanwhile. */
    private fun syncShortcuts() = Thread {
        // Throws while the user is locked or when the launcher limits updates; the next start retries.
        try {
            Shortcuts.sync(this, MediaApp.discover(this))
        } catch (e: Exception) {
            android.util.Log.w("CarMediaApp", "can't sync the shortcuts", e)
        }
    }.start()

    private fun checkModule(activity: Activity) = Thread {
        val outdated = try {
            SpoofModule.state(this) == SpoofModule.State.OUTDATED
        } catch (e: Exception) {
            android.util.Log.w("CarMediaApp", "can't check the module", e)
            false
        }
        if (!outdated) return@Thread
        activity.runOnUiThread {
            if (activity !is MainActivity) {
                // Don't cover a car screen with a dialog.
                Toast.makeText(this, R.string.spoof_outdated_toast, Toast.LENGTH_LONG).show()
            } else if (!activity.isFinishing && !activity.isDestroyed) AlertDialog.Builder(activity)
                .setTitle(R.string.spoof_outdated_title)
                .setMessage(getString(R.string.spoof_outdated, SpoofModule.installedVersion(this), SpoofModule.appVersion(this)))
                .setPositiveButton(R.string.spoof_update) { _, _ -> SpoofModule.install(activity) }
                .setNegativeButton(R.string.later, null)
                .show()
        }
    }.start()

    private companion object {
        const val SHORTCUT_SYNC_DELAY_MS = 5_000L
    }
}
