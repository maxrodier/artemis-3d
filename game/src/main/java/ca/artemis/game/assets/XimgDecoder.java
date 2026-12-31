package ca.artemis.game.assets;

/** CPU decode of a ximg's largest mip to ARGB (DXT1/3/5 and A8R8G8B8), used by offline-style bakers. */
public final class XimgDecoder {
    public final int width, height;
    public final int[] argb;

    private XimgDecoder(int w, int h, int[] argb) {
        this.width = w; this.height = h; this.argb = argb;
    }

    public static XimgDecoder decode(Ximg img) {
        int w = img.levels().get(0).width(), h = img.levels().get(0).height();
        byte[] src = img.mipBytes(0);
        int[] out = new int[w * h];
        if (img.format() == Ximg.Format.A8R8G8B8) {
            for (int i = 0; i < w * h; i++) {
                out[i] = (src[i * 4 + 3] & 0xFF) << 24 | (src[i * 4 + 2] & 0xFF) << 16 | (src[i * 4 + 1] & 0xFF) << 8 | (src[i * 4] & 0xFF);
            }
            return new XimgDecoder(w, h, out);
        }
        int bw = Math.max(1, (w + 3) / 4), bh = Math.max(1, (h + 3) / 4);
        int stride = img.format().blockOrPixelBytes();
        int[] pal = new int[4];
        for (int by = 0; by < bh; by++) {
            for (int bx = 0; bx < bw; bx++) {
                int o = (by * bw + bx) * stride;
                int co = img.format() == Ximg.Format.DXT1 ? o : o + 8;
                int c0 = (src[co] & 0xFF) | (src[co + 1] & 0xFF) << 8, c1 = (src[co + 2] & 0xFF) | (src[co + 3] & 0xFF) << 8;
                int r0 = expand(c0 >> 11, 5), g0 = expand((c0 >> 5) & 63, 6), b0 = expand(c0 & 31, 5);
                int r1 = expand(c1 >> 11, 5), g1 = expand((c1 >> 5) & 63, 6), b1 = expand(c1 & 31, 5);
                pal[0] = rgb(r0, g0, b0, 255);
                pal[1] = rgb(r1, g1, b1, 255);
                if (c0 > c1 || img.format() != Ximg.Format.DXT1) {
                    pal[2] = rgb((2 * r0 + r1) / 3, (2 * g0 + g1) / 3, (2 * b0 + b1) / 3, 255);
                    pal[3] = rgb((r0 + 2 * r1) / 3, (g0 + 2 * g1) / 3, (b0 + 2 * b1) / 3, 255);
                } else {
                    pal[2] = rgb((r0 + r1) / 2, (g0 + g1) / 2, (b0 + b1) / 2, 255);
                    pal[3] = 0;
                }
                int bits = (src[co + 4] & 0xFF) | (src[co + 5] & 0xFF) << 8 | (src[co + 6] & 0xFF) << 16 | (src[co + 7] & 0xFF) << 24;
                long alphaBits = 0;
                int[] a5 = null;
                if (img.format() == Ximg.Format.DXT3) {
                    for (int i = 0; i < 8; i++) alphaBits |= (long) (src[o + i] & 0xFF) << (8 * i);
                } else if (img.format() == Ximg.Format.DXT5) {
                    int a0 = src[o] & 0xFF, a1 = src[o + 1] & 0xFF;
                    a5 = new int[8];
                    a5[0] = a0; a5[1] = a1;
                    if (a0 > a1) for (int i = 1; i < 7; i++) a5[i + 1] = ((7 - i) * a0 + i * a1) / 7;
                    else {
                        for (int i = 1; i < 5; i++) a5[i + 1] = ((5 - i) * a0 + i * a1) / 5;
                        a5[6] = 0; a5[7] = 255;
                    }
                    for (int i = 0; i < 6; i++) alphaBits |= (long) (src[o + 2 + i] & 0xFF) << (8 * i);
                }
                for (int py = 0; py < 4; py++) {
                    for (int px = 0; px < 4; px++) {
                        int x = bx * 4 + px, y = by * 4 + py;
                        if (x >= w || y >= h) continue;
                        int pi = py * 4 + px;
                        int c = pal[(bits >>> (2 * pi)) & 3];
                        if (img.format() == Ximg.Format.DXT3) {
                            int a = (int) ((alphaBits >>> (4 * pi)) & 15) * 17;
                            c = (c & 0x00FFFFFF) | a << 24;
                        } else if (img.format() == Ximg.Format.DXT5) {
                            int a = a5[(int) ((alphaBits >>> (3 * pi)) & 7)];
                            c = (c & 0x00FFFFFF) | a << 24;
                        }
                        out[y * w + x] = c;
                    }
                }
            }
        }
        return new XimgDecoder(w, h, out);
    }

    private static int expand(int v, int bits) { return bits == 5 ? (v << 3) | (v >> 2) : (v << 2) | (v >> 4); }
    private static int rgb(int r, int g, int b, int a) { return a << 24 | r << 16 | g << 8 | b; }
}
