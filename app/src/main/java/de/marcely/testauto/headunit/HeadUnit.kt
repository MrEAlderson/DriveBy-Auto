package de.marcely.testauto.headunit

import android.content.Context

/**
 * A kind of car head unit, whose own parts the assistant uses where a phone's wouldn't do: its
 * Bluetooth phone places calls with the phone connected to it, not with the head unit's SIM.
 * To support another kind, implement this and list it in [HeadUnits].
 */
interface HeadUnit {
    /** The kind's name, as shown in the settings. */
    val name: String

    /** Whether this device is one. Must be cheap and must not touch anything outside it. */
    fun detect(ctx: Context): Boolean

    /** Calls [number] through the head unit. Blocking, not on the main thread. */
    fun dial(ctx: Context, number: String): Boolean

    /**
     * Tells the connected phone's contacts and its last calls whenever they are read from it, until
     * [stopPhoneBook]; on any thread. A head unit that doesn't share them does nothing.
     */
    fun followPhoneBook(
        ctx: Context,
        onContacts: (List<PhoneBook.Entry>) -> Unit,
        onCalls: (PhoneBook.CallKind, List<PhoneBook.Call>) -> Unit,
    ) {}
    fun stopPhoneBook() {}
}
