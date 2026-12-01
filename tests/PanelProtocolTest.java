package cn.xybcm.eslpanel;

import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

/** Run cn.xybcm.eslpanel.PanelProtocolTest after compiling this file and PanelProtocol.java. */
public final class PanelProtocolTest {
    private static final int W = 320;
    private static final int H = 240;

    public static void main(String[] args) {
        short[] image = gradient();
        testAuthAndStatus();
        testOriginalAndRectangle(image);
        testIndexed();
        testTiles(image);
        testOffline(image);
        testBoot();
        testInvalid(image);
        System.out.println("PanelProtocolTest passed");
    }

    private static short[] gradient() {
        short[] image = new short[W * H];
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                image[y * W + x] = (short) (3 * x + 401 * y);
            }
        }
        return image;
    }

    private static void testAuthAndStatus() {
        bytes("00 2A 00", PanelProtocol.auth("0042"));
        bytes("00 0F 27", PanelProtocol.auth("9999"));
        bytes("00 00 00", PanelProtocol.auth("0000"));
        PanelProtocol.Status status = PanelProtocol.status(hex("01 01 02 00 00 00 00 01 34 12 FF FF"));
        check(status != null && status.result == 1 && status.id == 0x1234 && status.index == 0xffff
                && "02:00:00:00:00:01".equals(status.boardId), "rectangle status");
        status = PanelProtocol.status(hex("01 02 00 01 02 03 04 05 FF FF 2B 01"));
        check(status != null && status.result == 2 && status.id == 65535 && status.index == 299
                && "00:01:02:03:04:05".equals(status.boardId), "tile status");
        status = PanelProtocol.status(hex("01 00 00 00 00 00 00 00 00 00 00 00"));
        check(status != null && status.result == 0, "idle status");
        check(PanelProtocol.status(hex("02 01 02 00 00 00 00 01 34 12 FF FF")) == null, "version");
        check(PanelProtocol.status(hex("01 03 02 00 00 00 00 01 34 12 FF FF")) == null, "result");
        check(PanelProtocol.status(null) == null && PanelProtocol.status(new byte[11]) == null
                && PanelProtocol.status(new byte[13]) == null, "bad status length");
    }

    private static void testOriginalAndRectangle(short[] image) {
        byte[] rgb = PanelProtocol.rgbBytes(image);
        check(rgb.length == 153600, "original length");
        bytes("00 00 00 03 00 06 00 09", Arrays.copyOf(rgb, 8));
        check(be16(rgb, 640) == 401, "original orientation");
        List<byte[]> packets = PanelProtocol.rectangle(image, 7, 2, 0x1234, 247);
        bytes("A2 34 12 E7 00 00 00 02 00 40 01 00 00 00 00 7A 0B 73 13 0C 88 0A F7",
                Arrays.copyOf(packets.get(0), 23));
        bytes("A1 34 12 E1 00", Arrays.copyOf(packets.get(1), 5));
        byte[] nativeRgb = rectBody(packets, 0x1234, 1280, 244);
        for (int x = 0; x < W; x++) {
            check(be16(nativeRgb, 4 * x) == 3 * x + 8 * 401, "raw bottom row");
            check(be16(nativeRgb, 4 * x + 2) == 3 * x + 7 * 401, "raw top row");
        }
        packets = PanelProtocol.rectangle(image, 234, 6, 1, 20);
        check(packets.get(0).length == 20 && le16(packets.get(0), 3) == 0, "raw edge");
        rectBody(packets, 1, 3840, 20);
    }

    private static void testIndexed() {
        short[] image = new short[W * H];
        int[] colors = {0xf800, 0x07e0, 0x001f, 0xffff};
        for (int i = 0; i < image.length; i++) image[i] = (short) colors[i & 3];
        for (int x = 0; x < W; x++) {
            image[11 * W + x] = (short) colors[x & 3];
            image[12 * W + x] = (short) colors[(x + 1) & 3];
        }
        List<byte[]> packets = PanelProtocol.rectangle(PanelProtocol.indexImage(image), 11, 2, 0xbeef, 31);
        bytes("A5 EF BE E3 00 00 00 02 00 40 01 00 00 00 00 2A B1 54 D8 F8 00 07 E0 00 1F FF FF 49 E3 49 E3",
                packets.get(0));
        check(packets.size() == 7 && packets.get(6).length == 31, "exactly full rect fragments");
        byte[] body = rectBody(packets, 0xbeef, 168, 31);
        for (int x = 0; x < W; x++) {
            check(indexedPixel(body, 2 * x) == colors[(x + 1) & 3], "A5 native bottom row");
            check(indexedPixel(body, 2 * x + 1) == colors[x & 3], "A5 native top row");
        }

        for (int x = 0; x < W; x++) {
            image[13 * W + x] = (short) (0xf800 + (x < 316 ? 0 : x - 315));
        }
        short[] original = image.clone();
        PanelProtocol.IndexedImage indexed = PanelProtocol.indexImage(image);
        byte[] first = rectBody(PanelProtocol.rectangle(indexed, 0, 13, 1, 244), 1, 1048, 244);
        byte[] second = rectBody(PanelProtocol.rectangle(indexed, 13, 1, 2, 20), 2, 88, 20);
        check(Arrays.equals(Arrays.copyOf(first, 8), Arrays.copyOf(second, 8)), "global A5 palette");
        // Red is shared across the strip boundary, while the neighboring colors are different.
        check(indexedPixel(first, 3 * 13) == indexedPixel(second, 3), "same source color across strips");
        check(Arrays.equals(second, rectBody(PanelProtocol.rectangle(indexed, 13, 1, 3, 244), 3, 88, 244)),
                "A5 retry and packet size preserve quantized pixels");
        check(Arrays.equals(original, image), "quantization preserves original preview pixels");
        check(be16(PanelProtocol.rgbBytes(image), 2 * (13 * W + 319)) == 0xf804, "preview RGB565");
        rectBody(PanelProtocol.rectangle(PanelProtocol.indexImage(gradient()), 189, 51, 2, 244), 2, 4088, 244);
    }

    private static void testTiles(short[] image) {
        List<byte[]> packets = PanelProtocol.tile(image, 16, 0xabcd, 244);
        bytes("A1 10 00 CD AB 00 00 5F FD 00 5D 7F 5B EE 5A 5D", Arrays.copyOf(packets.get(0), 16));
        check(packets.size() == 3 && packets.get(2).length == 54, "244-byte tile fragments");
        byte[] body = tileBody(packets, 16, 0xabcd, 0xfd5f, 244);
        for (int i = 0; i < 256; i++) {
            check(be16(body, 2 * i) == ((i / 16 + 16) * 3 + (223 - i % 16) * 401) % 65536,
                    "tile rotation");
        }
        packets = PanelProtocol.tile(image, 16, 0xabcd, 20);
        check(packets.size() == 52 && packets.get(51).length == 12, "20-byte tile fragments");
        check(Arrays.equals(body, tileBody(packets, 16, 0xabcd, 0xfd5f, 20)), "tile payload across MTUs");
        packets = PanelProtocol.tile(image, 16, 0xabcd, 138);
        check(packets.size() == 4 && packets.get(3).length == 138, "exactly full tile fragments");
        check(Arrays.equals(body, tileBody(packets, 16, 0xabcd, 0xfd5f, 138)), "full tile payload");
    }

    private static byte[] tileBody(List<byte[]> packets, int index, int id, int crc, int limit) {
        int offset = 0;
        byte[] body = new byte[512];
        for (byte[] packet : packets) {
            check(packet.length == 10 + Math.min(limit - 10, body.length - offset)
                    && packet.length > 10, "tile packet size");
            check(u8(packet[0]) == 0xa1 && le16(packet, 1) == index && le16(packet, 3) == id
                    && le16(packet, 5) == offset && le16(packet, 7) == crc && packet[9] == 0,
                    "tile header");
            System.arraycopy(packet, 10, body, offset, packet.length - 10);
            offset += packet.length - 10;
        }
        check(offset == body.length, "tile coverage");
        return body;
    }

    private static byte[] rectBody(List<byte[]> packets, int id, int size, int limit) {
        int offset = 0;
        byte[] body = new byte[size];
        for (int n = 0; n < packets.size(); n++) {
            byte[] packet = packets.get(n);
            int header = n == 0 ? 19 : 5;
            check(le16(packet, 1) == id, "rectangle id");
            check(packet.length == header + Math.min(size - offset, limit - header)
                    && packet.length > header, "rectangle packet size");
            if (n != 0) {
                check(u8(packet[0]) == 0xa1 && le16(packet, 3) == offset, "rectangle continuation");
            }
            System.arraycopy(packet, header, body, offset, packet.length - header);
            offset += packet.length - header;
        }
        check(offset == size, "rectangle coverage");
        return body;
    }

    private static void testOffline(short[] image) {
        byte[] snapshot = PanelProtocol.rgbBytes(image);
        Iterable<byte[]> upload = PanelProtocol.offline(image, 244);
        int second = image[1];
        image[1] = 0;
        Iterator<byte[]> stream = upload.iterator();
        byte[] begin = stream.next();
        bytes("10 00 58 02 00 08 2D F3 0B", begin);
        begin[0] = 0;
        bytes("10 00 58 02 00 08 2D F3 0B", upload.iterator().next());
        int dataCount = offlineBody(stream, snapshot, 244);
        check(dataCount == 643, "offline fragment count at 244");
        image[1] = (short) second;
        stream = PanelProtocol.offline(image, 205).iterator();
        bytes("10 00 58 02 00 08 2D F3 0B", stream.next());
        check(offlineBody(stream, snapshot, 205) == 768, "exactly full offline fragments");
    }

    private static int offlineBody(Iterator<byte[]> stream, byte[] snapshot, int limit) {
        for (int i = 0; i < 38; i++) {
            check(Arrays.equals(new byte[] {0x11, (byte) i}, stream.next()), "erase sector " + i);
        }
        int count = 0;
        for (int offset = 0; offset < snapshot.length; count++) {
            byte[] packet = stream.next();
            int length = Math.min(limit - 5, snapshot.length - offset);
            check(packet.length == 5 + length && packet[0] == 0x12 && le32(packet, 1) == offset,
                    "offline data header " + count);
            for (int i = 0; i < length; i++) {
                check(packet[5 + i] == snapshot[offset + i], "offline data");
            }
            offset += length;
        }
        bytes("13", stream.next());
        expectEnd(stream);
        return count;
    }

    private static void testBoot() {
        Iterator<byte[]> stream = PanelProtocol.boot(1500, 20).iterator();
        bytes("01 02 16 00 87 38 F3 D7", stream.next());
        bytes("02 00", stream.next());
        bytes("03 00 00 DC 05 20 20 20 20 20 20 20 20 20 20 20 20 20 20 20", stream.next());
        bytes("03 11 00 20 20 20 20 20", stream.next());
        bytes("04", stream.next());
        expectEnd(stream);

        stream = PanelProtocol.boot(1500, 14).iterator();
        bytes("01 02 16 00 87 38 F3 D7", stream.next());
        bytes("02 00", stream.next());
        bytes("03 00 00 DC 05 20 20 20 20 20 20 20 20 20", stream.next());
        bytes("03 0B 00 20 20 20 20 20 20 20 20 20 20 20", stream.next());
        bytes("04", stream.next());
        expectEnd(stream);

        stream = PanelProtocol.boot(0, 244).iterator();
        stream.next();
        stream.next();
        check(le16(stream.next(), 3) == 0, "boot lower edge");
        stream = PanelProtocol.boot(10000, 244).iterator();
        stream.next();
        stream.next();
        check(le16(stream.next(), 3) == 10000, "boot upper edge");
    }

    private static void testInvalid(short[] image) {
        invalid(() -> PanelProtocol.rgbBytes(new short[0]));
        invalid(() -> PanelProtocol.auth("４１２３"));
        invalid(() -> PanelProtocol.auth("+123"));
        invalid(() -> PanelProtocol.auth("42"));
        invalid(() -> PanelProtocol.rectangle(image, 0, 7, 1, 244));
        PanelProtocol.IndexedImage indexed = PanelProtocol.indexImage(image);
        invalid(() -> PanelProtocol.rectangle(indexed, 0, 52, 1, 244));
        invalid(() -> PanelProtocol.rectangle(indexed, 239, 2, 1, 244));
        invalid(() -> PanelProtocol.rectangle(image, 0, 0, 1, 244));
        invalid(() -> PanelProtocol.rectangle(image, 0, 1, 0, 244));
        invalid(() -> PanelProtocol.rectangle(image, 0, 1, 1, 19));
        invalid(() -> PanelProtocol.tile(image, 300, 1, 244));
        invalid(() -> PanelProtocol.tile(image, 0, 65536, 244));
        invalid(() -> PanelProtocol.tile(image, 0, 1, 10));
        invalid(() -> PanelProtocol.offline(image, 8));
        invalid(() -> PanelProtocol.boot(-1, 20));
        invalid(() -> PanelProtocol.boot(10001, 20));
        invalid(() -> PanelProtocol.boot(1500, 7));
    }

    private static int indexedPixel(byte[] body, int index) {
        int code = (u8(body[8 + index / 4]) >>> (6 - 2 * (index % 4))) & 3;
        return be16(body, code * 2);
    }

    private static int u8(byte b) {
        return b & 0xff;
    }

    private static int be16(byte[] data, int at) {
        return (u8(data[at]) << 8) | u8(data[at + 1]);
    }

    private static int le16(byte[] data, int at) {
        return u8(data[at]) | (u8(data[at + 1]) << 8);
    }

    private static int le32(byte[] data, int at) {
        return le16(data, at) | (le16(data, at + 2) << 16);
    }

    private static byte[] hex(String vector) {
        String[] words = vector.split(" ");
        byte[] bytes = new byte[words.length];
        for (int i = 0; i < words.length; i++) {
            bytes[i] = (byte) Integer.parseInt(words[i], 16);
        }
        return bytes;
    }

    private static void bytes(String expected, byte[] actual) {
        check(Arrays.equals(hex(expected), actual), "wire vector " + expected + ", got " + Arrays.toString(actual));
    }

    private static void invalid(Runnable action) {
        try {
            action.run();
            throw new AssertionError("expected invalid argument");
        } catch (IllegalArgumentException expected) {
            // Expected for malformed caller input.
        }
    }

    private static void expectEnd(Iterator<byte[]> stream) {
        check(!stream.hasNext(), "expected end of stream");
        try {
            stream.next();
            throw new AssertionError("expected exhausted iterator");
        } catch (NoSuchElementException expected) {
            // Expected Iterator behavior.
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
