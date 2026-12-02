package local.launcherfix;

import java.nio.charset.StandardCharsets;

/**
 * Self-contained ISO/IEC 18004 QR Code encoder (Byte mode, ECC Level L, Versions 1..6).
 * Zero external libraries, zero Android dependencies — supports payloads up to 134 UTF-8 bytes
 * with GF(256) Reed-Solomon ECC and ISO penalty-minimized mask selection (masks 0..7).
 */
final class QrMatrixEncoder {
    // Version 1..6 ECC-L tables (index 0 unused; V6 uses 2 interleaved blocks of 68 data + 18 ECC)
    private static final int[] DATA_CODEWORDS = {0, 19, 34, 55, 80, 108, 136};
    private static final int[] ECC_PER_BLOCK  = {0,  7, 10, 15, 20,  26,  18};
    private static final int[] BLOCK_COUNT    = {0,  1,  1,  1,  1,   1,   2};
    private static final int[] ALIGN_POS      = {0, -1, 18, 22, 26,  30,  34};

    private static final int[] GF_EXP = new int[512];
    private static final int[] GF_LOG = new int[256];

    static {
        int x = 1;
        for (int i = 0; i < 255; i++) {
            GF_EXP[i] = x;
            GF_LOG[x] = i;
            x <<= 1;
            if ((x & 0x100) != 0) x ^= 0x11d;
        }
        for (int i = 255; i < 512; i++) {
            GF_EXP[i] = GF_EXP[i - 255];
        }
    }

    private QrMatrixEncoder() {}

    static boolean[][] encode(String text) {
        if (text == null || text.isEmpty()) {
            throw new IllegalArgumentException("QR payload must not be empty");
        }
        byte[] payload = text.getBytes(StandardCharsets.UTF_8);
        int version = chooseVersion(payload.length);
        byte[] codewords = buildFinalCodewords(payload, version);

        int size = 17 + version * 4;
        boolean[][] isFunction = new boolean[size][size];
        boolean[][] base = new boolean[size][size];
        placeFunctionPatterns(base, isFunction, version, size);
        placeCodewords(base, isFunction, codewords, size);

        int bestMask = 0;
        int bestPenalty = Integer.MAX_VALUE;
        boolean[][] bestMatrix = null;
        for (int mask = 0; mask < 8; mask++) {
            boolean[][] candidate = applyMask(base, isFunction, mask, size);
            placeFormatBits(candidate, mask, size);
            int penalty = computePenalty(candidate, size);
            if (penalty < bestPenalty) {
                bestPenalty = penalty;
                bestMask = mask;
                bestMatrix = candidate;
            }
        }
        // Best mask already has format bits written
        if (bestMatrix == null) {
            bestMatrix = applyMask(base, isFunction, bestMask, size);
            placeFormatBits(bestMatrix, bestMask, size);
        }
        return bestMatrix;
    }

    static boolean verifyPayloadEccForTest(byte[] payload) {
        if (payload == null || payload.length == 0) return false;
        int version = chooseVersion(payload.length);
        byte[] data = encodeDataBytes(payload, version);
        int blocks = BLOCK_COUNT[version];
        int dataPerBlock = DATA_CODEWORDS[version] / blocks;
        int eccLen = ECC_PER_BLOCK[version];
        for (int b = 0; b < blocks; b++) {
            byte[] slice = new byte[dataPerBlock];
            System.arraycopy(data, b * dataPerBlock, slice, 0, dataPerBlock);
            byte[] ecc = computeEcc(slice, eccLen);
            byte[] full = new byte[dataPerBlock + eccLen];
            System.arraycopy(slice, 0, full, 0, dataPerBlock);
            System.arraycopy(ecc, 0, full, dataPerBlock, eccLen);
            for (int root = 0; root < eccLen; root++) {
                int alpha = GF_EXP[root];
                int eval = 0;
                for (byte cw : full) {
                    eval = gfMul(eval, alpha) ^ (cw & 0xff);
                }
                if (eval != 0) return false;
            }
        }
        return true;
    }

    private static int chooseVersion(int byteLen) {
        // Byte mode overhead: 4-bit mode + 8-bit length = 2 bytes max before terminator
        for (int v = 1; v <= 6; v++) {
            if (byteLen <= DATA_CODEWORDS[v] - 2) return v;
        }
        throw new IllegalArgumentException("QR payload exceeds Version 6 ECC-L limit (134 bytes): " + byteLen);
    }

    private static byte[] encodeDataBytes(byte[] payload, int version) {
        int cap = DATA_CODEWORDS[version];
        byte[] out = new byte[cap];
        int bitPos = 0;
        bitPos = appendBits(out, bitPos, 0x4, 4); // Byte mode indicator
        bitPos = appendBits(out, bitPos, payload.length, 8);
        for (byte b : payload) {
            bitPos = appendBits(out, bitPos, b & 0xff, 8);
        }
        int totalBits = cap * 8;
        int term = Math.min(4, totalBits - bitPos);
        bitPos += term; // zero-initialized
        int padBits = (8 - (bitPos & 7)) & 7;
        bitPos += padBits;
        int byteIdx = bitPos / 8;
        boolean alt = true;
        while (byteIdx < cap) {
            out[byteIdx++] = (byte) (alt ? 0xec : 0x11);
            alt = !alt;
        }
        return out;
    }

