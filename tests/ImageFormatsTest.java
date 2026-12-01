import cn.xybcm.eslpanel.AssetProtocol;
import cn.xybcm.eslpanel.ImageFormats;
import cn.xybcm.eslpanel.PanelProtocol;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.CRC32;

/** Run ImageFormatsTest after compiling it with the three protocol/format classes. */
public final class ImageFormatsTest {
    private static final int PIXELS = 320 * 240;

    public static void main(String[] args) {
        testRgb();
        testEliVector();
        testExactPalette();
        testQuantization();
        System.out.println("ImageFormatsTest passed");
    }

    private static void testRgb() {
        byte[] bytes = new byte[153600];
        byte[] first = {(byte) 0xf8, 0, 0x07, (byte) 0xe0, 0, 0x1f, (byte) 0xff, (byte) 0xff, (byte) 0x8c, (byte) 0x51};
        System.arraycopy(first, 0, bytes, 0, first.length);
        bytes[640] = 0x12;
        bytes[641] = 0x34;
        bytes[bytes.length - 1] = (byte) 0x80;
        short[] image = ImageFormats.decodeRgb(bytes);
        check(image.length == PIXELS && image[320] == 0x1234 && image[PIXELS - 1] == 0x0080, "RGB row order");
        check(Arrays.equals(bytes, PanelProtocol.rgbBytes(image)), "RGB565 big-endian round trip");
        int[] colors = ImageFormats.argb(Arrays.copyOf(image, 6));
        check(Arrays.equals(colors, new int[] {0xffff0000, 0xff00ff00, 0xff0000ff, 0xffffffff, 0xff8c8a8c, 0xff000000}),
                "RGB565 channel expansion and opaque alpha");
        invalid(() -> ImageFormats.decodeRgb(null));
        invalid(() -> ImageFormats.decodeRgb(new byte[153599]));
        invalid(() -> ImageFormats.decodeRgb(new byte[153601]));
    }

    private static void testEliVector() {
        byte[] bytes = new byte[38444];
        byte[] header = {'E', 'L', 'I', '1', 0x40, 0x01, (byte) 0xf0, 0};
        System.arraycopy(header, 0, bytes, 0, header.length);
        bytes[12 + 2 * 10] = (byte) 0xf8;
        bytes[12 + 2 * 15] = 0x07;
        bytes[12 + 2 * 15 + 1] = (byte) 0xe0;
        bytes[44] = (byte) 0xaf;
        bytes[44 + 160] = (byte) 0xf0;
        bytes[bytes.length - 1] = 0x0a;
        int crc = bodyCrc(bytes);
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(8, crc);
        short[] image = ImageFormats.decodeEli(bytes);
        check(image.length == PIXELS && image[0] == (short) 0xf800 && image[1] == 0x07e0,
                "ELI palette byte order and high nibble first");
        check(image[320] == 0x07e0 && image[321] == 0 && image[PIXELS - 1] == (short) 0xf800,
                "ELI landscape row order");
        invalid(() -> ImageFormats.decodeEli(null));
        invalid(() -> ImageFormats.decodeEli(Arrays.copyOf(bytes, bytes.length - 1)));
        for (int offset : new int[] {0, 4, 6, 8, 12, 44, bytes.length - 1}) {
            byte[] malformed = bytes.clone();
            malformed[offset] ^= 1;
            invalid(() -> ImageFormats.decodeEli(malformed));
        }
    }

    private static void testExactPalette() {
        short[] image = new short[PIXELS];
        for (int i = 0; i < image.length; i++) image[i] = (short) (0x1234 + 0x0f01 * (i % 16));
        byte[] eli = ImageFormats.encodeEli(image);
        AssetProtocol.validateEli(eli);
        check(eli.length == 38444, "encoded length");
        check(Arrays.equals(Arrays.copyOf(eli, 8), new byte[] {'E', 'L', 'I', '1', 0x40, 1, (byte) 0xf0, 0}),
                "encoded little-endian dimensions");
        check(ByteBuffer.wrap(eli).order(ByteOrder.LITTLE_ENDIAN).getInt(8) == bodyCrc(eli),
                "encoded little-endian CRC covers palette and indices");
        check(eli[12] == 0x12 && eli[13] == 0x34 && eli[44] == 0x01 && eli[51] == (byte) 0xef,
                "encoded big-endian palette and high nibble first");
        check(Arrays.equals(image, ImageFormats.decodeEli(eli)), "exact 16-color round trip");
        Arrays.fill(image, (short) 0xabcd);
        check(Arrays.equals(image, ImageFormats.decodeEli(ImageFormats.encodeEli(image))), "exact single-color round trip");
        invalid(() -> ImageFormats.encodeEli(null));
        invalid(() -> ImageFormats.encodeEli(new short[PIXELS - 1]));
    }

    private static void testQuantization() {
        short[] image = new short[PIXELS];
        for (int i = 0; i < image.length; i++) image[i] = (short) (i * 31337);
        short[] snapshot = image.clone();
        byte[] first = ImageFormats.encodeEli(image);
        check(Arrays.equals(first, ImageFormats.encodeEli(snapshot)), "deterministic full-frame quantization");
        check(Arrays.equals(snapshot, image), "quantization preserves source pixels");
        short[] decoded = ImageFormats.decodeEli(first);
        Set<Short> colors = new HashSet<>();
        for (short pixel : decoded) colors.add(pixel);
        check(colors.size() == 16, "multicolor input uses all palette slots");
        check(decoded[0] == decoded[65536], "same RGB565 value maps consistently across rows");
    }

    private static int bodyCrc(byte[] bytes) {
        CRC32 crc = new CRC32();
        crc.update(bytes, 12, bytes.length - 12);
        return (int) crc.getValue();
    }

    private static void invalid(Runnable action) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("invalid input was accepted");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
