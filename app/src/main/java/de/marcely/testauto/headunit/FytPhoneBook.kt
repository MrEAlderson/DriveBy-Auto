package de.marcely.testauto.headunit

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Reads the contacts and the call history of the phone connected to a FYT head unit from its
 * main service (`com.syu.ms`), whose Bluetooth module reads them from the phone when told to and
 * says them once, entry by entry. (`com.syu.sha` passes contacts on too, but mixes up the fields
 * where the Bluetooth chip knows several phones: those put the phone's id before all others.)
 *
 * They are asked for one after the other, as the chip mixes them otherwise: once a phone is
 * connected, and the calls again after each call.
 */
internal class FytPhoneBook(
    private val context: Context,
    private val onContacts: (List<PhoneBook.Entry>) -> Unit,
    private val onCalls: (PhoneBook.CallKind, List<PhoneBook.Call>) -> Unit,
) {
    private enum class Request(val command: Int, val kind: PhoneBook.CallKind?) {
        CONTACTS(26, null),
        DIALLED(35, PhoneBook.CallKind.DIALLED),
        RECEIVED(36, PhoneBook.CallKind.RECEIVED),
        MISSED(37, PhoneBook.CallKind.MISSED),
    }

    private val thread = HandlerThread("fyt-phone-book").apply { start() }
    private val worker = Handler(thread.looper)
    /** Apart from [worker], whose waiting work [reset] calls off. */
    private val rebinding = Handler(thread.looper)
    /** Guards the binding: nothing is bound any more after [stop]. */
    private val bindLock = Any()
    private var stopped = false

    // Only touched on the worker.
    private var module: IBinder? = null
    /** The connected phone, as the chip names it; null on chips that know one phone only. */
    private var phone: String? = null
    private var state = -1
    private val queue = ArrayDeque<Request>()
    private var current: Request? = null
    private val contacts = ArrayList<PhoneBook.Entry>()
    private val calls = ArrayList<PhoneBook.Call>()
    /** Between the beginning and the end of a list. */
    private var readsContacts = false
    private var readsCalls = false

    private val callback = object : Binder() {
        init { attachInterface(null, CALLBACK) }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != FIRST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(CALLBACK)
            val update = data.readInt()
            val numbers = data.createIntArray()
            data.createFloatArray()
            val texts = data.createStringArray()
            worker.post { received(update, numbers ?: IntArray(0), texts.orEmpty().map { it.orEmpty() }) }
            return true
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            worker.post {
                try {
                    val bluetooth = bluetoothModule(service) ?: return@post
                    module = bluetooth
                    // Each is said again at once, as far as the module remembers it.
                    for (update in UPDATES) register(bluetooth, update)
                    Log.i(TAG, "listening to the head unit's Bluetooth phone")
                } catch (e: Exception) {
                    Log.w(TAG, "can't listen to the head unit's Bluetooth phone", e)
                }
            }
        }

        // Connected again by Android once the service runs again.
        override fun onServiceDisconnected(name: ComponentName) {
            worker.post { reset() }
        }

        // The service was updated: this binding never connects again.
        override fun onBindingDied(name: ComponentName) {
            worker.post { reset() }
            synchronized(bindLock) {
                if (stopped) return
                runCatching { context.unbindService(this) }
            }
            rebinding.removeCallbacksAndMessages(null)
            rebinding.postDelayed({
                runCatching { start() }.onFailure { Log.w(TAG, "can't bind the head unit service again", it) }
            }, REBIND_MS)
        }
    }

    fun start() {
        val intent = Intent(ACTION).setPackage(PACKAGE)
        synchronized(bindLock) {
            if (stopped) return
            if (context.bindService(intent, connection, Context.BIND_AUTO_CREATE)) return
            // Android keeps the connection registered all the same.
            runCatching { context.unbindService(connection) }
        }
        Log.w(TAG, "no head unit service")
    }

    fun stop() {
        synchronized(bindLock) {
            stopped = true
            runCatching { context.unbindService(connection) }
        }
        rebinding.removeCallbacksAndMessages(null)
        worker.post {
            module?.let { module -> for (update in UPDATES) runCatching { unregister(module, update) } }
            reset()
        }
        thread.quitSafely()
    }

    private fun reset() {
        worker.removeCallbacksAndMessages(null)
        module = null
        phone = null
        state = -1
        queue.clear()
        current = null
        readsContacts = false
        readsCalls = false
    }

    private fun received(update: Int, numbers: IntArray, texts: List<String>) {
        when (update) {
            U_PHONE_STATE -> numbers.firstOrNull()?.let(::phoneState)
            U_LOADING -> {
                texts.firstOrNull()?.let(::phoneIs)
                when (numbers.firstOrNull()) {
                    // Some chips say so before every entry.
                    CONTACTS_BEGIN -> if (!readsContacts) { contacts.clear(); readsContacts = true }
                    CALLS_BEGIN -> if (!readsCalls) { calls.clear(); readsCalls = true }
                    CONTACTS_END -> ended(isContacts = true)
                    CALLS_END -> ended(isContacts = false)
                }
            }
            U_CONTACT -> FytEntries.contact(texts)?.let(contacts::add)
            U_CALL -> FytEntries.call(texts)?.let(calls::add)
            // Others are only listened to for the phone's id, which all of these begin with.
            else -> texts.takeIf { it.size == if (update == U_LINK) 1 else 2 }?.let { phoneIs(it[0]) }
        }
    }

    private fun phoneIs(id: String) {
        if (id.isEmpty() || id == phone) return
        phone = id
        // Known only after it is connected, or another one than before.
        if (isConnected()) ask(Request.entries, SETTLE_MS)
    }

    private fun isConnected() = state in STATE_CONNECTED..STATE_TALKING

    private fun phoneState(new: Int) {
        val before = state
        state = new
        when {
            !isConnected() -> {
                queue.clear()
                current = null
                worker.removeCallbacks(next)
                worker.removeCallbacks(giveUp)
            }
            before < STATE_CONNECTED || before > STATE_TALKING -> ask(Request.entries, SETTLE_MS)
            // A call has ended: it is in the phone's history now.
            new == STATE_CONNECTED && before != new -> ask(Request.entries - Request.CONTACTS, SETTLE_MS)
        }
    }

    private fun ask(requests: List<Request>, delayMs: Long) {
        for (request in requests) if (request !in queue) queue.addLast(request)
        if (current != null) return
        worker.removeCallbacks(next)
        worker.postDelayed(next, delayMs)
    }

    private val next: Runnable = Runnable {
        // Not during a call: the phone is asked over the same connection.
        if (state != STATE_CONNECTED || current != null) return@Runnable
        val request = queue.removeFirstOrNull() ?: return@Runnable
        val module = module ?: return@Runnable
        current = request
        if (request.kind == null) contacts.clear() else calls.clear()
        readsContacts = false
        readsCalls = false
        worker.postDelayed(giveUp, GIVE_UP_MS)
        try {
            command(module, request.command, phone)
        } catch (e: Exception) {
            Log.w(TAG, "can't ask for ${request.name}", e)
        }
    }

    /** No end was said: what came until now counts, and the next one gets its turn. */
    private val giveUp: Runnable = Runnable {
        current?.let { Log.i(TAG, "${it.name}: no end after ${GIVE_UP_MS / 1000} s") }
        current?.let { ended(it.kind == null) }
    }

    private fun ended(isContacts: Boolean) {
        val request = current
        if (isContacts) readsContacts = false else readsCalls = false
        if (isContacts) {
            // Also when the head unit's own phone app asked for them.
            if (contacts.isNotEmpty()) onContacts(contacts.toList())
        } else if (request?.kind != null) {
            onCalls(request.kind, calls.toList())
        }
        if (request == null || (request.kind == null) != isContacts) return
        Log.i(TAG, "${request.name}: ${if (isContacts) contacts.size else calls.size}")
        current = null
        worker.removeCallbacks(giveUp)
        worker.postDelayed(next, PAUSE_MS)
    }

    // ---- com.syu.ipc: IRemoteToolkit, IRemoteModule

    private fun bluetoothModule(toolkit: IBinder): IBinder? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(TOOLKIT)
            data.writeInt(MODULE_BLUETOOTH)
            toolkit.transact(IBinder.FIRST_CALL_TRANSACTION, data, reply, 0)
            reply.readException()
            return reply.readStrongBinder()
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun command(module: IBinder, command: Int, phone: String?) = oneway(module, TX_COMMAND) { data ->
        data.writeInt(command)
        data.writeIntArray(null)
        data.writeFloatArray(null)
        data.writeStringArray(phone?.let { arrayOf(it) })
    }

    private fun register(module: IBinder, update: Int) = oneway(module, TX_REGISTER) { data ->
        data.writeStrongBinder(callback)
        data.writeInt(update)
        data.writeInt(1)
    }

    private fun unregister(module: IBinder, update: Int) = oneway(module, TX_UNREGISTER) { data ->
        data.writeStrongBinder(callback)
        data.writeInt(update)
    }

    private fun oneway(module: IBinder, transaction: Int, write: (Parcel) -> Unit) {
        val data = Parcel.obtain()
        try {
            data.writeInterfaceToken(MODULE)
            write(data)
            module.transact(transaction, data, null, IBinder.FLAG_ONEWAY)
        } finally {
            data.recycle()
        }
    }

    private companion object {
        const val TAG = "FytPhoneBook"
        const val PACKAGE = "com.syu.ms"
        const val ACTION = "com.syu.ms.toolkit"
        const val TOOLKIT = "com.syu.ipc.IRemoteToolkit"
        const val MODULE = "com.syu.ipc.IRemoteModule"
        const val CALLBACK = "com.syu.ipc.IModuleCallback"
        const val MODULE_BLUETOOTH = 2
        const val TX_COMMAND = 1
        const val TX_REGISTER = 3
        const val TX_UNREGISTER = 4

        const val U_PHONE_ADDRESS = 6
        const val U_PHONE_NAME = 7
        const val U_PHONE_STATE = 9
        const val U_CONTACT = 22
        const val U_LOADING = 29
        const val U_CALL = 35
        const val U_LINK = 45
        /** The phone's state last: asking starts with it, and needs the phone's id. */
        val UPDATES = intArrayOf(U_CONTACT, U_CALL, U_LOADING, U_PHONE_ADDRESS, U_PHONE_NAME, U_LINK, U_PHONE_STATE)

        const val CONTACTS_END = 1
        const val CONTACTS_BEGIN = 2
        const val CALLS_END = 3
        const val CALLS_BEGIN = 4

        const val STATE_CONNECTED = 2
        const val STATE_TALKING = 5

        /** The head unit reads the phone book itself once a phone is connected: not in between. */
        const val SETTLE_MS = 8_000L
        const val PAUSE_MS = 500L
        const val GIVE_UP_MS = 45_000L
        const val REBIND_MS = 3_000L
    }
}

/** The entries as the Bluetooth module says them. */
internal object FytEntries {
    /** `[phone, name, number]`, or without the phone. */
    fun contact(texts: List<String>): PhoneBook.Entry? {
        val fields = if (texts.size >= 3) texts.drop(1) else texts
        return if (fields.size < 2) null else PhoneBook.Entry(fields[0], fields[1])
    }

    /** `[phone, name, number, "2026/12/21 23:19:48"]`, or without the phone. */
    fun call(texts: List<String>): PhoneBook.Call? {
        val fields = if (texts.size >= 4) texts.drop(1) else texts
        if (fields.size < 3) return null
        val at = try {
            SimpleDateFormat("yyyy/MM/dd HH:mm:ss", Locale.ROOT).parse(fields[2])?.time
        } catch (_: java.text.ParseException) {
            null
        }
        return at?.let { PhoneBook.Call(fields[0], fields[1], it) }
    }
}