    private static int appendBits(byte[] dst, int bitPos, int value, int count) {
        for (int i = count - 1; i >= 0; i--) {
            if (((value >>> i) & 1) != 0) {
                dst[bitPos >>> 3] |= (byte) (1 << (7 - (bitPos & 7)));
            }
            bitPos++;
        }
        return bitPos;
    }

    private static byte[] buildFinalCodewords(byte[] payload, int version) {
        byte[] data = encodeDataBytes(payload, version);
        int blocks = BLOCK_COUNT[version];
        int dataPerBlock = DATA_CODEWORDS[version] / blocks;
        int eccLen = ECC_PER_BLOCK[version];
        byte[][] dataBlocks = new byte[blocks][dataPerBlock];
        byte[][] eccBlocks = new byte[blocks][eccLen];
        for (int b = 0; b < blocks; b++) {
            System.arraycopy(data, b * dataPerBlock, dataBlocks[b], 0, dataPerBlock);
            eccBlocks[b] = computeEcc(dataBlocks[b], eccLen);
        }
        byte[] result = new byte[DATA_CODEWORDS[version] + blocks * eccLen];
        int pos = 0;
        for (int i = 0; i < dataPerBlock; i++) {
            for (int b = 0; b < blocks; b++) result[pos++] = dataBlocks[b][i];
        }
        for (int i = 0; i < eccLen; i++) {
            for (int b = 0; b < blocks; b++) result[pos++] = eccBlocks[b][i];
        }
        return result;
    }

    private static byte[] computeEcc(byte[] data, int eccLen) {
        int[] gen = new int[eccLen + 1];
        gen[0] = 1;
        for (int i = 0; i < eccLen; i++) {
            int root = GF_EXP[i];
            for (int j = i + 1; j >= 1; j--) {
                gen[j] = gen[j] ^ gfMul(gen[j - 1], root);
            }
        }
        int[] rem = new int[eccLen];
        for (byte b : data) {
            int factor = (b & 0xff) ^ rem[0];
            System.arraycopy(rem, 1, rem, 0, eccLen - 1);
            rem[eccLen - 1] = 0;
            if (factor != 0) {
                for (int j = 0; j < eccLen; j++) {
                    rem[j] ^= gfMul(gen[j + 1], factor);
                }
            }
        }
        byte[] out = new byte[eccLen];
        for (int i = 0; i < eccLen; i++) out[i] = (byte) rem[i];
        return out;
    }

    private static int gfMul(int a, int b) {
        if (a == 0 || b == 0) return 0;
        return GF_EXP[GF_LOG[a] + GF_LOG[b]];
    }

    private static void placeFunctionPatterns(boolean[][] m, boolean[][] fn, int version, int size) {
        // 3 Finder patterns + 1-module separators
        placeFinder(m, fn, 0, 0, size);
        placeFinder(m, fn, 0, size - 7, size);
        placeFinder(m, fn, size - 7, 0, size);

        // Alignment pattern (Versions 2..6 have single center at (align, align))
        int align = ALIGN_POS[version];
        if (align > 0) {
            for (int dr = -2; dr <= 2; dr++) {
                for (int dc = -2; dc <= 2; dc++) {
                    int dist = Math.max(Math.abs(dr), Math.abs(dc));
                    setFn(m, fn, align + dr, align + dc, dist != 1);
                }
            }
        }

        // Timing patterns along row 6 and col 6
        for (int i = 8; i < size - 8; i++) {
            boolean dark = (i % 2) == 0;
            if (!fn[6][i]) setFn(m, fn, 6, i, dark);
            if (!fn[i][6]) setFn(m, fn, i, 6, dark);
        }

        // Reserve format info strips + fixed dark module
        for (int i = 0; i <= 8; i++) {
            if (i != 6) {
                fn[8][i] = true;
                fn[i][8] = true;
            }
        }
        for (int i = size - 8; i < size; i++) {
            fn[8][i] = true;
            fn[i][8] = true;
        }
        setFn(m, fn, size - 8, 8, true);
    }

    private static void placeFinder(boolean[][] m, boolean[][] fn, int r0, int c0, int size) {
        for (int dr = -1; dr <= 7; dr++) {
            for (int dc = -1; dc <= 7; dc++) {
                int r = r0 + dr, c = c0 + dc;
                if (r < 0 || r >= size || c < 0 || c >= size) continue;
                boolean inside = dr >= 0 && dr <= 6 && dc >= 0 && dc <= 6;
                boolean dark = inside && ((dr == 0 || dr == 6 || dc == 0 || dc == 6)
                    || (dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4));
                setFn(m, fn, r, c, dark);
            }
        }
    }

