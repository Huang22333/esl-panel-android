package cn.xybcm.eslpanel;

import java.util.zip.CRC32;

/** Codecs for landscape, row-major RGB565 and ELI1 panel images. */
public final class ImageFormats {
    private static final int PIXELS = PanelProtocol.WIDTH * PanelProtocol.HEIGHT;
    private static final int PALETTE_OFFSET = 12;
    private static final int PALETTE_SIZE = 16;
    private static final int INDEX_OFFSET = PALETTE_OFFSET + 2 * PALETTE_SIZE;

    private ImageFormats() {}

    /** Decodes a 320×240 headerless, big-endian RGB565 image. */
    public static short[] decodeRgb(byte[] bytes) {
        if (bytes == null || bytes.length != PIXELS * 2) {
            throw new IllegalArgumentException("Expected 153600 bytes of RGB565");
        }
        short[] image = new short[PIXELS];
        for (int i = 0; i < image.length; i++) image[i] = readRgb565(bytes, 2 * i);
        return image;
    }

    /** Validates the ELI1 header and CRC before expanding the indexed pixels. */
    public static short[] decodeEli(byte[] bytes) {
        AssetProtocol.validateEli(bytes);
        short[] palette = new short[PALETTE_SIZE];
        for (int i = 0; i < palette.length; i++) palette[i] = readRgb565(bytes, PALETTE_OFFSET + 2 * i);
        short[] image = new short[PIXELS];
        for (int i = 0; i < image.length; i += 2) {
            int packed = bytes[INDEX_OFFSET + i / 2] & 0xff;
            image[i] = palette[packed >>> 4];
            image[i + 1] = palette[packed & 0x0f];
        }
        return image;
    }

    /** Encodes a 320×240 image with one 16-color palette for the entire image. */
    public static byte[] encodeEli(short[] image) {
        PanelProtocol.IndexedImage indexed = PanelProtocol.indexImage16(image);
        byte[] bytes = new byte[AssetProtocol.ELI_LENGTH];
        bytes[0] = 'E';
        bytes[1] = 'L';
        bytes[2] = 'I';
        bytes[3] = '1';
        writeLe(bytes, 4, PanelProtocol.WIDTH, 2);
        writeLe(bytes, 6, PanelProtocol.HEIGHT, 2);
        for (int i = 0; i < PALETTE_SIZE; i++) {
            int color = indexed.paletteColor(i);
            int offset = PALETTE_OFFSET + 2 * i;
            bytes[offset] = (byte) (color >>> 8);
            bytes[offset + 1] = (byte) color;
        }
        for (int i = 0; i < PIXELS; i += 2) {
            bytes[INDEX_OFFSET + i / 2] = (byte) ((indexed.pixelIndex(i) << 4) | indexed.pixelIndex(i + 1));
        }
        CRC32 crc = new CRC32();
        crc.update(bytes, PALETTE_OFFSET, bytes.length - PALETTE_OFFSET);
        writeLe(bytes, 8, crc.getValue(), 4);
        return bytes;
    }

    /** Expands RGB565 pixels to opaque ARGB8888 using bit replication. */
    public static int[] argb(short[] pixels) {
        if (pixels == null) throw new IllegalArgumentException("Missing RGB565 pixels");
        int[] colors = new int[pixels.length];
        for (int i = 0; i < pixels.length; i++) {
            int value = pixels[i] & 0xffff;
            int r = value >>> 11;
            int g = (value >>> 5) & 0x3f;
            int b = value & 0x1f;
            colors[i] = 0xff000000 | (((r << 3) | (r >>> 2)) << 16)
                    | (((g << 2) | (g >>> 4)) << 8) | (b << 3) | (b >>> 2);
        }
        return colors;
    }

    private static short readRgb565(byte[] bytes, int offset) {
        return (short) (((bytes[offset] & 0xff) << 8) | (bytes[offset + 1] & 0xff));
    }

    private static void writeLe(byte[] bytes, int offset, long value, int count) {
        for (int i = 0; i < count; i++) bytes[offset + i] = (byte) (value >>> (8 * i));
    }
}
