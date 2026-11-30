package cn.xybcm.eslpanel;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.zip.CRC32;

/** BLE Asset Management v1 wire format, independent of the BLE transport. */
public final class AssetProtocol {
    public static final int RGB = 1;
    public static final int SPLASH = 2;
    public static final int READBACK = 4;
    public static final int RENAME = 8;
    public static final int READ_BOOT = 16;
    public static final int ELI_LENGTH = 38444;

    private static final int RGB_LENGTH = 320 * 240 * 2;
    private static final int CONFIG_LENGTH = 22;
    private static final int NAME_LIMIT = 19;
    private static final int VALUE_LIMIT = 244;
    private static final int PAGE = 256;
    private static final int ELI_HEADER = 12;
    private static final byte[] DEFAULT_TITLE = "ESL DISPLAY".getBytes(StandardCharsets.US_ASCII);

    private AssetProtocol() {}

    public static final class Caps {
        public final int major, minor, flags;
        public final long build;

        private Caps(int major, int minor, int flags, long build) {
            this.major = major;
            this.minor = minor;
            this.flags = flags;
            this.build = build;
        }
    }

    /** Only checks the wire envelope. Dispatch v1 commands only when major == 1. */
    public static Caps version(byte[] bytes) {
        if (bytes == null || bytes.length != 8) return null;
        return new Caps(bytes[0] & 255, bytes[1] & 255, le16(bytes, 2), le32(bytes, 4));
    }

    /** Infers capabilities from the known 0007 v1 fallback, or returns -1. */
    public static int legacyFlags(byte[] bytes) {
        if (bytes == null || bytes.length != 2 || bytes[0] != 1 || (bytes[1] & ~1) != 0) return -1;
        // Kind 2 and 4 reads and the rename opcode are common to both builds.
        return READBACK | RENAME | READ_BOOT | (bytes[1] == 1 ? RGB | SPLASH : 0);
    }

    public static byte[] auth(String code, boolean rgb) {
        int digits = rgb ? 4 : 16;
        if (code == null || code.length() != digits) throw invalidCode(rgb);
        long n = 0;
        for (int i = 0; i < digits; i++) {
            char c = code.charAt(i);
            int digit;
            if (c >= '0' && c <= '9') digit = c - '0';
            else if (!rgb && c >= 'a' && c <= 'f') digit = c - 'a' + 10;
            else if (!rgb && c >= 'A' && c <= 'F') digit = c - 'A' + 10;
            else throw invalidCode(rgb);
            n = n * (rgb ? 10 : 16) + digit;
        }
        byte[] packet = new byte[rgb ? 3 : 9];
        putLe(packet, 1, n, packet.length - 1);
        return packet;
    }

