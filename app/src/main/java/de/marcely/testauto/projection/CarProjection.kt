package de.marcely.testauto.projection

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Parcel
import android.view.Surface
import de.marcely.testauto.apps.MediaApp

/**
 * Constants and parcel builders for the private `com.google.android.gms.car.ICarProjection`
 * protocol that Google Maps' car activity speaks. The host ([ProjectionHost]) binds Maps' exported
 * projection service and drives it with these Binder transactions.
 *
 * Transaction numbers, interface descriptors and the SafeParcelable field layouts are the
 * observable wire format of the service, documented by the prototux/AARE project.
 */
internal object CarProjection {

    const val PROJECTION = "com.google.android.gms.car.ICarProjection"
    const val CAR = "com.google.android.gms.car.ICar"
    const val CALLBACK = "com.google.android.gms.car.ICarProjectionCallback"

    // ICarProjection transactions we send to the app.
    const val TX_ON_SETUP = 1
    const val TX_ON_PROJECTION_RESUME = 4
    const val TX_ON_PROJECTION_PAUSE = 5
    const val TX_ON_MOTION_EVENT = 7
    const val TX_ON_KEY_EVENT = 8
    const val TX_ON_PROJECTION_STOP = 9
    const val TX_ON_PROJECTION_START = 26

    // ICar transactions the app asks of us.
    const val TX_CAR_GET_CAR_INFO = 1
    const val TX_CAR_GET_CAR_UI_INFO = 2
    const val TX_CAR_GET_DISPLAY_MANAGER = 77

    // ICarDisplayManager / ICarDisplay.
    const val TX_DISPLAY_MANAGER_GET_DISPLAY = 3
    const val TX_DISPLAY_GET_CAR_UI_INFO = 3

    const val DISPLAY_ID = 0
    const val REGION_ID = 0

    /** Maps' own projection service, the fallback where a copy's manifest can't be queried. */
    const val MAPS_SERVICE = "com.google.android.apps.gmm.car.GmmCarProjectionService"
    const val CATEGORY_PROJECTION = "com.google.android.gms.car.category.CATEGORY_PROJECTION"

