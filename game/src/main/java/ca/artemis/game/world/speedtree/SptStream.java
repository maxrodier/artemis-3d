package ca.artemis.game.world.speedtree;

import java.io.IOException;

/** Cursor over a .spt byte array with explicit overrun checking (port of the Rust SptStream). */
final class SptStream {
    private final byte[] bytes;
    private int pos;

    SptStream(byte[] bytes) { this.bytes = bytes; }

    int position() { return pos; }
    int remaining() { return Math.max(0, bytes.length - pos); }
    boolean isEof() { return pos >= bytes.length; }

    byte[] readBytes(int n) throws IOException {
        if (remaining() < n) {
            throw new IOException("spt stream: requested " + n + " bytes at offset " + pos + " but only " + remaining() + " remain");
        }
        byte[] out = new byte[n];
        System.arraycopy(bytes, pos, out, 0, n);
        pos += n;
        return out;
    }

    long readU32Le() throws IOException {
        byte[] b = readBytes(4);
        return ((long) b[0] & 0xff) | (((long) b[1] & 0xff) << 8) | (((long) b[2] & 0xff) << 16) | (((long) b[3] & 0xff) << 24);
    }

    /** Peek the next 4 bytes as an unsigned u32 without advancing; -1 when fewer remain. */
    long peekU32Le() {
        if (remaining() < 4) return -1;
        int s = pos;
        return ((long) bytes[s] & 0xff) | (((long) bytes[s + 1] & 0xff) << 8) | (((long) bytes[s + 2] & 0xff) << 16) | (((long) bytes[s + 3] & 0xff) << 24);
    }
}
