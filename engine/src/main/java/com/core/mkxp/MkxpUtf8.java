package com.core.mkxp;

/**
 * Strict UTF-8 helpers shared by the Java launch validator and native
 * contract. Length limits in the native contract are byte limits, so Java must
 * count UTF-8 bytes rather than UTF-16 code units. Unpaired surrogates are
 * rejected because they cannot be represented as standard UTF-8.
 */
public final class MkxpUtf8 {
    private MkxpUtf8() {}

    /** Returns the UTF-8 byte length, or -1 for null/unpaired surrogates. */
    public static int byteLength(String value) {
        if (value == null) return -1;
        int bytes = 0;
        final int length = value.length();
        for (int i = 0; i < length; i++) {
            final char c = value.charAt(i);
            if (c < 0x80) {
                bytes += 1;
            } else if (c < 0x800) {
                bytes += 2;
            } else if (c >= 0xD800 && c <= 0xDBFF) {
                if (i + 1 >= length) return -1;
                final char low = value.charAt(i + 1);
                if (low < 0xDC00 || low > 0xDFFF) return -1;
                bytes += 4;
                i++;
            } else if (c >= 0xDC00 && c <= 0xDFFF) {
                return -1;
            } else {
                bytes += 3;
            }
        }
        return bytes;
    }

    public static boolean isValid(String value) {
        return byteLength(value) >= 0;
    }
}
