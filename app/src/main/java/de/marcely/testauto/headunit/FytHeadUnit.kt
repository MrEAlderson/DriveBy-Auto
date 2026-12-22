package de.marcely.testauto.headunit

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * FYT head units (with DuduOS and the like). Their Bluetooth phone is no part of Android's calling,
 * so a call through Android would use the head unit's own SIM. Their `com.syu.sha` app offers
 * the Bluetooth phone to other apps (voice assistants such as TXZ use it): `ITransitService`.
 */
object FytHeadUnit : HeadUnit {
    override val name = "FYT"

    private const val PACKAGE = "com.syu.sha"
    private const val ACTION = "com.syu.sha.TransitService"
    private const val DESCRIPTOR = "com.syu.sha.ITransitService"
    private const val TX_DIAL = 8
    private const val CONNECT_S = 5L

    private fun service() = Intent(ACTION).setPackage(PACKAGE)

    override fun detect(ctx: Context) = ctx.packageManager.resolveService(service(), 0) != null

    private var phoneBook: FytPhoneBook? = null

    override fun followPhoneBook(
        ctx: Context,
        onContacts: (List<PhoneBook.Entry>) -> Unit,
        onCalls: (PhoneBook.CallKind, List<PhoneBook.Call>) -> Unit,
    ) {
        stopPhoneBook()
        phoneBook = FytPhoneBook(ctx.applicationContext, onContacts, onCalls).also { it.start() }
    }

    override fun stopPhoneBook() {
        phoneBook?.stop()
        phoneBook = null
    }

    override fun dial(ctx: Context, number: String): Boolean {
        val binder = AtomicReference<IBinder>()
        val connected = CountDownLatch(1)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                binder.set(service)
                connected.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) {}
            override fun onNullBinding(name: ComponentName) = connected.countDown()
        }
        if (!ctx.bindService(service(), connection, Context.BIND_AUTO_CREATE)) {
            runCatching { ctx.unbindService(connection) }
            return false
        }
        try {
            if (!connected.await(CONNECT_S, TimeUnit.SECONDS)) return false
            val remote = binder.get() ?: return false
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(DESCRIPTOR)
                data.writeString(number)
                remote.transact(TX_DIAL, data, reply, 0)
                reply.readException()
                return true
            } finally {
                data.recycle()
                reply.recycle()
            }
        } finally {
            ctx.unbindService(connection)
        }
    }
}
