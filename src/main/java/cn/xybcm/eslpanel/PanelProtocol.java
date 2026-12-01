package cn.xybcm.eslpanel;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.zip.CRC32;

/** Wire encoding for the 320×240 ESL-Panel dual-boot firmware. */
public final class PanelProtocol {
    public static final int WIDTH = 320;
    public static final int HEIGHT = 240;
    private static final int PIXELS = WIDTH * HEIGHT;
    private static final int VALUE_MAX = 244;
    private static final int RECT_MAX = 4096;
    private static final int RECT_HEADER = 19;
    private static final int TILE_HEADER = 10;
    private static final int ERASE_SECTORS = 38;
    private static final String HEX = "0123456789ABCDEF";

    private PanelProtocol() {}

    /** Big-endian RGB565 in landscape order, suitable for the original image. */
    public static byte[] rgbBytes(short[] landscape) {
        checkImage(landscape);
        byte[] body = new byte[PIXELS * 2];
        for (int i = 0; i < PIXELS; i++) {
            putBe16(body, 2 * i, landscape[i]);
        }
        return body;
    }

    public static List<byte[]> rectangle(short[] landscape, int y, int h, int id, int limit) {
        checkImage(landscape);
        return rectangle(landscape, null, y, h, id, limit);
    }

    public static List<byte[]> rectangle(IndexedImage image, int y, int h, int id, int limit) {
        return rectangle(null, image, y, h, id, limit);
    }

    private static List<byte[]> rectangle(short[] landscape, IndexedImage indexed, int y, int h,
                                          int id, int limit) {
        boolean fourColors = indexed != null;
        checkId(id);
        int value = valueLimit(limit, RECT_HEADER + 1);
        if (y < 0 || h <= 0 || y > HEIGHT - h) {
            throw new IllegalArgumentException("Landscape strip out of bounds");
        }
        int pixels = WIDTH * h;
        int size = fourColors ? 8 + pixels / 4 : pixels * 2;
        if (size > RECT_MAX) {
            throw new IllegalArgumentException("Rectangle payload exceeds 4096 bytes");
        }
        int xNative = HEIGHT - y - h;
        byte[] body = fourColors ? indexedStrip(indexed, y, h, size)
                : nativeRgb(landscape, xNative, 0, h, WIDTH);
        int firstSize = Math.min(value - RECT_HEADER, body.length);
        byte[] first = new byte[RECT_HEADER + firstSize];
        first[0] = (byte) (fourColors ? 0xA5 : 0xA2);
        putLe16(first, 1, id);
        putLe16(first, 3, xNative);
        putLe16(first, 5, 0);
        putLe16(first, 7, h);
        putLe16(first, 9, WIDTH);
        putLe32(first, 15, crc32(body));
        System.arraycopy(body, 0, first, RECT_HEADER, firstSize);
        List<byte[]> result = new ArrayList<>();
        result.add(first);
        for (int offset = firstSize; offset < body.length; offset += value - 5) {
            byte[] packet = fragment(0xA1, 5, body, offset, value);
            putLe16(packet, 1, id);
            putLe16(packet, 3, offset);
            result.add(packet);
        }
        return result;
    }

    /** Index is in the native 15-column by 20-row tile grid. */
    public static List<byte[]> tile(short[] landscape, int index, int id, int limit) {
        checkImage(landscape);
        checkId(id);
        int value = valueLimit(limit, TILE_HEADER + 1);
        if (index < 0 || index >= 300) {
            throw new IllegalArgumentException("Tile index out of bounds");
        }
        byte[] body = nativeRgb(landscape, (index % 15) * 16, (index / 15) * 16, 16, 16);
        int crc = crc16(body);
        List<byte[]> result = new ArrayList<>();
        for (int offset = 0; offset < body.length; offset += value - TILE_HEADER) {
            byte[] packet = fragment(0xA1, TILE_HEADER, body, offset, value);
            putLe16(packet, 1, index);
            putLe16(packet, 3, id);
            putLe16(packet, 5, offset);
            putLe16(packet, 7, crc);
            result.add(packet);
        }
        return result;
    }

