package app.duewell.ledger;

import java.nio.charset.StandardCharsets;

/**
 * Pure-Java ISO/IEC 18004 QR Code encoder (Byte mode, EC Level M, Versions 1-10).
 * Supports payloads up to 213 UTF-8 bytes with Reed-Solomon ECC, multi-block
 * interleaving, optimal 4-rule mask selection, and zero external dependencies.
 */
final class QrCode {
    final int size;
    final int version;
    private final boolean[][] modules;
    private final boolean[][] isFunction;

    // Version 1..10 specs for EC Level M (index = version).
    // totalCodewords, ecPerBlock, numBlocksGroup1, dataPerBlockGroup1, numBlocksGroup2, dataPerBlockGroup2
    private static final int[][] ECC_M = {
        null,
        {  26, 10, 1, 16, 0,  0}, // V1:  16 data bytes
        {  44, 16, 1, 28, 0,  0}, // V2:  28 data bytes
        {  70, 26, 1, 44, 0,  0}, // V3:  44 data bytes
        { 100, 18, 2, 32, 0,  0}, // V4:  64 data bytes
        { 134, 24, 2, 43, 0,  0}, // V5:  86 data bytes
        { 172, 16, 4, 27, 0,  0}, // V6: 108 data bytes
        { 196, 18, 4, 31, 0,  0}, // V7: 124 data bytes
        { 242, 22, 2, 38, 2, 39}, // V8: 154 data bytes
        { 292, 22, 3, 36, 2, 37}, // V9: 182 data bytes
        { 346, 26, 4, 43, 1, 44}  // V10: 216 data bytes (213 payload bytes)
    };

    private static final int[][] ALIGN_POS = {
        null,
        {},
        {6, 18},
        {6, 22},
        {6, 26},
        {6, 30},
        {6, 34},
        {6, 22, 38},
        {6, 24, 42},
        {6, 26, 46},
        {6, 28, 50}
    };

    // EC Level M format indicator bits = 00.
    private static final int EC_M_FORMAT_BITS = 0;

    private static final int[] EXP = new int[512];
    private static final int[] LOG = new int[256];

    static {
        int v = 1;
        for (int i = 0; i < 255; i++) {
            EXP[i] = v;
            EXP[i + 255] = v;
            LOG[v] = i;
            v <<= 1;
            if ((v & 0x100) != 0) v ^= 0x11D;
        }
    }

    static QrCode encodeText(String text) {
        if (text == null) throw new IllegalArgumentException("QR text is required.");
        byte[] payload = text.getBytes(StandardCharsets.UTF_8);
        return encodeBytes(payload);
    }

    static QrCode encodeBytes(byte[] payload) {
        int version = pickVersion(payload.length);
        byte[] dataCodewords = encodeDataCodewords(payload, version);
        byte[] allCodewords = addEccAndInterleave(dataCodewords, version);
        return new QrCode(version, allCodewords);
    }

    private static int pickVersion(int byteLen) {
        for (int v = 1; v <= 10; v++) {
            int[] spec = ECC_M[v];
            int capacityBytes = spec[2] * spec[3] + spec[4] * spec[5];
            int headerBits = 4 + (v <= 9 ? 8 : 16);
            int maxPayload = (capacityBytes * 8 - headerBits) / 8;
            if (byteLen <= maxPayload) return v;
        }
        throw new IllegalArgumentException("QR payload is too long (" + byteLen + " bytes; max 213).");
    }

    private static byte[] encodeDataCodewords(byte[] payload, int version) {
        int[] spec = ECC_M[version];
        int capacityBytes = spec[2] * spec[3] + spec[4] * spec[5];
        int capacityBits = capacityBytes * 8;
        BitWriter bits = new BitWriter(capacityBits);

        // Mode indicator: Byte mode = 0100
        bits.append(0b0100, 4);
        // Character count indicator: 8 bits for V1-9, 16 bits for V10+
        bits.append(payload.length, version <= 9 ? 8 : 16);
        for (byte b : payload) bits.append(b & 0xFF, 8);

        // Terminator (up to 4 zero bits)
        int terminator = Math.min(4, capacityBits - bits.length);
        bits.append(0, terminator);

        // Byte-align
        int rem = bits.length % 8;
        if (rem != 0) bits.append(0, 8 - rem);

        // Pad codewords alternating 0xEC, 0x11
        int padIndex = 0;
        while (bits.length < capacityBits) {
            bits.append((padIndex++ % 2 == 0) ? 0xEC : 0x11, 8);
        }
        return bits.toBytes();
    }

