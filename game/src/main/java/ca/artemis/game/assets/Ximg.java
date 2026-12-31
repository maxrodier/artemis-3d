package ca.artemis.game.assets;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Parsed Gothic 3 .ximg image container.
 *
 * The parser only interprets the small GENOMFLE/G3IMG header and locates the
 * original mip payload. Mip bytes are exposed exactly as stored in the game
 * archive; no texel is decompressed, recompressed or regenerated.
 */
public final class Ximg {

    public enum Format {
        DXT1(8, true),
        DXT3(16, true),
        DXT5(16, true),
        A8R8G8B8(4, false);

        private final int blockOrPixelBytes;
        private final boolean blockCompressed;

        Format(int blockOrPixelBytes, boolean blockCompressed) {
            this.blockOrPixelBytes = blockOrPixelBytes;
            this.blockCompressed = blockCompressed;
        }

        public int blockOrPixelBytes() { return blockOrPixelBytes; }
        public boolean blockCompressed() { return blockCompressed; }
    }

    public static final class MipLevel {
        private final int width;
        private final int height;
        private final int offset;
        private final int length;

        private MipLevel(int width, int height, int offset, int length) {
            this.width = width;
            this.height = height;
            this.offset = offset;
            this.length = length;
        }

        public int width() { return width; }
        public int height() { return height; }
        public int offset() { return offset; }
        public int length() { return length; }
    }

    private final byte[] source;
    private final int imageEnd;
    private final int dataStart;
    private final int width;
    private final int height;
    private final Format format;
    private final List<MipLevel> levels;

    private Ximg(byte[] source, int imageEnd, int dataStart, int width, int height, Format format, List<MipLevel> levels) {
        this.source = source;
        this.imageEnd = imageEnd;
        this.dataStart = dataStart;
        this.width = width;
        this.height = height;
        this.format = format;
        this.levels = Collections.unmodifiableList(levels);
    }

    public static Ximg parse(byte[] bytes) throws IOException {
        if (bytes.length < 87) throw new IOException("not an ximg: truncated header");
        ByteBuffer header = ByteBuffer.wrap(bytes, 0, 87).order(ByteOrder.LITTLE_ENDIAN);
        byte[] magic = new byte[8];
        header.get(magic);
        if (!"GENOMFLE".equals(new String(magic, java.nio.charset.StandardCharsets.US_ASCII))) {
            throw new IOException("not an ximg: missing GENOMFLE magic");
        }
        int imageEnd = header.getInt(10);
        int width = header.getInt(47);
        int height = header.getInt(51);
        int mipCount = header.getInt(63);
        int tag = header.getInt(71);
        if (imageEnd <= 87 || imageEnd > bytes.length) throw new IOException("invalid ximg image end " + imageEnd);
        if (width <= 0 || height <= 0 || mipCount <= 0 || mipCount > 32) {
            throw new IOException("invalid ximg dimensions " + width + "x" + height + ", mips " + mipCount);
        }

        Format format;
        if (tag == fourcc("DXT1")) format = Format.DXT1;
        else if (tag == fourcc("DXT3")) format = Format.DXT3;
        else if (tag == fourcc("DXT5")) format = Format.DXT5;
        else if (tag == 21) format = Format.A8R8G8B8; // D3DFMT_A8R8G8B8
        else throw new IOException("unsupported ximg format tag 0x" + Integer.toHexString(tag));

        List<MipLevel> levels = new ArrayList<>(mipCount);
        long total = 0;
        int levelWidth = width;
        int levelHeight = height;
        for (int i = 0; i < mipCount; i++) {
            int length = levelSize(format, levelWidth, levelHeight);
            levels.add(new MipLevel(levelWidth, levelHeight, 0, length));
            total += length;
            levelWidth = Math.max(1, levelWidth >> 1);
            levelHeight = Math.max(1, levelHeight >> 1);
        }
        if (total > imageEnd) throw new IOException("ximg mip chain overruns image end");
        int dataStart = (int) (imageEnd - total);
        if (dataStart < 75) throw new IOException("ximg mip chain overlaps header");

        // Gothic stores ximg mip payloads smallest-to-largest. Keep the public
        // list in conventional rendering order (mip 0 = largest) while assigning
        // file offsets in the original small-to-large byte order.
        int offset = dataStart;
        for (int i = mipCount - 1; i >= 0; i--) {
            MipLevel level = levels.get(i);
            levels.set(i, new MipLevel(level.width(), level.height(), offset, level.length()));
            offset += level.length();
        }
        if (offset != imageEnd) throw new IOException("ximg mip chain does not end at image end");
        return new Ximg(bytes, imageEnd, dataStart, width, height, format, levels);
    }

    private static int fourcc(String value) {
        return value.charAt(0) | value.charAt(1) << 8 | value.charAt(2) << 16 | value.charAt(3) << 24;
    }

    private static int levelSize(Format format, int width, int height) {
        if (!format.blockCompressed()) return width * height * format.blockOrPixelBytes();
        int blocksWide = Math.max(1, (width + 3) / 4);
        int blocksHigh = Math.max(1, (height + 3) / 4);
        return blocksWide * blocksHigh * format.blockOrPixelBytes();
    }

    /** Returns a byte-range view of one original mip payload as a new array. */
    public byte[] mipBytes(int level) {
        MipLevel mip = levels.get(level);
        byte[] out = new byte[mip.length()];
        System.arraycopy(source, mip.offset(), out, 0, out.length);
        return out;
    }

    /** Copies the complete original mip payload, all levels in file order, into out. */
    public void copyMipPayload(byte[] out, int outOffset) {
        if (out.length - outOffset < mipPayloadSize()) throw new IllegalArgumentException("output array too small");
        System.arraycopy(source, dataStart, out, outOffset, mipPayloadSize());
    }

    public byte[] sourceBytes() { return source.clone(); }
    public int imageEnd() { return imageEnd; }
    public int dataStart() { return dataStart; }
    public int mipPayloadSize() { return imageEnd - dataStart; }
    public int width() { return width; }
    public int height() { return height; }
    public Format format() { return format; }
    public List<MipLevel> levels() { return levels; }
    public int mipCount() { return levels.size(); }
}