    /** A repeatable snapshot of the Flash transaction with packets generated on demand. */
    public static Iterable<byte[]> offline(short[] landscape, int limit) {
        int value = valueLimit(limit, 9);
        byte[] body = rgbBytes(landscape);
        byte[] begin = new byte[9];
        begin[0] = 0x10;
        putLe32(begin, 1, body.length);
        putLe32(begin, 5, crc32(body));
        return flashPackets(body, value, begin, true);
    }

    public static Iterable<byte[]> boot(int ms, int limit) {
        int value = valueLimit(limit, 8);
        if (ms < 0 || ms > 10000) {
            throw new IllegalArgumentException("Boot duration must be between 0 and 10000 ms");
        }
        byte[] body = new byte[22];
        putLe16(body, 0, ms);
        Arrays.fill(body, 2, body.length, (byte) ' ');
        byte[] begin = {0x01, 0x02, 0x16, 0x00, 0, 0, 0, 0};
        putLe32(begin, 4, crc32(body));
        return flashPackets(body, value, begin, false);
    }

    public static byte[] auth(String code) {
        if (code == null || code.length() != 4) {
            throw new IllegalArgumentException("Authorization code must be four ASCII digits");
        }
        int number = 0;
        for (int i = 0; i < 4; i++) {
            char c = code.charAt(i);
            if (c < '0' || c > '9') {
                throw new IllegalArgumentException("Authorization code must be four ASCII digits");
            }
            number = number * 10 + c - '0';
        }
        return new byte[] {0, (byte) number, (byte) (number >>> 8)};
    }

    public static Status status(byte[] data) {
        if (data == null || data.length != 12 || data[0] != 1) {
            return null;
        }
        int result = data[1] & 0xff;
        if (result > 2) {
            return null;
        }
        StringBuilder boardId = new StringBuilder(17);
        for (int i = 2; i < 8; i++) {
            if (i > 2) {
                boardId.append(':');
            }
            int value = data[i] & 0xff;
            boardId.append(HEX.charAt(value >>> 4)).append(HEX.charAt(value & 15));
        }
        return new Status(result, getLe16(data, 8), getLe16(data, 10), boardId.toString());
    }

    public static final class Status {
        public final int result;
        public final int id;
        public final int index;
        public final String boardId;

        private Status(int result, int id, int index, String boardId) {
            this.result = result;
            this.id = id;
            this.index = index;
            this.boardId = boardId;
        }
    }

    private static byte[] nativeRgb(short[] image, int x, int y, int width, int height) {
        byte[] body = new byte[2 * width * height];
        int out = 0;
        for (int row = y; row < y + height; row++) {
            int source = (HEIGHT - 1 - x) * WIDTH + row;
            for (int col = 0; col < width; col++, source -= WIDTH, out += 2) {
                putBe16(body, out, image[source]);
            }
        }
        return body;
    }

    public static final class IndexedImage {
        private final int[] palette;
        private final byte[] indices;

        private IndexedImage(int[] palette, byte[] indices) {
            this.palette = palette;
            this.indices = indices;
        }

        int paletteColor(int index) {
            return palette[index];
        }

        int pixelIndex(int pixel) {
            return indices[pixel] & 0xff;
        }
    }

    /** Quantizes the full landscape image once before A5 rectangles are encoded. */
    public static IndexedImage indexImage(short[] image) {
        return indexImage(image, 4);
    }

    static IndexedImage indexImage16(short[] image) {
        return indexImage(image, 16);
    }

