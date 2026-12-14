package de.marcely.testauto.carapp

import android.content.ComponentName
import android.content.Intent
import android.os.IBinder
import android.os.Parcel
import android.util.Log

/**
 * Car app services we may not bind ourselves, bound for us by their own app and handed over as
 * a binder: the Google app's Gemini screens, which only Android Auto's signature may bind.
 */
object LentCarApps {
    const val ACTION = "de.marcely.testauto.assistant.CAR_APP"
    const val EXTRA_APP = "app"
    const val EXTRA_RELEASE = "release"
    /** What such screens are filed under: none of the Car App Library categories fits. */
    const val CATEGORY = "androidx.car.app.category.OTHER"

    class Lent(val binder: IBinder, val start: Intent, private val release: IBinder) {
        /** Lets the app unbind it. */
        fun giveBack() {
            val data = Parcel.obtain()
            try {
                release.transact(IBinder.FIRST_CALL_TRANSACTION, data, null, IBinder.FLAG_ONEWAY)
            } catch (e: Exception) {
                Log.i("LentCarApps", "already gone", e)
            } finally {
                data.recycle()
            }
        }
    }

    private val lent = HashMap<ComponentName, Lent>()

    @Synchronized fun put(component: ComponentName, entry: Lent) {
        lent.put(component, entry)?.takeIf { it.binder != entry.binder }?.giveBack()
    }

    @Synchronized fun get(component: ComponentName): Lent? = lent[component]?.takeIf { it.binder.isBinderAlive }

    @Synchronized fun giveBack(component: ComponentName, entry: Lent) {
        if (lent[component] === entry) lent.remove(component)
        entry.giveBack()
    }
}
