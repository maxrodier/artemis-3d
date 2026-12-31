package ca.artemis.engine.render.debug;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;

import javax.imageio.ImageIO;

/** Converts the post chain's R16G16B16A16_SFLOAT pixels into display-sRGB PNG files. */
public final class HdrImageWriter {

    private HdrImageWriter() {
    }

    /**
     * Writes tightly packed half-float RGBA pixels as an RGB PNG, clamping to [0,1] and applying the sRGB transfer
     * curve exactly as the swapchain display path does.
     */
    public static void writeR16G16B16A16Png(ByteBuffer pixels, int width, int height, Path output) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for(int y = 0; y < height; y++) {
            for(int x = 0; x < width; x++) {
                int offset = (y * width + x) * 8;
                float r = halfToFloat(pixels.getShort(offset));
                float g = halfToFloat(pixels.getShort(offset + 2));
                float b = halfToFloat(pixels.getShort(offset + 4));
                image.setRGB(x, y, (toSrgb(r) << 16) | (toSrgb(g) << 8) | toSrgb(b));
            }
        }
        ImageIO.write(image, "png", output.toFile());
    }

    private static float halfToFloat(short h) {
        int bits = h & 0xffff;
        int sign = (bits & 0x8000) != 0 ? -1 : 1;
        int exponent = (bits >> 10) & 0x1f;
        int mantissa = bits & 0x3ff;
        if(exponent == 0) return sign * (float)Math.pow(2, -14) * (mantissa / 1024f);
        if(exponent == 31) return mantissa != 0 ? Float.NaN : sign * Float.POSITIVE_INFINITY;
        return sign * (float)Math.pow(2, exponent - 15) * (1f + mantissa / 1024f);
    }

    private static int toSrgb(float channel) {
        if(!(channel > 0f)) return 0;
        if(channel > 1f) channel = 1f;
        double encoded = channel <= 0.0031308 ? 12.92 * channel : 1.055 * Math.pow(channel, 1.0 / 2.4) - 0.055;
        return Math.min(255, (int)(encoded * 255.0 + 0.5));
    }
}
