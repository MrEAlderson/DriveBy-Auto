@file:android.annotation.SuppressLint("PrivateApi", "DiscouragedPrivateApi", "BlockedPrivateApi")

package de.marcely.testauto.virtualdisplay

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import de.marcely.testauto.apps.LaunchRules
import java.lang.reflect.Method
import kotlin.system.exitProcess

/**
 * The root half of [RootBridge]: a plain Java process (`app_process`, started through `su`) running
 * this class out of the app's own APK. As root it may do what an app may not: start any activity on
 * the app's virtual displays and inject input there. It hands its binder to the app in a broadcast
 * and ends when the app does.
 *
 * Everything here goes through hidden system interfaces, found by name because their signatures
 * differ between Android versions.
 */
object RootHelper {
    private const val TAG = "TestAutoRoot"
    /** `am` run as root names this package too. */
    private const val SHELL_PACKAGE = "com.android.shell"
    private const val URI_GRANTS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION

    private const val ATTACH_TIMEOUT_MS = 30_000L

    @Volatile private var clientUid = -1
    @Volatile private var appPackage = ""

    /** How often a hand-off is looked for: what passes it on may be there only briefly. */
    private const val HAND_OFF_POLL_MS = 30L
    /** How long a window has to stay in front to count as where the hand-off ended. */
    private const val HAND_OFF_SETTLED_MS = 600L