    private static IndexedImage indexImage(short[] image, int paletteSize) {
        checkImage(image);
        int[] counts = new int[1 << 16];
        int[] colors = new int[counts.length];
        int distinct = 0;
        for (short pixel : image) {
            int color = pixel & 0xffff;
            if (counts[color]++ == 0) {
                colors[distinct++] = color;
            }
        }

        int[] palette = new int[paletteSize];
        if (distinct <= palette.length) {
            System.arraycopy(colors, 0, palette, 0, distinct);
            Arrays.fill(palette, distinct, palette.length, palette[0]);
        } else {
            quantize(colors, distinct, counts, palette);
        }
        // Reuse the histogram as a color-to-index table, mapping each distinct color once.
        for (int i = 0; i < distinct; i++) {
            int color = colors[i] & 0xffff;
            counts[color] = nearest(color, palette);
        }
        byte[] indices = new byte[PIXELS];
        for (int i = 0; i < indices.length; i++) {
            indices[i] = (byte) counts[image[i] & 0xffff];
        }
        return new IndexedImage(palette, indices);
    }

    private static byte[] indexedStrip(IndexedImage image, int y, int h, int size) {
        byte[] result = new byte[size];
        for (int i = 0; i < image.palette.length; i++) {
            putBe16(result, 2 * i, image.palette[i]);
        }
        int pixel = 0;
        for (int x = 0; x < WIDTH; x++) {
            int source = (y + h - 1) * WIDTH + x;
            for (int row = 0; row < h; row++, source -= WIDTH, pixel++) {
                int index = image.indices[source];
                result[8 + pixel / 4] |= (byte) (index << (6 - 2 * (pixel & 3)));
            }
        }
        return result;
    }

    /** Weighted median cut over the full image's RGB565 histogram. */
    private static void quantize(int[] colors, int distinct, int[] counts, int[] palette) {
        ColorBox[] boxes = new ColorBox[palette.length];
        boxes[0] = new ColorBox(colors, counts, 0, distinct);
        for (int used = 1; used < boxes.length; used++) {
            int selected = 0;
            for (int i = 1; i < used; i++) {
                if (boxes[i].score > boxes[selected].score) {
                    selected = i;
                }
            }
            ColorBox box = boxes[selected];
            for (int i = box.start; i < box.end; i++) {
                int color = colors[i] & 0xffff;
                colors[i] = (component(color, box.channel) << 16) | color;
            }
            Arrays.sort(colors, box.start, box.end);
            int mid = box.start;
            int weight = 0;
            do {
                weight += counts[colors[mid++] & 0xffff];
            } while (mid < box.end - 1 && weight * 2 < box.weight);
            boxes[selected] = new ColorBox(colors, counts, box.start, mid);
            boxes[used] = new ColorBox(colors, counts, mid, box.end);
        }
        for (int i = 0; i < boxes.length; i++) {
            palette[i] = boxes[i].centroid;
        }
    }

    private static final class ColorBox {
        final int start;
        final int end;
        final int weight;
        final int channel;
        final int score;
        final int centroid;

        ColorBox(int[] colors, int[] counts, int start, int end) {
            this.start = start;
            this.end = end;
            int[] min = {31, 63, 31};
            int[] max = new int[3];
            int[] sum = new int[3];
            int total = 0;
            for (int i = start; i < end; i++) {
                int color = colors[i] & 0xffff;
                int count = counts[color];
                total += count;
                for (int c = 0; c < 3; c++) {
                    int value = component(color, c);
                    min[c] = Math.min(min[c], value);
                    max[c] = Math.max(max[c], value);
                    sum[c] += count * value;
                }
            }
            int widest = 0;
            int range = 0;
            for (int c = 0; c < 3; c++) {
                int span = (max[c] - min[c]) * (c == 1 ? 1 : 2);
                if (span > range) {
                    widest = c;
                    range = span;
                }
            }
            weight = total;
            channel = widest;
            score = range * total;
            int r = (sum[0] + total / 2) / total;
            int g = (sum[1] + total / 2) / total;
            int b = (sum[2] + total / 2) / total;
            centroid = (r << 11) | (g << 5) | b;
        }
    }