    private static byte[] addEccAndInterleave(byte[] data, int version) {
        int[] spec = ECC_M[version];
        int totalCodewords = spec[0];
        int ecLen = spec[1];
        int g1Blocks = spec[2], g1Data = spec[3];
        int g2Blocks = spec[4], g2Data = spec[5];
        int totalBlocks = g1Blocks + g2Blocks;
        int maxDataLen = Math.max(g1Data, g2Data);

        byte[][] dataBlocks = new byte[totalBlocks][];
        byte[][] ecBlocks = new byte[totalBlocks][];
        int[] generator = rsGenerator(ecLen);

        int offset = 0;
        for (int b = 0; b < totalBlocks; b++) {
            int len = b < g1Blocks ? g1Data : g2Data;
            byte[] block = new byte[len];
            System.arraycopy(data, offset, block, 0, len);
            offset += len;
            dataBlocks[b] = block;
            ecBlocks[b] = rsCompute(block, generator, ecLen);
        }

        byte[] result = new byte[totalCodewords];
        int pos = 0;
        for (int i = 0; i < maxDataLen; i++) {
            for (int b = 0; b < totalBlocks; b++) {
                if (i < dataBlocks[b].length) result[pos++] = dataBlocks[b][i];
            }
        }
        for (int i = 0; i < ecLen; i++) {
            for (int b = 0; b < totalBlocks; b++) {
                result[pos++] = ecBlocks[b][i];
            }
        }
        return result;
    }

    private static int gfMul(int a, int b) {
        if (a == 0 || b == 0) return 0;
        return EXP[LOG[a] + LOG[b]];
    }

    private static int[] rsGenerator(int degree) {
        // Generator polynomial in descending degree order, leading coefficient 1 omitted -> length degree
        int[] poly = new int[degree + 1];
        poly[0] = 1;
        int curDeg = 0;
        for (int i = 0; i < degree; i++) {
            int root = EXP[i];
            for (int j = curDeg; j >= 0; j--) {
                poly[j + 1] ^= gfMul(poly[j], root);
            }
            curDeg++;
        }
        return poly;
    }

    private static byte[] rsCompute(byte[] data, int[] gen, int ecLen) {
        int[] rem = new int[ecLen];
        for (byte datum : data) {
            int factor = (datum & 0xFF) ^ rem[0];
            System.arraycopy(rem, 1, rem, 0, ecLen - 1);
            rem[ecLen - 1] = 0;
            if (factor != 0) {
                for (int j = 0; j < ecLen; j++) {
                    rem[j] ^= gfMul(gen[j + 1], factor);
                }
            }
        }
        byte[] ec = new byte[ecLen];
        for (int i = 0; i < ecLen; i++) ec[i] = (byte) rem[i];
        return ec;
    }

    private QrCode(int version, byte[] codewords) {
        this.version = version;
        this.size = version * 4 + 17;
        this.modules = new boolean[size][size];
        this.isFunction = new boolean[size][size];

        drawFunctionPatterns();
        drawCodewords(codewords);

        int bestMask = 0;
        int bestPenalty = Integer.MAX_VALUE;
        for (int mask = 0; mask < 8; mask++) {
            applyMask(mask);
            drawFormatBits(mask);
            int penalty = computePenalty();
            if (penalty < bestPenalty) {
                bestPenalty = penalty;
                bestMask = mask;
            }
            applyMask(mask); // XOR toggles back cleanly
        }
        applyMask(bestMask);
        drawFormatBits(bestMask);
    }

    boolean get(int x, int y) {
        return x >= 0 && y >= 0 && x < size && y < size && modules[y][x];
    }

    private void setFunc(int x, int y, boolean dark) {
        modules[y][x] = dark;
        isFunction[y][x] = true;
    }