    public static byte[] name(String text) {
        if (text == null || text.length() < 1 || text.length() > NAME_LIMIT
                || text.charAt(0) == ' ' || text.charAt(text.length() - 1) == ' ') throw invalidName();
        byte[] packet = new byte[text.length() + 1];
        packet[0] = 6;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!printable(c)) throw invalidName();
            packet[i + 1] = (byte) c;
        }
        return packet;
    }

    /** Changes only the duration if current settings are available. */
    public static byte[] settings(int ms, byte[] existingOrNull) {
        checkMs(ms);
        byte[] payload;
        if (existingOrNull != null) {
            bootMs(existingOrNull);
            payload = existingOrNull.clone();
        } else {
            payload = new byte[CONFIG_LENGTH];
            Arrays.fill(payload, 2, CONFIG_LENGTH, (byte) ' ');
            System.arraycopy(DEFAULT_TITLE, 0, payload, 2, DEFAULT_TITLE.length);
        }
        putLe(payload, 0, ms, 2);
        return payload;
    }

    public static byte[] select(int kind) {
        checkReadKind(kind);
        return new byte[] {0x21, (byte) kind};
    }

    public static byte[] chunk(int kind, int offset, int limit) {
        checkReadKind(kind);
        if (offset < 0 || limit < 1) throw new IllegalArgumentException("Invalid read offset or limit");
        byte[] packet = new byte[] {0x20, (byte) kind, 0, 0, 0, 0, (byte) Math.min(VALUE_LIMIT, limit)};
        putLe(packet, 2, offset, 4);
        return packet;
    }

    /** A repeatable snapshot with one packet generated per iteration. */
    public static Iterable<byte[]> upload(int kind, byte[] payload, int writeLimit, boolean rgb) {
        if (payload == null) throw new IllegalArgumentException("Missing upload payload");
        UploadFormat format = new UploadFormat(kind, payload.length, writeLimit, rgb);
        byte[] body = payload.clone();
        validateContent(body, kind, rgb);
        long crc = crc32(body, 0);
        byte[] begin = new byte[format.rgbImage ? 9 : 8];
        begin[0] = (byte) (format.rgbImage ? 0x10 : 0x01);
        if (format.rgbImage) {
            putLe(begin, 1, body.length, 4);
            putLe(begin, 5, crc, 4);
        } else {
            begin[1] = (byte) kind;
            putLe(begin, 2, body.length, 2);
            putLe(begin, 4, crc, 4);
        }
        return () -> new Iterator<byte[]>() {
            private int stage = -1;
            private int offset;

            @Override public boolean hasNext() {
                return stage <= format.sectors;
            }

            @Override public byte[] next() {
                if (!hasNext()) throw new NoSuchElementException();
                if (stage == -1) {
                    stage = 0;
                    return begin.clone();
                }
                if (stage < format.sectors) {
                    return new byte[] {(byte) (format.rgbImage ? 0x11 : 0x02), (byte) stage++};
                }
                if (offset == body.length) {
                    stage++;
                    return new byte[] {(byte) (format.rgbImage ? 0x13 : 0x04)};
                }
                int n = Math.min(Math.min(format.dataLimit, PAGE - offset % PAGE), body.length - offset);
                byte[] packet = new byte[format.header + n];
                packet[0] = (byte) (format.rgbImage ? 0x12 : 0x03);
                putLe(packet, 1, offset, format.header - 1);
                System.arraycopy(body, offset, packet, format.header, n);
                offset += n;
                return packet;
            }
        };
    }

    public static int writeCount(int kind, int length, int writeLimit, boolean rgb) {
        UploadFormat format = new UploadFormat(kind, length, writeLimit, rgb);
        return 2 + format.sectors + length / PAGE * ceilDiv(PAGE, format.dataLimit)
                + ceilDiv(length % PAGE, format.dataLimit);
    }

    private static final class UploadFormat {
        final boolean rgbImage;
        final int sectors, header, dataLimit;

        UploadFormat(int kind, int length, int writeLimit, boolean rgb) {
            if (kind == 4 || !validLength(kind, length, rgb)) {
                throw new IllegalArgumentException("Unsupported upload kind or length");
            }
            rgbImage = kind == 1 && rgb;
            if (writeLimit < (rgbImage ? 9 : 8)) throw new IllegalArgumentException("GATT write limit is too small");
            sectors = rgbImage ? 38 : kind == 2 ? 1 : 10;
            header = rgbImage ? 5 : 3;
            dataLimit = Math.min(writeLimit, VALUE_LIMIT) - header;
        }
    }

    public static void validateEli(byte[] payload) {
        if (payload == null || payload.length != ELI_LENGTH) throw new IllegalArgumentException("Invalid ELI1 length");
        if (payload[0] != 'E' || payload[1] != 'L' || payload[2] != 'I' || payload[3] != '1'
                || le16(payload, 4) != 320 || le16(payload, 6) != 240) {
            throw new IllegalArgumentException("Invalid ELI1 header");
        }
        if (le32(payload, 8) != crc32(payload, ELI_HEADER)) throw new IllegalArgumentException("Invalid ELI1 CRC32");
    }

    public static final class Meta {
        public final int length;
        public final long crc;

        private Meta(int length, long crc) {
            this.length = length;
            this.crc = crc;
        }
    }

    /** Invalid metadata throws; a missing image has length 0 and CRC 0. */
    public static Meta meta(byte[] bytes, int kind, boolean rgb) {
        if (bytes == null || bytes.length != 8) throw new IllegalArgumentException("Invalid asset metadata size");
        long length = le32(bytes, 0);
        long crc = le32(bytes, 4);
        if (!validMeta(kind, length, crc, rgb)) throw new IllegalArgumentException("Invalid asset metadata length");
        return new Meta((int) length, crc);
    }

    public static void validateRead(byte[] payload, Meta meta, int kind, boolean rgb) {
        if (meta == null || !validMeta(kind, meta.length, meta.crc, rgb)
                || payload == null || payload.length != meta.length) {
            throw new IllegalArgumentException("Unexpected asset read length");
        }
        if (crc32(payload, 0) != meta.crc) throw new IllegalArgumentException("Invalid asset read CRC32");
        if (meta.length != 0) validateContent(payload, kind, rgb);
    }

    public static int bootMs(byte[] payload) {
        if (payload == null || payload.length != CONFIG_LENGTH) throw new IllegalArgumentException("Invalid settings length");
        int ms = le16(payload, 0);
        checkMs(ms);
        for (int i = 2; i < payload.length; i++) {
            if (!printable(payload[i] & 255)) throw new IllegalArgumentException("Invalid legacy title");
        }
        return ms;
    }

    public static String advertisingName(byte[] payload) {
        if (payload == null || !validLength(4, payload.length, false) || payload[0] == ' '
                || payload[payload.length - 1] == ' ') throw invalidName();
        for (byte b : payload) {
            if (!printable(b & 255)) throw invalidName();
        }
        return new String(payload, StandardCharsets.US_ASCII);
    }

    private static void validateContent(byte[] payload, int kind, boolean rgb) {
        if (kind == 3 || (kind == 1 && !rgb)) validateEli(payload);
        else if (kind == 2) bootMs(payload);
        else if (kind == 4) advertisingName(payload);
    }

    private static boolean validMeta(int kind, long length, long crc, boolean rgb) {
        if (length == 0 && crc == 0 && (kind == 1 || (kind == 3 && rgb))) return true;
        return validLength(kind, length, rgb);
    }

    private static boolean validLength(int kind, long length, boolean rgb) {
        switch (kind) {
            case 1: return length == (rgb ? RGB_LENGTH : ELI_LENGTH);
            case 2: return length == CONFIG_LENGTH;
            case 3: return rgb && length == ELI_LENGTH;
            case 4: return length >= 1 && length <= NAME_LIMIT;
            default: return false;
        }
    }

    private static void checkReadKind(int kind) {
        if (kind < 1 || kind > 4) throw new IllegalArgumentException("Unknown asset kind");
    }

    private static boolean printable(int c) {
        return c >= ' ' && c <= '~';
    }

    private static void checkMs(int ms) {
        if (ms < 0 || ms > 10000) throw new IllegalArgumentException("Boot duration must be 0–10000 ms");
    }

    private static IllegalArgumentException invalidName() {
        return new IllegalArgumentException("Name must be 1–19 printable ASCII characters without edge spaces");
    }

    private static IllegalArgumentException invalidCode(boolean rgb) {
        return new IllegalArgumentException(rgb ? "Code must be four ASCII decimal digits" : "Code must be 16 ASCII hex digits");
    }

    private static int ceilDiv(int n, int d) {
        return (n + d - 1) / d;
    }

    private static int le16(byte[] bytes, int offset) {
        return (bytes[offset] & 255) | ((bytes[offset + 1] & 255) << 8);
    }

    private static long le32(byte[] bytes, int offset) {
        return le16(bytes, offset) | ((long) le16(bytes, offset + 2) << 16);
    }

    private static void putLe(byte[] bytes, int offset, long value, int count) {
        for (int i = 0; i < count; i++) bytes[offset + i] = (byte) (value >>> (8 * i));
    }

    private static long crc32(byte[] bytes, int offset) {
        CRC32 crc = new CRC32();
        crc.update(bytes, offset, bytes.length - offset);
        return crc.getValue();
    }
}
