package de.marcely.aahook.maps;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Finds an obfuscated method in a dex file by a string that its caller keeps across app updates.
 *
 * <p>[classLoading] names a class by such a string. [find] looks for the two-int interface method called last before the code that loads the string, and
 * names the classes implementing that interface. Reads only as much of the dex format as that takes.
 */
public final class DexSearch {

    /** [method] of each of the [classNames], taking two ints. */
    static final class Target {
        final String method;
        final List<String> classNames;

        Target(String method, List<String> classNames) {
            this.method = method;
            this.classNames = classNames;
        }
    }

    private static final int CONST_STRING = 0x1a;
    private static final int CONST_STRING_JUMBO = 0x1b;
    /** invoke-interface with three registers: the receiver and two ints. */
    private static final int INVOKE_INTERFACE_3 = 0x3072;
    /** How far before the string the call may be, in 16-bit code units. */
    private static final int REACH = 64;

    private final ByteBuffer dex;

    private DexSearch(byte[] bytes) {
        dex = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    /** Null if this dex doesn't hold [anchor] next to such a call. */
    static Target find(byte[] bytes, String anchor) {
        return new DexSearch(bytes).find(anchor);
    }

    /** The name of a class with a method that loads [anchor], or null if this dex has none. */
    static String classLoading(byte[] bytes, String anchor) {
        return new DexSearch(bytes).classLoading(anchor);
    }

    private String classLoading(String anchor) {
        int string = stringIndex(anchor);
        if (string < 0) return null;
        for (int at = u32(0x6c); at <= dex.limit() - 6; at += 2) {
            if (!loads(at, string)) continue;
            String name = classWithCodeAt(at);
            if (name != null) return name;
        }
        return null;
    }

    private boolean loads(int at, int string) {
        int opcode = u16(at) & 0xff;
        return opcode == CONST_STRING && u16(at + 2) == string
                || opcode == CONST_STRING_JUMBO && u32(at + 2) == string;
    }

    private String classWithCodeAt(int wanted) {
        int count = u32(0x60);
        int offset = u32(0x64);
        for (int i = 0; i < count; i++) {
            int definition = offset + i * 32;
            int data = u32(definition + 24);
            if (data == 0) continue;
            int[] at = {data};
            int fields = uleb(at) + uleb(at); // static and instance
            int methods = uleb(at) + uleb(at); // direct and virtual
            for (int n = 0; n < fields * 2; n++) uleb(at);
            for (int n = 0; n < methods; n++) {
                uleb(at); // index
                uleb(at); // access flags
                int code = uleb(at);
                // The instructions follow a header of 16 bytes, which ends with their length.
                if (code != 0 && wanted >= code + 16 && wanted < code + 16 + u32(code + 12) * 2) {
                    return className(u32(definition));
                }
            }
        }
        return null;
    }

    /** Reads the ULEB128 at [at][0] and moves past it. */
    private int uleb(int[] at) {
        int value = 0;
        for (int shift = 0; ; shift += 7) {
            int next = dex.get(at[0]++);
            value |= (next & 0x7f) << shift;
            if ((next & 0x80) == 0) return value;
        }
    }

    /** A type's name as Java spells it: "Lfoo/Bar;" to "foo.Bar". */
    private String className(int type) {
        String name = typeName(type);
        return name.substring(1, name.length() - 1).replace('/', '.');
    }

    private Target find(String anchor) {
        int string = stringIndex(anchor);
        if (string < 0) return null;
        int end = dex.limit() - 6;
        for (int at = u32(0x6c); at <= end; at += 2) { // the data section
            if (!loads(at, string)) continue;
            for (int call = at - 6; call >= Math.max(0, at - REACH * 2); call -= 2) {
                if (u16(call) != INVOKE_INTERFACE_3) continue;
                int method = u16(call + 2);
                if (method >= u32(0x58) || !takesTwoInts(method)) continue;
                int entry = u32(0x5c) + method * 8;
                int type = u16(entry);
                List<String> implementers = implementers(type);
                if (!implementers.isEmpty()) return new Target(string(u32(entry + 4)), implementers);
            }
        }
        return null;
    }

    /** True for (int, int) returning an object. */
    private boolean takesTwoInts(int method) {
        int proto = u32(0x4c) + u16(u32(0x5c) + method * 8 + 2) * 12;
        if (!typeName(u32(proto + 4)).startsWith("L")) return false;
        int parameters = u32(proto + 8);
        return parameters != 0 && u32(parameters) == 2
                && typeName(u16(parameters + 4)).equals("I") && typeName(u16(parameters + 6)).equals("I");
    }

    private List<String> implementers(int interfaceType) {
        List<String> names = new ArrayList<>();
        int count = u32(0x60);
        int offset = u32(0x64);
        for (int i = 0; i < count; i++) {
            int definition = offset + i * 32;
            int interfaces = u32(definition + 12);
            if (interfaces == 0) continue;
            for (int n = 0; n < u32(interfaces); n++) {
                if (u16(interfaces + 4 + n * 2) != interfaceType) continue;
                names.add(className(u32(definition)));
            }
        }
        return names;
    }

    /** The string table is sorted (by UTF-16 code units, as compareTo does). */
    private int stringIndex(String wanted) {
        int low = 0;
        int high = u32(0x38) - 1;
        while (low <= high) {
            int middle = (low + high) >>> 1;
            int order = string(middle).compareTo(wanted);
            if (order == 0) return middle;
            if (order < 0) low = middle + 1;
            else high = middle - 1;
        }
        return -1;
    }

    private String string(int index) {
        int at = u32(u32(0x3c) + index * 4);
        while ((dex.get(at++) & 0x80) != 0) {
            // Skips the length, a ULEB128.
        }
        int end = at;
        while (dex.get(end) != 0) end++;
        // Modified UTF-8, which differs only outside the characters of anything compared here.
        return new String(dex.array(), at, end - at, StandardCharsets.UTF_8);
    }

    private String typeName(int type) {
        return string(u32(u32(0x44) + type * 4));
    }

    private int u16(int at) {
        return dex.getShort(at) & 0xffff;
    }

    private int u32(int at) {
        return dex.getInt(at);
    }
}