    private static int component(int color, int channel) {
        if (channel == 0) {
            return color >>> 11;
        }
        return channel == 1 ? (color >>> 5) & 63 : color & 31;
    }

    private static int nearest(int color, int[] palette) {
        int best = 0;
        int min = Integer.MAX_VALUE;
        for (int i = 0; i < palette.length; i++) {
            int candidate = palette[i];
            int r = component(color, 0) - component(candidate, 0);
            int g = component(color, 1) - component(candidate, 1);
            int b = component(color, 2) - component(candidate, 2);
            int distance = 4 * r * r + g * g + 4 * b * b;
            if (distance < min) {
                best = i;
                min = distance;
            }
        }
        return best;
    }

    private static Iterable<byte[]> flashPackets(byte[] body, int value, byte[] begin,
                                                 boolean offline) {
        return () -> new Iterator<byte[]>() {
            private int stage = -1;
            private int offset;
            private final int erases = offline ? ERASE_SECTORS : 1;

            @Override public boolean hasNext() {
                return stage <= erases;
            }

            @Override public byte[] next() {
                if (!hasNext()) {
                    throw new NoSuchElementException();
                }
                if (stage == -1) {
                    stage = 0;
                    return begin.clone();
                }
                if (stage < erases) {
                    return new byte[] {(byte) (offline ? 0x11 : 0x02), (byte) stage++};
                }
                if (offset == body.length) {
                    stage++;
                    return new byte[] {(byte) (offline ? 0x13 : 0x04)};
                }
                int header = offline ? 5 : 3;
                byte[] packet = fragment(offline ? 0x12 : 0x03, header, body, offset, value);
                if (offline) {
                    putLe32(packet, 1, offset);
                } else {
                    putLe16(packet, 1, offset);
                }
                offset += packet.length - header;
                return packet;
            }
        };
    }

    private static byte[] fragment(int opcode, int header, byte[] body, int offset, int limit) {
        int length = Math.min(limit - header, body.length - offset);
        byte[] packet = new byte[header + length];
        packet[0] = (byte) opcode;
        System.arraycopy(body, offset, packet, header, length);
        return packet;
    }

    private static int crc16(byte[] data) {
        int crc = 0xffff;
        for (byte value : data) {
            crc ^= (value & 0xff) << 8;
            for (int bit = 0; bit < 8; bit++) {
                crc = ((crc << 1) ^ ((crc & 0x8000) != 0 ? 0x1021 : 0)) & 0xffff;
            }
        }
        return crc;
    }

    private static long crc32(byte[] data) {
        CRC32 crc = new CRC32();
        crc.update(data, 0, data.length);
        return crc.getValue();
    }

    private static void checkImage(short[] image) {
        if (image == null || image.length != PIXELS) {
            throw new IllegalArgumentException("Expected a 320×240 RGB565 image");
        }
    }

    private static void checkId(int id) {
        if (id < 1 || id > 0xffff) {
            throw new IllegalArgumentException("Transfer ID must be between 1 and 65535");
        }
    }

    private static int valueLimit(int limit, int minimum) {
        if (limit < minimum) {
            throw new IllegalArgumentException("GATT value limit is too small");
        }
        return Math.min(limit, VALUE_MAX);
    }

    private static int getLe16(byte[] bytes, int offset) {
        return (bytes[offset] & 0xff) | ((bytes[offset + 1] & 0xff) << 8);
    }

    private static void putLe16(byte[] bytes, int offset, int value) {
        bytes[offset] = (byte) value;
        bytes[offset + 1] = (byte) (value >>> 8);
    }

    private static void putLe32(byte[] bytes, int offset, long value) {
        putLe16(bytes, offset, (int) value);
        putLe16(bytes, offset + 2, (int) (value >>> 16));
    }

    private static void putBe16(byte[] bytes, int offset, int value) {
        bytes[offset] = (byte) (value >>> 8);
        bytes[offset + 1] = (byte) value;
    }
}