    /** Arguments: the app's package, and the token that proves the broadcast is ours. */
    @JvmStatic
    fun main(args: Array<String>) {
        val (pkg, token) = args
        appPackage = pkg
        @Suppress("DEPRECATION")
        Looper.prepareMainLooper()
        try {
            connect(pkg, token)
        } catch (e: Throwable) {
            Log.e(TAG, "could not reach the app", e)
            println("could not reach the app: $e")
            exitProcess(1)
        }
        // The app never took the binder (it gave up, or is gone): nothing left to do.
        Handler(Looper.getMainLooper()).postDelayed({ if (clientUid == -1) exitProcess(1) }, ATTACH_TIMEOUT_MS)
        Looper.loop()
    }

    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            // Only the app that started this process may use it.
            if (clientUid != -1 && getCallingUid() != clientUid) return false
            try {
                when (code) {
                    RootProtocol.ATTACH -> {
                        clientUid = data.readInt()
                        data.readStrongBinder().linkToDeath({ exitProcess(0) }, 0)
                    }
                    RootProtocol.START -> {
                        val display = data.readInt()
                        val ownTask = data.readInt() == 1
                        val follow = data.readInt() == 1
                        val intent = if (data.readInt() == RootProtocol.KIND_PENDING_INTENT) {
                            allowedIntentOf(PendingIntent.CREATOR.createFromParcel(data))
                        } else Intent.CREATOR.createFromParcel(data)
                        // What the default display held before: only what comes after is followed.
                        val before = if (follow) tasksBefore() else null
                        val started = intent != null && start(intent, display, clientUid / 100000, ownTask)
                        if (started && before != null) {
                            val launched = intent?.component?.packageName ?: intent?.`package`
                            Thread { followHandOff(display, launched, before) }.start()
                        }
                        reply?.writeInt(if (started) 1 else 0)
                    }
                    RootProtocol.MOTION -> {
                        val display = data.readInt()
                        inject(MotionEvent.CREATOR.createFromParcel(data), display)
                    }
                    RootProtocol.KEY -> {
                        val display = data.readInt()
                        key(data.readInt(), display)
                    }
                    RootProtocol.TASKS -> reply?.writeInt(tasksOn(data.readInt()))
                    else -> return super.onTransact(code, data, reply, flags)
                }
            } catch (e: Throwable) {
                Log.e(TAG, "request $code failed", e)
                if (code == RootProtocol.START) reply?.writeInt(0)
                if (code == RootProtocol.TASKS) reply?.writeInt(-1)
            }
            return true
        }
    }

    // ---------------------------------------------------------------- handing over the binder

    private fun activityManager(): Any =
        Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)!!

    private fun method(target: Any, vararg names: String): Method = names.firstNotNullOfOrNull { name ->
        target.javaClass.methods.filter { it.name == name }.maxByOrNull { it.parameterTypes.size }
    } ?: throw NoSuchMethodException(names.joinToString())

    /**
     * Calls [m] with arguments chosen by type: the given values for their types, [ints] in order
     * for the int parameters, null or false for everything else.
     */
    private fun call(target: Any, m: Method, ints: IntArray, strings: List<String?>, intent: Intent, bundle: Bundle?): Any? {
        var nextInt = 0
        var nextString = 0
        val intCount = m.parameterTypes.count { it == Int::class.javaPrimitiveType }
        // The user id is the last int, whatever else a version puts before it.
        val filled = IntArray(intCount) { i -> if (i == intCount - 1) ints.last() else ints.getOrElse(i) { 0 } }
        val args = m.parameterTypes.map { type ->
            when (type) {
                Intent::class.java -> intent
                Bundle::class.java -> bundle
                String::class.java -> strings.getOrNull(nextString++)
                Int::class.javaPrimitiveType -> filled[nextInt++]
                Boolean::class.javaPrimitiveType -> false
                else -> null
            }
        }.toTypedArray()
        return m.invoke(target, *args)
    }

    /** A process like this one has no app context to broadcast from: asks the system directly. */
    private fun connect(pkg: String, token: String) {
        val extras = Bundle().apply {
            putBinder(RootProtocol.KEY_BINDER, binder)
            putString(RootProtocol.KEY_TOKEN, token)
        }
        val intent = Intent(RootProtocol.ACTION_CONNECTED)
            .setPackage(pkg)
            .putExtra(RootProtocol.EXTRA_BUNDLE, extras)
        val am = activityManager()
        val m = method(am, "broadcastIntentWithFeature", "broadcastIntent")
        // The user the app runs as: our token carries it ("<userId>:<random>").
        val user = token.substringBefore(':').toInt()
        // The ints are the result code, the app op (-1: none) and the user.
        val intCount = m.parameterTypes.count { it == Int::class.javaPrimitiveType }
        val ints = IntArray(intCount) { i -> if (i == intCount - 2) -1 else if (i == intCount - 1) user else 0 }
        call(am, m, ints, emptyList(), intent, null)
    }

    // ---------------------------------------------------------------- activities

    /**
     * What [pending] would start, if root may start it ([LaunchRules.rootMayStart]). Refused, the
     * app sends it the usual way, with the rights of whoever made it.
     */
    private fun allowedIntentOf(pending: PendingIntent): Intent? {
        val intent = intentOf(pending) ?: return null
        val allowed = LaunchRules.rootMayStart(intent.component?.packageName, intent.`package`,
            intent.selector != null, pending.creatorPackage)
        if (!allowed) Log.w(TAG, "not starting as root what ${pending.creatorPackage} aims elsewhere")
        return intent.takeIf { allowed }
    }

    /** What a [PendingIntent] would start, if that is an activity. */
    private fun intentOf(pending: PendingIntent): Intent? =
        PendingIntent::class.java.getMethod("getIntent").invoke(pending) as Intent?

    private fun start(intent: Intent, display: Int, user: Int, ownTask: Boolean): Boolean {
        val launch = Intent(intent).apply {
            // Root may grant access to anything: nothing it starts gets to ask for that.
            flags = flags and URI_GRANTS.inv()
            clipData = null
            selector = null
        }.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                // A task of its own: one the app has open elsewhere would come up there instead.
                (if (ownTask) Intent.FLAG_ACTIVITY_MULTIPLE_TASK else 0) or
                Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
                // It is to look like part of the screen around it: it is just there.
                Intent.FLAG_ACTIVITY_NO_ANIMATION,
        )
        val activityOptions = ActivityOptions.makeBasic().setLaunchDisplayId(display)
        // Nor the splash screen Android puts up while an activity starts. Where this version
        // has no such switch, it stays.
        try {
            ActivityOptions::class.java.getMethod("setDisableStartingWindow", Boolean::class.javaPrimitiveType)
                .invoke(activityOptions, true)
        } catch (e: ReflectiveOperationException) {
            Log.i(TAG, "can't turn off the starting window: $e")
        }
        val options = activityOptions.toBundle()
        val am = activityManager()
        val m = method(am, "startActivityAsUserWithFeature", "startActivityAsUser")
        // The ints are the request code, the start flags and the user.
        val result = call(am, m, intArrayOf(-1, 0, user), listOf(SHELL_PACKAGE), launch, options) as Int
        Log.i(TAG, "start ${launch.component ?: launch.action} on display $display: $result")
        // Negative results are the START_* failures.
        return result >= 0
    }

    private fun taskService(): Any = try {
        Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)!!
    } catch (_: ClassNotFoundException) {
        activityManager() // Android 9
    }

    /** A task as the system lists it. */
    private data class Task(val id: Int, val top: ComponentName)

    /** The tasks with something in them on a display, the one in front first. */
    private fun tasks(display: Int): List<Task> {
        val service = taskService()
        val onDisplay = service.javaClass.methods.firstOrNull {
            it.name == "getAllRootTaskInfosOnDisplay" || it.name == "getAllStackInfosOnDisplay"
        }
        val infos = if (onDisplay != null) onDisplay.invoke(service, display) as List<*>
        else (method(service, "getAllStackInfos").invoke(service) as List<*>)
            .filter { it != null && it.javaClass.getField("displayId").getInt(it) == display }
        return infos.mapNotNull { info ->
            if (info == null) return@mapNotNull null
            val top = info.javaClass.getField("topActivity").get(info) as ComponentName? ?: return@mapNotNull null
            val id = try {
                info.javaClass.getField("taskId")
            } catch (_: NoSuchFieldException) {
                info.javaClass.getField("stackId") // Android 9
            }.getInt(info)
            Task(id, top)
        }
    }

    private fun tasksOn(display: Int): Int = tasks(display).size

    // ---------------------------------------------------------------- hand-offs

    private fun tasksBefore(): List<Task>? = try {
        tasks(Display.DEFAULT_DISPLAY)
    } catch (e: Exception) {
        Log.w(TAG, "can't list tasks: no hand-off is followed", e)
        null
    }

    /**
     * Some apps only pass on to another one: a head unit's radio app has its media app show the
     * radio. That one's window opens on the default display, not on [display]. So if [display]
     * is left empty and a window has come to the front there, it is moved over: one which wasn't
     * there [before], or one of an app seen taking part.
     */
    private fun followHandOff(display: Int, launched: String?, before: List<Task>) {
        val known = before.map { it.id }.toSet()
        val inFront = before.firstOrNull()?.id
        val takingPart = HashSet<String>()
        launched?.let(takingPart::add)
        val end = SystemClock.uptimeMillis() + RootProtocol.HAND_OFF_MS
        var candidate: Task? = null
        var since = 0L
        try {
            while (SystemClock.uptimeMillis() < end) {
                Thread.sleep(HAND_OFF_POLL_MS)
                val there = tasks(Display.DEFAULT_DISPLAY)
                there.filter { it.id !in known }.forEach { takingPart.add(it.top.packageName) }
                val front = there.firstOrNull()?.takeIf {
                    it.top.packageName != appPackage &&
                        (it.id !in known || it.id != inFront && it.top.packageName in takingPart)
                }
                if (front == null || tasksOn(display) > 0) {
                    candidate = null
                } else if (front != candidate) {
                    candidate = front
                    since = SystemClock.uptimeMillis()
                } else if (SystemClock.uptimeMillis() - since >= HAND_OFF_SETTLED_MS) {
                    val service = taskService()
                    method(service, "moveRootTaskToDisplay", "moveStackToDisplay").invoke(service, front.id, display)
                    Log.i(TAG, "followed $launched to ${front.top}: moved onto display $display")
                    return
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "could not follow $launched onto display $display", e)
        }
    }

    // ---------------------------------------------------------------- input

    private val inputManager: Pair<Any, Method> by lazy {
        val type = try {
            Class.forName("android.hardware.input.InputManagerGlobal") // Android 14+
        } catch (_: ClassNotFoundException) {
            Class.forName("android.hardware.input.InputManager")
        }
        val instance = type.getMethod("getInstance").invoke(null)!!
        instance to type.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
    }

    private fun inject(event: InputEvent, display: Int) {
        event.javaClass.getMethod("setDisplayId", Int::class.javaPrimitiveType).invoke(event, display)
        val (manager, injectInputEvent) = inputManager
        // 0: don't wait for the app to handle it.
        injectInputEvent.invoke(manager, event, 0)
    }

    private fun key(code: Int, display: Int) {
        val now = SystemClock.uptimeMillis()
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            inject(KeyEvent(now, now, action, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0,
                InputDevice.SOURCE_KEYBOARD), display)
        }
    }
}