    /**
     * The installed apps with a car screen of this kind, the stock Maps first. They are told by the
     * service they declare for the projection category, not by name: it holds for any such app,
     * and for patched copies that rename the package but keep the class.
     */
    fun projectionPackages(ctx: Context): List<String> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(CATEGORY_PROJECTION)
        return ctx.packageManager.queryIntentServices(intent, 0)
            .mapNotNull { it.serviceInfo }
            .filter { it.exported && it.packageName != ctx.packageName }
            .map { it.packageName }
            .distinct()
            .sortedBy { it != MediaApp.MAPS_PACKAGE }
    }

    /** The projection service of the app installed as [pkg], or null if it has none. */
    fun projectionComponent(ctx: Context, pkg: String): ComponentName? {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(CATEGORY_PROJECTION).setPackage(pkg)
        ctx.packageManager.queryIntentServices(intent, 0)
            .mapNotNull { it.serviceInfo }
            .firstOrNull { it.exported }
            ?.let { return ComponentName(it.packageName, it.name) }
        // The stock Maps counts without a declared service too: its screen says what is missing.
        val stock = ComponentName(pkg, MAPS_SERVICE)
        return try {
            ctx.packageManager.getServiceInfo(stock, 0)
            stock
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    /**
     * `onProjectionStart` (tx 26): display id, region id, then, each behind a present flag, a
     * [DrawingSpec] carrying the render [surface], an Intent, a Configuration and an extras Bundle.
     */
    fun writeProjectionStart(
        data: Parcel, surface: Surface, width: Int, height: Int, densityDpi: Int, night: Boolean, intent: Intent,
    ) {
        data.writeInterfaceToken(PROJECTION)
        data.writeInt(DISPLAY_ID)
        data.writeInt(REGION_ID)
        data.writeInt(1) // DrawingSpec present
        writeDrawingSpec(data, surface, width, height, densityDpi)
        data.writeInt(1) // Intent present
        intent.writeToParcel(data, 0)
        writeConfiguration(data, night)
        data.writeInt(0) // no extras Bundle
    }

    /** `onConfigurationChanged` (tx 6): display id, what changed, [DrawingSpec], Configuration. */
    fun writeConfigurationChanged(
        data: Parcel, surface: Surface, width: Int, height: Int, densityDpi: Int, night: Boolean,
    ) {
        data.writeInterfaceToken(PROJECTION)
        data.writeInt(DISPLAY_ID)
        data.writeInt(ActivityInfo.CONFIG_UI_MODE)
        data.writeInt(1) // DrawingSpec present: Maps takes it over, so it has to be the whole one
        writeDrawingSpec(data, surface, width, height, densityDpi)
        writeConfiguration(data, night)
    }

    /** Of the head unit's Configuration, Maps takes whether it is night. */
    private fun writeConfiguration(data: Parcel, night: Boolean) {
        data.writeInt(1) // present
        Configuration().apply {
            uiMode = Configuration.UI_MODE_TYPE_CAR or
                if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        }.writeToParcel(data, 0)
    }

    /**
     * `DrawingSpec`: 1 width, 2 height, 3 density dpi, 4 Surface, 5 content insets Rect (l,t,r,b), 6 flags,
     * 7 display id (8 extras Bundle omitted = null).
     */
    private fun writeDrawingSpec(p: Parcel, surface: Surface, width: Int, height: Int, densityDpi: Int) {
        val start = SafeParcel.begin(p)
        SafeParcel.intField(p, 1, width)
        SafeParcel.intField(p, 2, height)
        SafeParcel.intField(p, 3, densityDpi)
        SafeParcel.parcelableField(p, 4, surface)
        // Field 5 is content INSETS (l,t,r,b obscured by car chrome), not a visible rect. Passing
        // (0,0,w,h) padded Maps' whole UI layer away, so all map buttons were laid out at 0x0.
        SafeParcel.parcelableField(p, 5, Rect(0, 0, 0, 0))
        SafeParcel.intField(p, 6, 0)
        SafeParcel.intField(p, 7, DISPLAY_ID)
        SafeParcel.end(p, start)
    }

    /** `CarInfo`: a consistent placeholder vehicle description (no real car attached). */
    fun writeCarInfo(p: Parcel) {
        val start = SafeParcel.begin(p)
        SafeParcel.stringField(p, 1, "TestAuto")    // make
        SafeParcel.stringField(p, 2, "Projected")   // model
        SafeParcel.stringField(p, 3, "TestAuto")    // model year label
        SafeParcel.stringField(p, 4, "TestAuto")    // head unit make
        SafeParcel.intField(p, 5, 2026)             // model year
        SafeParcel.intField(p, 6, 0)
        SafeParcel.intField(p, 7, 0)
        SafeParcel.intField(p, 8, 0)
        for (id in 9..12) SafeParcel.stringField(p, id, "")
        for (id in 13..15) SafeParcel.intField(p, id, 0)
        SafeParcel.stringField(p, 16, "")
        SafeParcel.stringField(p, 17, "")
        SafeParcel.intField(p, 18, 1)               // projection capable
        SafeParcel.end(p, start)
    }

    /**
     * `CarUiInfo` (field layout from gms-car's writeToParcel): 1 hasRotaryController, 2 hasTouchscreen,
     * 3 hasSearchButton, 4 hasTouchpadForUiNavigation, 5 touchpadDimensions int[], 6 canScroll?,
     * 7 touchscreenType, 8..10 misc. We are a touchscreen head unit (our SurfaceView forwards touches);
     * reporting "no touchscreen" makes Maps hide all its on-screen buttons (search, recenter, …).
     */
    fun writeCarUiInfo(p: Parcel) {
        val start = SafeParcel.begin(p)
        for (id in 1..10) {
            val value = when (id) {
                5 -> continue // int[] touchpad dimensions; omitted = null (no touchpad)
                FIELD_HAS_TOUCHSCREEN -> 1
                FIELD_TOUCHSCREEN_TYPE -> TOUCHSCREEN_CAPACITIVE
                else -> 0
            }
            SafeParcel.intField(p, id, value)
        }
        SafeParcel.end(p, start)
    }

    const val TX_ON_CONFIGURATION_CHANGED = 6

    /** `ICarProjectionCallback`: the frame rate the head unit wants the car screen drawn at. */
    const val TX_CALLBACK_GET_FRAME_RATE = 24

    private const val FIELD_HAS_TOUCHSCREEN = 2
    private const val FIELD_TOUCHSCREEN_TYPE = 7
    private const val TOUCHSCREEN_CAPACITIVE = 1
}
