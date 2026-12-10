/*
 * RIPEMD-128 implementation, based on the public specification.
 * Used by MDict to derive the key of encrypted key blocks.
 */

package io.github.eb4j.mdict.io;

public final class RIPEMD128 {

    private static final int[] RL = {
            0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15,
            7, 4, 13, 1, 10, 6, 15, 3, 12, 0, 9, 5, 2, 14, 11, 8,
            3, 10, 14, 4, 9, 15, 8, 1, 2, 7, 0, 6, 13, 11, 5, 12,
            1, 9, 11, 10, 0, 8, 12, 4, 13, 3, 7, 15, 14, 5, 6, 2
    };
    private static final int[] RR = {
            5, 14, 7, 0, 9, 2, 11, 4, 13, 6, 15, 8, 1, 10, 3, 12,
            6, 11, 3, 7, 0, 13, 5, 10, 14, 15, 8, 12, 4, 9, 1, 2,
            15, 5, 1, 3, 7, 14, 6, 9, 11, 8, 12, 2, 10, 0, 4, 13,
            8, 6, 4, 1, 3, 11, 15, 0, 5, 12, 2, 13, 9, 7, 10, 14
    };
    private static final int[] SL = {
            11, 14, 15, 12, 5, 8, 7, 9, 11, 13, 14, 15, 6, 7, 9, 8,
            7, 6, 8, 13, 11, 9, 7, 15, 7, 12, 15, 9, 11, 7, 13, 12,
            11, 13, 6, 7, 14, 9, 13, 15, 14, 8, 13, 6, 5, 12, 7, 5,
            11, 12, 14, 15, 14, 15, 9, 8, 9, 14, 5, 6, 8, 6, 5, 12
    };
    private static final int[] SR = {
            8, 9, 9, 11, 13, 15, 15, 5, 7, 7, 8, 11, 14, 14, 12, 6,
            9, 13, 15, 7, 12, 8, 9, 11, 7, 7, 12, 7, 6, 15, 13, 11,
            9, 7, 15, 11, 8, 6, 6, 14, 12, 13, 5, 14, 13, 13, 7, 5,
            15, 5, 8, 11, 14, 14, 6, 14, 6, 9, 12, 9, 12, 5, 15, 8
    };
    private static final int[] KL = {0x00000000, 0x5A827999, 0x6ED9EBA1, 0x8F1BBCDC};
    private static final int[] KR = {0x50A28BE6, 0x5C4DD124, 0x6D703EF3, 0x00000000};

    private RIPEMD128() {
    }

    public static byte[] digest(final byte[] message) {
        int h0 = 0x67452301;
        int h1 = 0xEFCDAB89;
        int h2 = 0x98BADCFE;
        int h3 = 0x10325476;

        long bitLength = (long) message.length * 8;
        int paddedLength = ((message.length + 8) / 64 + 1) * 64;
        byte[] padded = new byte[paddedLength];
        System.arraycopy(message, 0, padded, 0, message.length);
        padded[message.length] = (byte) 0x80;
        for (int i = 0; i < 8; i++) {
            padded[paddedLength - 8 + i] = (byte) (bitLength >>> (8 * i));
        }

        int[] x = new int[16];
        for (int offset = 0; offset < paddedLength; offset += 64) {
            for (int i = 0; i < 16; i++) {
                int p = offset + i * 4;
                x[i] = (padded[p] & 0xff)
                        | ((padded[p + 1] & 0xff) << 8)
                        | ((padded[p + 2] & 0xff) << 16)
                        | ((padded[p + 3] & 0xff) << 24);
            }

            int al = h0;
            int bl = h1;
            int cl = h2;
            int dl = h3;
            int ar = h0;
            int br = h1;
            int cr = h2;
            int dr = h3;

            for (int j = 0; j < 64; j++) {
                int t = Integer.rotateLeft(al + f(j, bl, cl, dl) + x[RL[j]] + KL[j / 16], SL[j]);
                al = dl;
                dl = cl;
                cl = bl;
                bl = t;

                t = Integer.rotateLeft(ar + f(63 - j, br, cr, dr) + x[RR[j]] + KR[j / 16], SR[j]);
                ar = dr;
                dr = cr;
                cr = br;
                br = t;
            }

            int t = h1 + cl + dr;
            h1 = h2 + dl + ar;
            h2 = h3 + al + br;
            h3 = h0 + bl + cr;
            h0 = t;
        }

        byte[] result = new byte[16];
        writeInt(result, 0, h0);
        writeInt(result, 4, h1);
        writeInt(result, 8, h2);
        writeInt(result, 12, h3);
        return result;
    }

    private static int f(int j, int x, int y, int z) {
        if (j < 16) {
            return x ^ y ^ z;
        } else if (j < 32) {
            return (x & y) | (~x & z);
        } else if (j < 48) {
            return (x | ~y) ^ z;
        } else {
            return (x & z) | (y & ~z);
        }
    }

    private static void writeInt(byte[] out, int offset, int value) {
        out[offset] = (byte) value;
        out[offset + 1] = (byte) (value >>> 8);
        out[offset + 2] = (byte) (value >>> 16);
        out[offset + 3] = (byte) (value >>> 24);
    }
}
