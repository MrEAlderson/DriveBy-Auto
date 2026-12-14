package de.marcely.aahook.gearhead;

import android.os.Parcel;

/**
 * Writer for Google Play Services' SafeParcelable wire format (the encoding gms-car's CarInfo and
 * CarUiInfo use). Counterpart of the app's projection.SafeParcel, which this module can't share.
 */
public final class SafeParcels {
    private static final int OBJECT_MAGIC = 20293;
    private static final int SIZED = 0xffff0000;
    private static final int INLINE = 0x00040000;

    private SafeParcels() { }

    static int begin(Parcel p) {
        int start = p.dataPosition();
        p.writeInt(OBJECT_MAGIC | SIZED);
        p.writeInt(0);
        return start;
    }

    static void end(Parcel p, int start) { patch(p, start); }

    static void intField(Parcel p, int id, int value) {
        p.writeInt(id | INLINE);
        p.writeInt(value);
    }

    static void stringField(Parcel p, int id, String value) {
        int start = p.dataPosition();
        p.writeInt(id | SIZED);
        p.writeInt(0);
        p.writeString(value);
        patch(p, start);
    }

    private static void patch(Parcel p, int start) {
        int end = p.dataPosition();
        p.setDataPosition(start + 4);
        p.writeInt(end - (start + 8));
        p.setDataPosition(end);
    }

    /** CarInfo: a consistent placeholder vehicle description. */
    static void writeCarInfo(Parcel p) {
        int start = begin(p);
        stringField(p, 1, "TestAuto");
        stringField(p, 2, "Projected");
        stringField(p, 3, "TestAuto");
        stringField(p, 4, "TestAuto");
        intField(p, 5, 2026);
        intField(p, 6, 0);
        intField(p, 7, 0);
        intField(p, 8, 0);
        for (int id = 9; id <= 12; id++) stringField(p, id, "");
        for (int id = 13; id <= 15; id++) intField(p, id, 0);
        stringField(p, 16, "");
        stringField(p, 17, "");
        intField(p, 18, 1);
        end(p, start);
    }

    /** CarUiInfo: a capacitive touchscreen head unit. */
    static void writeCarUiInfo(Parcel p) {
        int start = begin(p);
        for (int id = 1; id <= 10; id++) {
            if (id == 5) continue;
            intField(p, id, id == 2 ? 1 : id == 7 ? 1 : 0);
        }
        end(p, start);
    }
}
