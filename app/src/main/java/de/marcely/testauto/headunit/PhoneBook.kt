package de.marcely.testauto.headunit

import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.util.Log

/**
 * The contacts and last calls of the phone connected to the head unit, as this device's own: head
 * units keep them to their phone app, so the assistant ("call Anna", "who called?") finds none at
 * all. Ours are marked ([MARK]) and replaced when the head unit reads them again; whatever else
 * there is on this device stays as it is.
 */
object PhoneBook {
    class Entry(val name: String, val number: String)
    /** [at]: when it began, in ms. */
    data class Call(val name: String, val number: String, val at: Long)

    enum class CallKind(val type: Int) {
        DIALLED(CallLog.Calls.OUTGOING_TYPE), RECEIVED(CallLog.Calls.INCOMING_TYPE), MISSED(CallLog.Calls.MISSED_TYPE)
    }

    private const val TAG = "PhoneBook"
    private const val MARK = "de.marcely.testauto.phonebook"
    private const val PREFS = "phone_book"
    private const val KEY_STORED = "stored"
    private const val KEY_CALLS = "calls_stored"
    private const val OUR_CALLS = "${CallLog.Calls.PHONE_ACCOUNT_ID}=?"
    private const val OPERATIONS = 300
    private val FOR_CONTACTS = listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)
    private val FOR_CALLS = listOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.WRITE_CALL_LOG)

    private val worker by lazy { Handler(HandlerThread("phone-book").apply { start() }.looper) }

    // Only touched on the worker.
    private var latest: List<Entry>? = null
    private val latestCalls = HashMap<CallKind, List<Call>>()
    private var following: HeadUnit? = null

    /** What this app needs for it; nothing where there is no phone book to be had. */
    fun permissions(ctx: Context): List<String> = if (HeadUnits.active(ctx) != null) FOR_CONTACTS + FOR_CALLS else emptyList()

    /** Follows the head unit's phone book, or takes our contacts away again once that is turned off. */
    fun update(context: Context) {
        val ctx = context.applicationContext
        worker.post {
            try {
                val unit = HeadUnits.active(ctx)
                if (unit !== following) {
                    following?.stopPhoneBook()
                    following = unit
                    latest = null
                    latestCalls.clear()
                    unit?.followPhoneBook(ctx,
                        onContacts = { entries -> worker.post { received(ctx, entries) } },
                        onCalls = { kind, calls -> worker.post { received(ctx, kind, calls) } })
                }
                if (unit == null) return@post clear(ctx)
                // Once allowed to, what was heard before.
                latest?.let { store(ctx, it) }
                latestCalls.forEach { (kind, calls) -> store(ctx, kind, calls) }
            } catch (e: Exception) {
                Log.w(TAG, "can't follow the phone book", e)
            }
        }
    }

    private fun received(ctx: Context, entries: List<Entry>) {
        // Late news from a head unit no longer followed; and it says "nothing" between two phones.
        if (following == null || entries.isEmpty()) return
        latest = entries
        store(ctx, entries)
    }

    private fun received(ctx: Context, kind: CallKind, calls: List<Call>) {
        if (following == null) return
        latestCalls[kind] = calls
        store(ctx, kind, calls)
    }

    private fun allowed(ctx: Context, permissions: List<String>) =
        permissions.all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun store(ctx: Context, entries: List<Entry>) {
        if (!allowed(ctx, FOR_CONTACTS)) {
            Log.i(TAG, "${entries.size} entries, but no permission to keep them")
            return
        }
        val people = byName(entries)
        val fingerprint = people.toString().hashCode()
        val prefs = prefs(ctx)
        try {
            if (prefs.contains(KEY_STORED) && prefs.getInt(KEY_STORED, 0) == fingerprint && isStored(ctx)) return
            prefs.edit().remove(KEY_STORED).apply()
            remove(ctx)
            var operations = ArrayList<ContentProviderOperation>()
            for ((name, numbers) in people) {
                val raw = operations.size
                operations.add(ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                    .withValue(ContactsContract.RawContacts.SOURCE_ID, MARK).build())
                operations.add(data(raw, StructuredName.CONTENT_ITEM_TYPE)
                    .withValue(StructuredName.DISPLAY_NAME, name).build())
                for (number in numbers) operations.add(data(raw, Phone.CONTENT_ITEM_TYPE)
                    .withValue(Phone.NUMBER, number).withValue(Phone.TYPE, Phone.TYPE_MOBILE).build())
                if (operations.size >= OPERATIONS) {
                    ctx.contentResolver.applyBatch(ContactsContract.AUTHORITY, operations)
                    operations = ArrayList()
                }
            }
            if (operations.isNotEmpty()) ctx.contentResolver.applyBatch(ContactsContract.AUTHORITY, operations)
            prefs.edit().putInt(KEY_STORED, fingerprint).apply()
            Log.i(TAG, "${people.size} contacts of the connected phone kept")
        } catch (e: Exception) {
            Log.w(TAG, "can't keep the phone book", e)
        }
    }

    private fun data(raw: Int, type: String) = ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, raw)
        .withValue(ContactsContract.Data.MIMETYPE, type)

    private fun store(ctx: Context, kind: CallKind, calls: List<Call>) {
        if (!allowed(ctx, FOR_CALLS)) {
            Log.i(TAG, "${calls.size} calls, but no permission to keep them")
            return
        }
        val ofKind = "$OUR_CALLS AND ${CallLog.Calls.TYPE}=?"
        val arguments = arrayOf(MARK, "${kind.type}")
        val key = KEY_CALLS + kind.name
        val fingerprint = calls.hashCode()
        try {
            if (prefs(ctx).getInt(key, 0) == fingerprint && ctx.contentResolver.query(CallLog.Calls.CONTENT_URI,
                    arrayOf(CallLog.Calls._ID), ofKind, arguments, null)?.use { it.count > 0 } == true) return
            ctx.contentResolver.delete(CallLog.Calls.CONTENT_URI, ofKind, arguments)
            val rows = calls.distinct().filter { it.number.isNotBlank() }.map { call ->
                ContentValues().apply {
                    put(CallLog.Calls.NUMBER, call.number)
                    put(CallLog.Calls.CACHED_NAME, call.name.trim().ifEmpty { null })
                    put(CallLog.Calls.DATE, call.at)
                    put(CallLog.Calls.DURATION, 0)
                    put(CallLog.Calls.TYPE, kind.type)
                    put(CallLog.Calls.PHONE_ACCOUNT_ID, MARK)
                    // The phone tells about missed calls, not this device.
                    put(CallLog.Calls.NEW, 0)
                    put(CallLog.Calls.IS_READ, 1)
                }
            }
            if (rows.isNotEmpty()) ctx.contentResolver.bulkInsert(CallLog.Calls.CONTENT_URI, rows.toTypedArray())
            prefs(ctx).edit().putBoolean(KEY_CALLS, true).putInt(key, fingerprint).apply()
            Log.i(TAG, "${rows.size} calls of the connected phone kept (${kind.name})")
        } catch (e: Exception) {
            Log.w(TAG, "can't keep the calls", e)
        }
    }

    private fun clear(ctx: Context) {
        val prefs = prefs(ctx)
        if (prefs.contains(KEY_STORED) && allowed(ctx, FOR_CONTACTS)) {
            remove(ctx)
            prefs.edit().remove(KEY_STORED).apply()
        }
        if (prefs.contains(KEY_CALLS) && allowed(ctx, FOR_CALLS)) {
            ctx.contentResolver.delete(CallLog.Calls.CONTENT_URI, OUR_CALLS, arrayOf(MARK))
            prefs.edit().apply { CallKind.entries.forEach { remove(KEY_CALLS + it.name) } }.remove(KEY_CALLS).apply()
        }
    }

    private val rawContacts: Uri get() = ContactsContract.RawContacts.CONTENT_URI
    private const val OURS = "${ContactsContract.RawContacts.SOURCE_ID}=?"

    /** Ours alone; for good, not marked for a sync that never comes. */
    private fun remove(ctx: Context) {
        val uri = rawContacts.buildUpon().appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "true").build()
        ctx.contentResolver.delete(uri, OURS, arrayOf(MARK))
    }

    private fun isStored(ctx: Context): Boolean =
        ctx.contentResolver.query(rawContacts, arrayOf(ContactsContract.RawContacts._ID), OURS, arrayOf(MARK), null)
            ?.use { it.count > 0 } == true

    /** The numbers of each name, in the phone book's order, without repeats and unusable entries. */
    fun byName(entries: List<Entry>): Map<String, Set<String>> {
        val people = LinkedHashMap<String, LinkedHashSet<String>>()
        for (entry in entries) {
            val name = entry.name.trim()
            val number = entry.number.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
            if (name.isEmpty() || number.isEmpty()) continue
            people.getOrPut(name) { LinkedHashSet() }.add(number)
        }
        return people
    }
}
