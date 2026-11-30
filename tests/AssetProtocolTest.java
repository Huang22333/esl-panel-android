import cn.xybcm.eslpanel.AssetProtocol;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.zip.CRC32;

/** Standalone wire tests; run with java AssetProtocolTest. */
public final class AssetProtocolTest {
    public static void main(String[] args) {
        capabilities();
        commands();
        transfers();
        reads();
        System.out.println("AssetProtocolTest OK");
    }

    private static void capabilities() {
        check(AssetProtocol.RGB == 1 && AssetProtocol.SPLASH == 2 && AssetProtocol.READBACK == 4
                && AssetProtocol.RENAME == 8 && AssetProtocol.READ_BOOT == 16 && AssetProtocol.ELI_LENGTH == 38444);
        AssetProtocol.Caps caps = AssetProtocol.version(bytes(1, 1, 31, 0, 1, 0, 0, 0));
        check(caps.major == 1 && caps.minor == 1 && caps.flags == 31 && caps.build == 1);
        caps = AssetProtocol.version(bytes(254, 201, 7, 128, 0x78, 0x56, 0x34, 0xf2));
        check(caps.major == 254 && caps.minor == 201 && caps.flags == 0x8007 && caps.build == 0xf2345678L);
        check(AssetProtocol.version(null) == null && AssetProtocol.version(new byte[9]) == null);
        check(AssetProtocol.legacyFlags(bytes(1, 1)) == 31);
        check(AssetProtocol.legacyFlags(bytes(1, 0)) == 28);
        for (byte[] bad : new byte[][] {null, bytes(1), bytes(2, 1), bytes(1, 3), bytes(1, 0, 0)}) {
            check(AssetProtocol.legacyFlags(bad) == -1);
        }
    }

    private static void commands() {
        equal(AssetProtocol.auth("0123", true), 0, 123, 0);
        equal(AssetProtocol.auth("9999", true), 0, 0x0f, 0x27);
        equal(AssetProtocol.auth("Fedcba9876543210", false), 0, 0x10, 0x32, 0x54, 0x76, 0x98, 0xba, 0xdc, 0xfe);
        equal(AssetProtocol.auth("ffffffffffffffff", false), 0, 255, 255, 255, 255, 255, 255, 255, 255);
        for (String bad : new String[] {null, "12345", "123 ", "0a01", "１２３４"}) {
            reject(() -> AssetProtocol.auth(bad, true));
        }
        reject(() -> AssetProtocol.auth("0x0123456789abcd", false));
        reject(() -> AssetProtocol.auth("0123456789abcdeg", false));
        equal(AssetProtocol.name("A b~"), 6, 'A', ' ', 'b', '~');
        check(AssetProtocol.name("1234567890123456789").length == 20);
        for (String bad : new String[] {null, "", " a", "a ", "a\n", "a\0", "屏", "12345678901234567890"}) {
            reject(() -> AssetProtocol.name(bad));
        }
        for (int kind = 1; kind <= 4; kind++) equal(AssetProtocol.select(kind), 0x21, kind);
        equal(AssetProtocol.chunk(1, 0x12345, 21), 0x20, 1, 0x45, 0x23, 1, 0, 21);
        equal(AssetProtocol.chunk(4, 1, Integer.MAX_VALUE), 0x20, 4, 1, 0, 0, 0, 244);
        reject(() -> AssetProtocol.select(0));
        reject(() -> AssetProtocol.chunk(5, 0, 1));
        reject(() -> AssetProtocol.chunk(1, -1, 1));
        reject(() -> AssetProtocol.chunk(1, 0, 0));

        byte[] cfg = AssetProtocol.settings(10000, null);
        check(AssetProtocol.bootMs(cfg) == 10000);
        check(new String(cfg, 2, 20, StandardCharsets.US_ASCII).equals("ESL DISPLAY         "));
        cfg[2] = '~';
        byte[] updated = AssetProtocol.settings(0, cfg);
        check(AssetProtocol.bootMs(updated) == 0 && AssetProtocol.bootMs(cfg) == 10000);
        check(Arrays.equals(Arrays.copyOfRange(cfg, 2, cfg.length), Arrays.copyOfRange(updated, 2, updated.length)));
        reject(() -> AssetProtocol.settings(-1, null));
        reject(() -> AssetProtocol.settings(10001, null));
        reject(() -> AssetProtocol.settings(0, new byte[21]));
        cfg[20] = 0;
        reject(() -> AssetProtocol.bootMs(cfg));
        reject(() -> AssetProtocol.settings(0, cfg));
    }

