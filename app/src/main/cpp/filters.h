// Bộ lọc hiển thị. Không đụng tới trạng thái giả lập.
#pragma once
#include <cstdint>
#include <cstring>
#include <vector>

// Khử sọc thích ứng chuyển động. now = hình ghép mới nhất, prev = hình ghép frame trước,
// s = hệ số độ phân giải (mỗi dòng gốc chiếm s dòng). Chỗ đứng yên giữ nguyên độ nét,
// chỗ chuyển động thì dòng của nửa cũ được nội suy từ nửa mới.
inline void deinterlace(const uint32_t *now, const uint32_t *prev, uint32_t *out,
                        unsigned w, unsigned h, unsigned s) {
    memcpy(out, now, (size_t) w * h * 4);
    bool changed[2] = {false, false};
    for (unsigned y = 0; y < h; y++)
        if (memcmp(now + (size_t) y * w, prev + (size_t) y * w, w * 4)) changed[(y / s) & 1] = true;
    if (changed[0] == changed[1]) return; // đứng yên, hoặc core vẽ lại cả hai nửa
    unsigned stale = changed[0] ? 1 : 0;
    for (unsigned y = 0; y < h; y++) {
        if (((y / s) & 1) != stale) continue;
        unsigned block = y / s * s;
        unsigned up = block >= 1 ? block - 1 : block + s;
        unsigned down = block + s < h ? block + s : up;
        const uint32_t *a = now + (size_t) up * w, *b = now + (size_t) down * w;
        const uint32_t *pa = prev + (size_t) up * w, *pb = prev + (size_t) down * w;
        uint32_t *o = out + (size_t) y * w;
        for (unsigned x = 0; x < w; x++)
            if (a[x] != pa[x] || b[x] != pb[x])
                o[x] = (a[x] & b[x]) + (((a[x] ^ b[x]) & 0xFEFEFEFEu) >> 1);
    }
}

// Scale2x (EPX): phóng đôi, bo bớt các bậc thang.
inline void scale2x(const uint32_t *in, uint32_t *out, unsigned w, unsigned h) {
    for (unsigned y = 0; y < h; y++) {
        const uint32_t *mid = in + (size_t) y * w;
        const uint32_t *top = y ? mid - w : mid, *bot = y + 1 < h ? mid + w : mid;
        uint32_t *o0 = out + (size_t) y * 2 * w * 2, *o1 = o0 + w * 2;
        for (unsigned x = 0; x < w; x++) {
            uint32_t e = mid[x], b = top[x], hh = bot[x];
            uint32_t d = mid[x ? x - 1 : x], f = mid[x + 1 < w ? x + 1 : x];
            if (b != hh && d != f) {
                o0[x * 2] = d == b ? d : e;
                o0[x * 2 + 1] = b == f ? f : e;
                o1[x * 2] = d == hh ? d : e;
                o1[x * 2 + 1] = hh == f ? f : e;
            } else {
                o0[x * 2] = o0[x * 2 + 1] = o1[x * 2] = o1[x * 2 + 1] = e;
            }
        }
    }
}
