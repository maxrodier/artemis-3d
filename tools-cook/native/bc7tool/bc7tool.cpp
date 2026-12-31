// bc7tool: PNG -> DDS (BC7_UNORM, DX10 header) with full mip chain.
// usage: bc7tool input.png output.dds
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <vector>
#include "lodepng.h"
#include "bc7enc.h"

// alpha-weighted 2x2 box downsample
static void downsample(const std::vector<unsigned char>& src, int w, int h,
                       std::vector<unsigned char>& dst, int& dw, int& dh) {
    dw = w > 1 ? w / 2 : 1;
    dh = h > 1 ? h / 2 : 1;
    dst.resize((size_t)dw * dh * 4);
    for (int y = 0; y < dh; y++) {
        for (int x = 0; x < dw; x++) {
            float r = 0, g = 0, b = 0, a = 0, aw = 0;
            float ur = 0, ug = 0, ub = 0; // unweighted rgb fallback
            for (int sy = 0; sy < 2; sy++) {
                for (int sx = 0; sx < 2; sx++) {
                    int cx = x * 2 + sx; if (cx >= w) cx = w - 1;
                    int cy = y * 2 + sy; if (cy >= h) cy = h - 1;
                    const unsigned char* p = &src[((size_t)cy * w + cx) * 4];
                    float fa = p[3] / 255.0f;
                    r += p[0] * fa; g += p[1] * fa; b += p[2] * fa;
                    a += p[3]; aw += fa;
                    ur += p[0]; ug += p[1]; ub += p[2];
                }
            }
            unsigned char* d = &dst[((size_t)y * dw + x) * 4];
            a /= 4.0f; ur /= 4.0f; ug /= 4.0f; ub /= 4.0f;
            if (aw > 0.001f) {
                r /= aw; g /= aw; b /= aw;
            } else {
                r = ur; g = ug; b = ub;
            }
            d[0] = (unsigned char)(r + 0.5f);
            d[1] = (unsigned char)(g + 0.5f);
            d[2] = (unsigned char)(b + 0.5f);
            d[3] = (unsigned char)(a + 0.5f);
        }
    }
}

// encode one mip level (RGBA8) to BC7 blocks, edge pixels clamped
static void encode_level(const std::vector<unsigned char>& rgba, int w, int h,
                         const bc7enc_compress_block_params* params,
                         std::vector<unsigned char>& out) {
    int bw = (w + 3) / 4, bh = (h + 3) / 4;
    out.resize((size_t)bw * bh * 16);
    color_rgba block[16];
    for (int by = 0; by < bh; by++) {
        for (int bx = 0; bx < bw; bx++) {
            for (int py = 0; py < 4; py++) {
                for (int px = 0; px < 4; px++) {
                    int x = bx * 4 + px; if (x >= w) x = w - 1;
                    int y = by * 4 + py; if (y >= h) y = h - 1;
                    const unsigned char* s = &rgba[((size_t)y * w + x) * 4];
                    memcpy(block[py * 4 + px].m_c, s, 4);
                }
            }
            bc7enc_compress_block(&out[((size_t)by * bw + bx) * 16], block, params);
        }
    }
}

int main(int argc, char** argv) {
    if (argc < 3) { fprintf(stderr, "usage: bc7tool in.png out.dds\n"); return 2; }
    std::vector<unsigned char> img;
    unsigned w, h;
    unsigned err = lodepng::decode(img, w, h, argv[1]);
    if (err) { fprintf(stderr, "png decode failed: %s\n", lodepng_error_text(err)); return 1; }

    bc7enc_compress_block_init();
    bc7enc_compress_block_params params;
    bc7enc_compress_block_params_init(&params);
    params.m_uber_level = 1; // quality/speed middle ground
    params.m_max_partitions = 16;

    // mip chain
    std::vector<std::vector<unsigned char> > levels;
    std::vector<int> ws, hs;
    levels.push_back(img); ws.push_back(w); hs.push_back(h);
    while (ws.back() > 1 || hs.back() > 1) {
        std::vector<unsigned char> next;
        int nw, nh;
        downsample(levels.back(), ws.back(), hs.back(), next, nw, nh);
        if (nw == ws.back() && nh == hs.back()) break;
        levels.push_back(next); ws.push_back(nw); hs.push_back(nh);
    }
    int mips = (int)levels.size();

    // encode all levels
    std::vector<std::vector<unsigned char> > enc(mips);
    for (int i = 0; i < mips; i++)
        encode_level(levels[i], ws[i], hs[i], &params, enc[i]);

    // DDS header (124 bytes) + DX10 header (20 bytes)
    FILE* f = fopen(argv[2], "wb");
    if (!f) { fprintf(stderr, "cannot write %s\n", argv[2]); return 1; }
    unsigned char hdr[148];
    memset(hdr, 0, sizeof(hdr));
    auto put32 = [&](int off, uint32_t v) {
        hdr[off] = v & 0xFF; hdr[off+1] = (v >> 8) & 0xFF; hdr[off+2] = (v >> 16) & 0xFF; hdr[off+3] = (v >> 24) & 0xFF;
    };
    memcpy(hdr, "DDS ", 4);
    put32(4, 124);          // header size
    put32(8, 0x0002100F);   // flags: CAPS|HEIGHT|WIDTH|PIXELFORMAT|MIPMAPCOUNT|LINEARSIZE
    put32(12, h); put32(16, w);
    put32(20, (uint32_t)((w + 3) / 4) * 16); // linear size of top level (per row blocks * 16... pitch approx)
    put32(24, 0);           // depth
    put32(28, mips);
    // pixel format substruct at offset 76
    put32(76, 32);          // pf size
    put32(80, 0x4);         // pf flags: FOURCC
    memcpy(hdr + 84, "DX10", 4);
    put32(108, 0x00400000); // caps: texture
    // DX10 extension at 128
    put32(128, 98);         // DXGI_FORMAT_BC7_UNORM
    put32(132, 3);          // resource dimension: TEXTURE2D
    put32(136, 0);          // misc flag
    put32(140, 1);          // array size
    put32(144, 0);          // misc flags 2
    fwrite(hdr, 1, 148, f);
    for (int i = 0; i < mips; i++)
        fwrite(enc[i].data(), 1, enc[i].size(), f);
    fclose(f);
    printf("ok %ux%u mips=%d -> %s\n", w, h, mips, argv[2]);
    return 0;
}