    private static void transfers() {
        byte[] eli = eli();
        byte[] rgb = new byte[153600];
        for (int i = 0; i < rgb.length; i++) rgb[i] = (byte) (i * 17);
        byte[] cfg = AssetProtocol.settings(4000, null);
        int[] limits = {9, 20, 22, 66, 100, 244, 512};
        for (int limit : limits) {
            transfer(1, rgb, limit, true, 38);
            transfer(1, eli, limit, false, 10);
            transfer(2, cfg, limit, false, 1);
            transfer(2, cfg, limit, true, 1);
            transfer(3, eli, limit, true, 10);
        }
        transfer(1, eli, 8, false, 10);
        check(AssetProtocol.writeCount(1, rgb.length, 244, true) == 1240);
        check(AssetProtocol.writeCount(3, eli.length, 244, true) == 313);
        reject(() -> AssetProtocol.writeCount(1, rgb.length, 8, true));
        reject(() -> AssetProtocol.upload(2, cfg, 7, true));
        reject(() -> AssetProtocol.upload(1, eli, 20, true));
        reject(() -> AssetProtocol.upload(3, eli, 20, false));
        reject(() -> AssetProtocol.upload(4, bytes('a'), 20, true));
        reject(() -> AssetProtocol.upload(1, null, 20, true));
        reject(() -> AssetProtocol.writeCount(2, 21, 20, true));

        Iterable<byte[]> snapshot = AssetProtocol.upload(2, cfg, 20, true);
        byte[] first = snapshot.iterator().next();
        first[0] = 99;
        cfg[0] = 1;
        Iterator<byte[]> it = snapshot.iterator();
        check(it.next()[0] == 1 && it.next()[0] == 2 && it.next()[3] == (byte) 4000);
    }

    private static void transfer(int kind, byte[] payload, int limit, boolean rgb, int sectors) {
        boolean rgbImage = rgb && kind == 1;
        Iterator<byte[]> it = AssetProtocol.upload(kind, payload, limit, rgb).iterator();
        byte[] begin = it.next();
        check(begin.length == (rgbImage ? 9 : 8) && begin[0] == (rgbImage ? 0x10 : 1));
        if (!rgbImage) check(begin[1] == kind);
        check(le(begin, rgbImage ? 1 : 2, rgbImage ? 4 : 2) == payload.length);
        check(le(begin, rgbImage ? 5 : 4, 4) == crc(payload, 0));
        for (int i = 0; i < sectors; i++) equal(it.next(), rgbImage ? 0x11 : 2, i);
        int count = 2 + sectors;
        for (int at = 0; at < payload.length; count++) {
            byte[] packet = it.next();
            int header = rgbImage ? 5 : 3;
            int length = packet.length - header;
            check(packet[0] == (rgbImage ? 0x12 : 3));
            check(le(packet, 1, header - 1) == at);
            check(length == Math.min(Math.min(Math.min(244, limit) - header, 256 - at % 256), payload.length - at));
            for (int i = 0; i < length; i++) check(packet[header + i] == payload[at + i]);
            at += length;
        }
        equal(it.next(), rgbImage ? 0x13 : 4);
        check(!it.hasNext() && count == AssetProtocol.writeCount(kind, payload.length, limit, rgb));
        try {
            it.next();
            throw new AssertionError("Iterator must be exhausted");
        } catch (NoSuchElementException expected) {
            // expected
        }
    }