    private void drawFunctionPatterns() {
        // Timing patterns
        for (int i = 0; i < size; i++) {
            setFunc(6, i, i % 2 == 0);
            setFunc(i, 6, i % 2 == 0);
        }

        // Finder patterns + separators
        drawFinder(3, 3);
        drawFinder(size - 4, 3);
        drawFinder(3, size - 4);

        // Alignment patterns
        int[] pos = ALIGN_POS[version];
        for (int i = 0; i < pos.length; i++) {
            for (int j = 0; j < pos.length; j++) {
                boolean isFinderCorner = (i == 0 && j == 0)
                    || (i == 0 && j == pos.length - 1)
                    || (i == pos.length - 1 && j == 0);
                if (!isFinderCorner) drawAlignment(pos[i], pos[j]);
            }
        }

        // Reserve format info strips
        drawFormatBits(0);
        // Dark module
        setFunc(8, 4 * version + 9, true);

        // Version info (V7+)
        if (version >= 7) drawVersionBits();
    }

    private void drawFinder(int cx, int cy) {
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                int x = cx + dx, y = cy + dy;
                if (x < 0 || y < 0 || x >= size || y >= size) continue;
                int dist = Math.max(Math.abs(dx), Math.abs(dy));
                setFunc(x, y, dist != 2 && dist != 4);
            }
        }
    }

    private void drawAlignment(int cx, int cy) {
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                setFunc(cx + dx, cy + dy, Math.max(Math.abs(dx), Math.abs(dy)) != 1);
            }
        }
    }

    private void drawFormatBits(int mask) {
        int data = (EC_M_FORMAT_BITS << 3) | mask;
        int rem = data;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ (((rem >>> 9) & 1) * 0x537);
        int bits = ((data << 10) | rem) ^ 0x5412;

        // First copy (around top-left finder)
        for (int i = 0; i <= 5; i++) setFunc(8, i, ((bits >>> i) & 1) != 0);
        setFunc(8, 7, ((bits >>> 6) & 1) != 0);
        setFunc(8, 8, ((bits >>> 7) & 1) != 0);
        setFunc(7, 8, ((bits >>> 8) & 1) != 0);
        for (int i = 9; i < 15; i++) setFunc(14 - i, 8, ((bits >>> i) & 1) != 0);

        // Second copy (bottom-left and top-right)
        for (int i = 0; i < 8; i++) setFunc(size - 1 - i, 8, ((bits >>> i) & 1) != 0);
        for (int i = 8; i < 15; i++) setFunc(8, size - 15 + i, ((bits >>> i) & 1) != 0);
    }

    private void drawVersionBits() {
        int rem = version;
        for (int i = 0; i < 12; i++) rem = (rem << 1) ^ (((rem >>> 11) & 1) * 0x1F25);
        int bits = (version << 12) | rem;
        for (int i = 0; i < 18; i++) {
            boolean dark = ((bits >>> i) & 1) != 0;
            int a = size - 11 + i % 3;
            int b = i / 3;
            setFunc(a, b, dark);
            setFunc(b, a, dark);
        }
    }

    private void drawCodewords(byte[] codewords) {
        int bitIndex = 0;
        int totalBits = codewords.length * 8;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5; // skip vertical timing column
            for (int vert = 0; vert < size; vert++) {
                boolean upward = ((right + 1) & 2) == 0;
                int y = upward ? size - 1 - vert : vert;
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    if (!isFunction[y][x]) {
                        boolean dark = false;
                        if (bitIndex < totalBits) {
                            dark = ((codewords[bitIndex >>> 3] >>> (7 - (bitIndex & 7))) & 1) != 0;
                            bitIndex++;
                        }
                        modules[y][x] = dark;
                    }
                }
            }
        }
    }

    private void applyMask(int mask) {
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (isFunction[y][x]) continue;
                boolean invert;
                switch (mask) {
                    case 0: invert = (x + y) % 2 == 0; break;
                    case 1: invert = y % 2 == 0; break;
                    case 2: invert = x % 3 == 0; break;
                    case 3: invert = (x + y) % 3 == 0; break;
                    case 4: invert = (x / 3 + y / 2) % 2 == 0; break;
                    case 5: invert = ((x * y) % 2 + (x * y) % 3) == 0; break;
                    case 6: invert = ((x * y) % 2 + (x * y) % 3) % 2 == 0; break;
                    case 7: invert = ((x + y) % 2 + (x * y) % 3) % 2 == 0; break;
                    default: throw new IllegalArgumentException();
                }
                if (invert) modules[y][x] = !modules[y][x];
            }
        }
    }

    private int computePenalty() {
        int penalty = 0;
        // Rule 1: runs of 5+ identical modules in rows/cols
        for (int y = 0; y < size; y++) {
            int run = 1;
            for (int x = 1; x < size; x++) {
                if (modules[y][x] == modules[y][x - 1]) {
                    run++;
                    if (run == 5) penalty += 3;
                    else if (run > 5) penalty++;
                } else run = 1;
            }
        }
        for (int x = 0; x < size; x++) {
            int run = 1;
            for (int y = 1; y < size; y++) {
                if (modules[y][x] == modules[y - 1][x]) {
                    run++;
                    if (run == 5) penalty += 3;
                    else if (run > 5) penalty++;
                } else run = 1;
            }
        }
        // Rule 2: 2x2 solid blocks
        for (int y = 0; y < size - 1; y++) {
            for (int x = 0; x < size - 1; x++) {
                boolean c = modules[y][x];
                if (c == modules[y][x + 1] && c == modules[y + 1][x] && c == modules[y + 1][x + 1]) {
                    penalty += 3;
                }
            }
        }
        // Rule 3: finder-like 1:1:3:1:1 patterns preceded or followed by 4 light modules
        for (int y = 0; y < size; y++) {
            for (int x = 0; x <= size - 11; x++) {
                if (hasFinderPatternRow(y, x)) penalty += 40;
            }
        }
        for (int x = 0; x < size; x++) {
            for (int y = 0; y <= size - 11; y++) {
                if (hasFinderPatternCol(x, y)) penalty += 40;
            }
        }
        // Rule 4: dark ratio balance
        int dark = 0;
        int total = size * size;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (modules[y][x]) dark++;
            }
        }
        int k = Math.abs(dark * 20 - total * 10) / total;
        penalty += k * 10;
        return penalty;
    }

    private boolean hasFinderPatternRow(int y, int x) {
        boolean a = modules[y][x] && !modules[y][x + 1] && modules[y][x + 2] && modules[y][x + 3] && modules[y][x + 4]
            && !modules[y][x + 5] && modules[y][x + 6] && !modules[y][x + 7] && !modules[y][x + 8] && !modules[y][x + 9] && !modules[y][x + 10];
        boolean b = !modules[y][x] && !modules[y][x + 1] && !modules[y][x + 2] && !modules[y][x + 3] && modules[y][x + 4]
            && !modules[y][x + 5] && modules[y][x + 6] && modules[y][x + 7] && modules[y][x + 8] && !modules[y][x + 9] && modules[y][x + 10];
        return a || b;
    }

    private boolean hasFinderPatternCol(int x, int y) {
        boolean a = modules[y][x] && !modules[y + 1][x] && modules[y + 2][x] && modules[y + 3][x] && modules[y + 4][x]
            && !modules[y + 5][x] && modules[y + 6][x] && !modules[y + 7][x] && !modules[y + 8][x] && !modules[y + 9][x] && !modules[y + 10][x];
        boolean b = !modules[y][x] && !modules[y + 1][x] && !modules[y + 2][x] && !modules[y + 3][x] && modules[y + 4][x]
            && !modules[y + 5][x] && modules[y + 6][x] && modules[y + 7][x] && modules[y + 8][x] && !modules[y + 9][x] && modules[y + 10][x];
        return a || b;
    }

    /** Returns ASCII grid string useful for unit tests and verification. */
    String toAscii() {
        StringBuilder sb = new StringBuilder();
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) sb.append(modules[y][x] ? '#' : '.');
            if (y < size - 1) sb.append('\n');
        }
        return sb.toString();
    }

    private static final class BitWriter {
        final byte[] buf;
        int length;

        BitWriter(int capacityBits) {
            this.buf = new byte[(capacityBits + 7) / 8];
        }

        void append(int val, int numBits) {
            for (int i = numBits - 1; i >= 0; i--) {
                if (((val >>> i) & 1) != 0) {
                    buf[length >>> 3] |= (byte) (1 << (7 - (length & 7)));
                }
                length++;
            }
        }

        byte[] toBytes() {
            return buf;
        }
    }
}
