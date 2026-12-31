package ca.artemis.game.world.speedtree;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The .spt reader: after the magic header, (u32 tag, payload) pairs to the end
 * of the file, each payload sized by the tag table. Port of the ByroRedux walk.
 *
 * A walk that stops short (unknown tag, truncated payload, absurd count) keeps
 * everything read before it and records the stop — never silent, never all-or-nothing.
 */
final class SptParser {

    /** Largest string or array payload accepted; stops a corrupt count from allocating. */
    private static final int MAX_PAYLOAD = 64 * 1024;

    /** The magic header: tag 1000, count 12, then the signature ASCII. */
    static final byte[] MAGIC = new byte[20];
    static {
        byte[] sig = "__IdvSpt_02_".getBytes(StandardCharsets.US_ASCII);
        MAGIC[0] = (byte) 0xe8; MAGIC[1] = 0x03; // tag 1000 LE
        MAGIC[4] = (byte) sig.length;            // count 12 LE
        System.arraycopy(sig, 0, MAGIC, 8, sig.length);
    }

    enum StopReason { UNKNOWN_TAG, TRAILING_BYTES, TRUNCATED_COUNT, COUNT_OVER_CAP, PAYLOAD_PAST_END }

    /** Where a walk stopped short of the end of the file, and why. */
    record WalkStop(int offset, long tag, boolean hasTag, StopReason reason) {
        @Override public String toString() {
            String why = switch (reason) {
                case UNKNOWN_TAG -> "unknown tag";
                case TRAILING_BYTES -> "trailing bytes";
                case TRUNCATED_COUNT -> "truncated count";
                case COUNT_OVER_CAP -> "count over the cap";
                case PAYLOAD_PAST_END -> "payload runs past the end of the file";
            };
            return hasTag ? why + " at tag " + tag + " (byte " + offset + ")" : why + " at byte " + offset;
        }
    }

    /** One tag as it sits in the file. Payload excludes the tag word. */
    record Item(long tag, int offset, byte[] payload) {

        /** The index-th little-endian word of the payload, or 0 when absent. */
        long word(int index) {
            int at = index * 4;
            if (at + 4 > payload.length) return 0;
            return ((long) payload[at] & 0xff) | (((long) payload[at + 1] & 0xff) << 8)
                    | (((long) payload[at + 2] & 0xff) << 16) | (((long) payload[at + 3] & 0xff) << 24);
        }

        float floatAt(int index) {
            return Float.intBitsToFloat((int) word(index));
        }

        /** A string payload, without its leading count. */
        String text() {
            if (payload.length <= 4) return "";
            return new String(payload, 4, payload.length - 4, StandardCharsets.UTF_8).trim();
        }

        /** Texture quads of an array payload, each as [u0, v0, u1, v1] min/max bounds. */
        List<float[]> quadBounds() {
            List<float[]> out = new ArrayList<>();
            int count = (int) word(0);
            for (int q = 0; q < count; q++) {
                int base = 1 + q * 8;
                float u0 = Float.MAX_VALUE, v0 = Float.MAX_VALUE, u1 = -Float.MAX_VALUE, v1 = -Float.MAX_VALUE;
                for (int corner = 0; corner < 4; corner++) {
                    float u = floatAt(base + corner * 2), v = floatAt(base + corner * 2 + 1);
                    u0 = Math.min(u0, u); v0 = Math.min(v0, v);
                    u1 = Math.max(u1, u); v1 = Math.max(v1, v);
                }
                out.add(new float[]{u0, v0, u1, v1});
            }
            return out;
        }
    }

    /** The result of a walk: the items read plus an optional early stop. */
    record Walk(List<Item> items, WalkStop stop) { }

    /** Walk bytes from their first byte; the magic header is itself tag 1000 holding a string. */
    static Walk walk(byte[] bytes) {
        SptStream stream = new SptStream(bytes);
        List<Item> items = new ArrayList<>();
        while (!stream.isEof()) {
            int offset = stream.position();
            long tag;
            try {
                tag = stream.readU32Le();
            } catch (IOException e) {
                return new Walk(items, new WalkStop(offset, 0, false, StopReason.TRAILING_BYTES));
            }
            SptTag.Shape shape = SptTag.dispatch(tag);
            int length;
            if (shape instanceof SptTag.Shape.Bare) length = 0;
            else if (shape instanceof SptTag.Shape.U8) length = 1;
            else if (shape instanceof SptTag.Shape.U32) length = 4;
            else if (shape instanceof SptTag.Shape.Vec3) length = 12;
            else if (shape instanceof SptTag.Shape.Fixed f) length = f.size();
            else if (shape instanceof SptTag.Shape.Unknown) {
                return new Walk(items, new WalkStop(offset, tag, true, StopReason.UNKNOWN_TAG));
            } else {
                // counted shapes: string or array
                int stride = shape instanceof SptTag.Shape.Arr a ? a.stride() : 1;
                long count = stream.peekU32Le();
                if (count < 0) {
                    return new Walk(items, new WalkStop(offset, tag, true, StopReason.TRUNCATED_COUNT));
                }
                long bytesNeeded = count * stride;
                if (bytesNeeded > MAX_PAYLOAD) {
                    return new Walk(items, new WalkStop(offset, tag, true, StopReason.COUNT_OVER_CAP));
                }
                length = (int) bytesNeeded + 4;
            }
            byte[] payload;
            try {
                payload = stream.readBytes(length);
            } catch (IOException e) {
                return new Walk(items, new WalkStop(offset, tag, true, StopReason.PAYLOAD_PAST_END));
            }
            items.add(new Item(tag, offset, payload));
        }
        return new Walk(items, null);
    }

    /** Parse a .spt byte array. Throws only when the magic header is missing. */
    static Walk parse(byte[] bytes) throws IOException {
        for (int i = 0; i < MAGIC.length; i++) {
            if (i >= bytes.length || bytes[i] != MAGIC[i]) {
                throw new IOException("spt magic header missing — file does not begin with __IdvSpt_02_ signature");
            }
        }
        Walk w = walk(bytes);
        // the first item is the magic header itself
        return new Walk(w.items().subList(1, w.items().size()), w.stop());
    }
}