    private static void reads() {
        byte[] eli = eli();
        AssetProtocol.validateEli(eli);
        readOk(1, eli, false);
        readOk(1, new byte[153600], true);
        readOk(2, AssetProtocol.settings(0, null), true);
        readOk(3, eli, true);
        readOk(4, bytes('A', ' ', 'B'), true);
        readOk(4, bytes('~'), false);
        readOk(4, "1234567890123456789".getBytes(StandardCharsets.US_ASCII), true);
        readOk(1, new byte[0], true);
        readOk(1, new byte[0], false);
        readOk(3, new byte[0], true);
        check(AssetProtocol.advertisingName(bytes('A', ' ', '~')).equals("A ~"));
        check(AssetProtocol.meta(rawMeta(19, 0xdeadbeefL), 4, false).crc == 0xdeadbeefL);

        reject(() -> AssetProtocol.meta(null, 1, true));
        reject(() -> AssetProtocol.meta(new byte[9], 1, true));
        reject(() -> AssetProtocol.meta(rawMeta(0xffffffffL, 0), 1, true));
        reject(() -> AssetProtocol.meta(rawMeta(38444, 0), 1, true));
        reject(() -> AssetProtocol.meta(rawMeta(153600, 0), 1, false));
        reject(() -> AssetProtocol.meta(rawMeta(0, 1), 1, true));
        reject(() -> AssetProtocol.meta(rawMeta(0, 0), 2, false));
        reject(() -> AssetProtocol.meta(rawMeta(0, 0), 3, false));
        reject(() -> AssetProtocol.meta(rawMeta(42, 0), 2, true));
        reject(() -> AssetProtocol.meta(rawMeta(38444, 0), 3, false));
        reject(() -> AssetProtocol.meta(rawMeta(0, 0), 4, true));
        reject(() -> AssetProtocol.meta(rawMeta(20, 0), 4, false));
        reject(() -> AssetProtocol.meta(rawMeta(1, 0), 5, true));
        reject(() -> AssetProtocol.validateRead(bytes('A'), null, 4, true));
        AssetProtocol.Meta nameMeta = AssetProtocol.meta(rawMeta(1, crc(bytes('A'), 0)), 4, true);
        reject(() -> AssetProtocol.validateRead(bytes('A'), nameMeta, 2, true));
        reject(() -> AssetProtocol.validateRead(bytes('A', 'A'), nameMeta, 4, true));
        reject(() -> AssetProtocol.validateRead(bytes('B'), nameMeta, 4, true));
        byte[] badName = bytes('A', ' ');
        reject(() -> readOk(4, badName, true));
        reject(() -> AssetProtocol.advertisingName(bytes(' ', 'A')));
        reject(() -> AssetProtocol.advertisingName(bytes(0x80)));
        reject(() -> AssetProtocol.advertisingName(bytes(0x7f)));
        reject(() -> AssetProtocol.advertisingName(new byte[0]));
        byte[] badCfg = AssetProtocol.settings(10000, null);
        badCfg[0]++;
        reject(() -> readOk(2, badCfg, true));
        reject(() -> AssetProtocol.upload(2, badCfg, 20, true));
        byte[] misspelled = eli.clone();
        misspelled[0] = 'e';
        reject(() -> AssetProtocol.validateEli(misspelled));
        byte[] wrongWidth = eli.clone();
        wrongWidth[4]++;
        reject(() -> AssetProtocol.validateEli(wrongWidth));
        byte[] wrongHeight = eli.clone();
        wrongHeight[6]++;
        reject(() -> AssetProtocol.validateEli(wrongHeight));
        byte[] truncated = Arrays.copyOf(eli, eli.length - 1);
        reject(() -> AssetProtocol.validateEli(truncated));
        eli[12]++;
        reject(() -> AssetProtocol.validateEli(eli));
        reject(() -> readOk(3, eli, true)); // outer CRC valid, inner CRC invalid
        reject(() -> AssetProtocol.upload(3, eli, 20, true));
    }

    private static void readOk(int kind, byte[] payload, boolean rgb) {
        long crc = crc(payload, 0);
        AssetProtocol.Meta meta = AssetProtocol.meta(rawMeta(payload.length, crc), kind, rgb);
        check(meta.length == payload.length && meta.crc == crc);
        AssetProtocol.validateRead(payload, meta, kind, rgb);
    }

    private static byte[] eli() {
        byte[] payload = new byte[38444];
        byte[] header = bytes('E', 'L', 'I', '1', 0x40, 1, 0xf0, 0);
        System.arraycopy(header, 0, payload, 0, header.length);
        for (int i = 12; i < payload.length; i++) payload[i] = (byte) (i * 29 + 1);
        put32(payload, 8, crc(payload, 12));
        return payload;
    }

    private static byte[] rawMeta(long length, long crc) {
        byte[] bytes = new byte[8];
        put32(bytes, 0, length);
        put32(bytes, 4, crc);
        return bytes;
    }

    private static void put32(byte[] bytes, int at, long number) {
        for (int i = 0; i < 4; i++) bytes[at + i] = (byte) (number >>> (i * 8));
    }

    private static long le(byte[] bytes, int at, int count) {
        long value = 0;
        for (int i = count - 1; i >= 0; i--) value = (value << 8) | (bytes[at + i] & 255);
        return value;
    }

    private static long crc(byte[] bytes, int offset) {
        CRC32 crc = new CRC32();
        crc.update(bytes, offset, bytes.length - offset);
        return crc.getValue();
    }

    private static byte[] bytes(int... values) {
        byte[] bytes = new byte[values.length];
        for (int i = 0; i < values.length; i++) bytes[i] = (byte) values[i];
        return bytes;
    }

    private static void equal(byte[] actual, int... expected) {
        if (!Arrays.equals(actual, bytes(expected))) throw new AssertionError(Arrays.toString(actual));
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Protocol test failed");
    }

    private static void reject(Runnable operation) {
        try {
            operation.run();
            throw new AssertionError("Invalid input accepted");
        } catch (IllegalArgumentException expected) {
            // expected
        }
    }
}