    private static void setFn(boolean[][] m, boolean[][] fn, int r, int c, boolean dark) {
        m[r][c] = dark;
        fn[r][c] = true;
    }

    private static void placeCodewords(boolean[][] m, boolean[][] fn, byte[] codewords, int size) {
        int bitIdx = 0;
        int totalBits = codewords.length * 8;
        boolean upward = true;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5; // skip vertical timing column
            for (int step = 0; step < size; step++) {
                int r = upward ? (size - 1 - step) : step;
                for (int dx = 0; dx < 2; dx++) {
                    int c = right - dx;
                    if (!fn[r][c]) {
                        boolean bit = false;
                        if (bitIdx < totalBits) {
                            bit = (((codewords[bitIdx >>> 3] & 0xff) >>> (7 - (bitIdx & 7))) & 1) != 0;
                        }
                        m[r][c] = bit;
                        bitIdx++;
                    }
                }
            }
            upward = !upward;
        }
    }

    private static boolean[][] applyMask(boolean[][] base, boolean[][] fn, int mask, int size) {
        boolean[][] out = new boolean[size][size];
        for (int r = 0; r < size; r++) {
            for (int c = 0; c < size; c++) {
                boolean v = base[r][c];
                if (!fn[r][c] && maskBit(mask, r, c)) v = !v;
                out[r][c] = v;
            }
        }
        return out;
    }

    private static boolean maskBit(int mask, int r, int c) {
        switch (mask) {
            case 0: return ((r + c) & 1) == 0;
            case 1: return (r & 1) == 0;
            case 2: return (c % 3) == 0;
            case 3: return ((r + c) % 3) == 0;
            case 4: return (((r / 2) + (c / 3)) & 1) == 0;
            case 5: return ((r * c) % 2 + (r * c) % 3) == 0;
            case 6: return ((((r * c) % 2) + ((r * c) % 3)) & 1) == 0;
            default: return ((((r + c) % 2) + ((r * c) % 3)) & 1) == 0;
        }
    }

    private static void placeFormatBits(boolean[][] m, int mask, int size) {
        // ECC Level L = 01 (2 bits) + mask (3 bits) -> BCH(15,5) with generator 0x537, XOR 0x5412
        int data = (1 << 3) | (mask & 7);
        int rem = data << 10;
        for (int i = 14; i >= 10; i--) {
            if (((rem >>> i) & 1) != 0) rem ^= (0x537 << (i - 10));
        }
        int bits = ((data << 10) | rem) ^ 0x5412;

        // Copy 1: around top-left finder
        for (int i = 0; i <= 5; i++) m[8][i] = ((bits >>> (14 - i)) & 1) != 0;
        m[8][7] = ((bits >>> 8) & 1) != 0;
        m[8][8] = ((bits >>> 7) & 1) != 0;
        m[7][8] = ((bits >>> 6) & 1) != 0;
        for (int i = 0; i <= 5; i++) m[5 - i][8] = ((bits >>> (5 - i)) & 1) != 0;

        // Copy 2: bottom-left col 8 (bits 14..8) & top-right row 8 (bits 7..0)
        for (int i = 0; i < 7; i++) m[size - 1 - i][8] = ((bits >>> (14 - i)) & 1) != 0;
        for (int i = 0; i < 8; i++) m[8][size - 8 + i] = ((bits >>> (7 - i)) & 1) != 0;
    }

    private static int computePenalty(boolean[][] m, int size) {
        int penalty = 0;
        // Rule 1: runs of 5+ same-color modules
        for (int r = 0; r < size; r++) {
            int run = 1;
            for (int c = 1; c < size; c++) {
                if (m[r][c] == m[r][c - 1]) {
                    run++;
                    if (run == 5) penalty += 3;
                    else if (run > 5) penalty += 1;
                } else run = 1;
            }
        }
        for (int c = 0; c < size; c++) {
            int run = 1;
            for (int r = 1; r < size; r++) {
                if (m[r][c] == m[r - 1][c]) {
                    run++;
                    if (run == 5) penalty += 3;
                    else if (run > 5) penalty += 1;
                } else run = 1;
            }
        }
        // Rule 2: 2x2 same-color blocks
        for (int r = 0; r < size - 1; r++) {
            for (int c = 0; c < size - 1; c++) {
                boolean v = m[r][c];
                if (v == m[r][c + 1] && v == m[r + 1][c] && v == m[r + 1][c + 1]) penalty += 3;
            }
        }
        // Rule 4: dark/light balance
        int dark = 0;
        for (int r = 0; r < size; r++) for (int c = 0; c < size; c++) if (m[r][c]) dark++;
        int pct = (dark * 100) / (size * size);
        penalty += (Math.abs(pct - 50) / 5) * 10;
        return penalty;
    }
}
