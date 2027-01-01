// Frontend libretro tối giản. Mọi hàm ở đây chỉ được gọi từ một luồng giả lập duy nhất.
#include <jni.h>
#include <android/bitmap.h>
#include <android/log.h>
#include <dlfcn.h>
#include <cstdarg>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>
#include "libretro.h"
#include "filters.h"

namespace {
void *lib = nullptr;
bool gameLoaded = false;
std::string systemDir;
retro_pixel_format pixFmt = RETRO_PIXEL_FORMAT_0RGB1555;
std::vector<uint32_t> frame;   // RGBA theo đúng thứ tự byte của ARGB_8888
unsigned frameW = 0, frameH = 0;
std::vector<uint32_t> raw;     // hình core xuất ra lần gần nhất (chưa vá)
std::vector<uint32_t> shown;   // ảnh đã lưu cùng state vừa nạp
bool patchNext = false;
std::vector<uint32_t> clean;   // hình đã khử sọc, chỉ để hiển thị
bool wantClean = false;
unsigned upscale = 1;          // hệ số độ phân giải nội bộ: 1 hoặc 2
std::vector<int16_t> audio;
uint32_t pads[2] = {0, 0};
double fps = 60.0, sampleRate = 44100.0;
std::vector<uint8_t> stateBuf; // dùng lại để khỏi cấp phát 16 MB mỗi lần

#define SYM(name) decltype(&name) p_##name = nullptr
SYM(retro_init); SYM(retro_deinit); SYM(retro_set_environment); SYM(retro_set_video_refresh);
SYM(retro_set_audio_sample); SYM(retro_set_audio_sample_batch); SYM(retro_set_input_poll);
SYM(retro_set_input_state); SYM(retro_load_game); SYM(retro_unload_game); SYM(retro_run);
SYM(retro_serialize_size); SYM(retro_serialize); SYM(retro_unserialize);
SYM(retro_get_system_av_info); SYM(retro_set_controller_port_device); SYM(retro_reset); SYM(retro_get_memory_data); SYM(retro_get_memory_size);

void logCb(retro_log_level, const char *fmt, ...) {
    va_list ap; va_start(ap, fmt);
    __android_log_vprint(ANDROID_LOG_INFO, "core", fmt, ap);
    va_end(ap);
}

// Các tùy chọn ép cố định. Tùy chọn khác để core tự dùng mặc định.
const char *option(const char *key) {
    if (!strcmp(key, "beetle_psx_internal_resolution")) return upscale == 2 ? "2x" : "1x(native)";
    if (!strcmp(key, "beetle_psx_use_mednafen_memcard0_method")) return "libretro";
    if (!strcmp(key, "beetle_psx_enable_memcard1")) return "disabled";
    return nullptr;
}

bool envCb(unsigned cmd, void *data) {
    switch (cmd) {
        case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY:
        case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY:
            *(const char **) data = systemDir.c_str(); return true;
        case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT:
            pixFmt = *(const retro_pixel_format *) data; return true;
        case RETRO_ENVIRONMENT_GET_VARIABLE: {
            auto *v = (retro_variable *) data;
            v->value = option(v->key);
            return v->value != nullptr;
        }
        case RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE: *(bool *) data = false; return true;
        case RETRO_ENVIRONMENT_GET_CAN_DUPE: *(bool *) data = true; return true;
        case RETRO_ENVIRONMENT_GET_LOG_INTERFACE: ((retro_log_callback *) data)->log = logCb; return true;
        default: return false;
    }
}

void videoCb(const void *data, unsigned w, unsigned h, size_t pitch) {
    if (!data) return; // khung trùng: giữ hình cũ
    frameW = w; frameH = h;
    frame.resize((size_t) w * h);
    for (unsigned y = 0; y < h; y++) {
        const uint8_t *row = (const uint8_t *) data + y * pitch;
        uint32_t *out = &frame[(size_t) y * w];
        for (unsigned x = 0; x < w; x++) {
            uint32_t r, g, b;
            if (pixFmt == RETRO_PIXEL_FORMAT_XRGB8888) {
                uint32_t p = ((const uint32_t *) row)[x];
                r = (p >> 16) & 255; g = (p >> 8) & 255; b = p & 255;
            } else {
                uint16_t p = ((const uint16_t *) row)[x];
                if (pixFmt == RETRO_PIXEL_FORMAT_RGB565) {
                    r = (p >> 11) << 3; g = ((p >> 5) & 63) << 2; b = (p & 31) << 3;
                } else {
                    r = ((p >> 10) & 31) << 3; g = ((p >> 5) & 31) << 3; b = (p & 31) << 3;
                }
            }
            out[x] = 0xFF000000u | (b << 16) | (g << 8) | r;
        }
    }
    // Game interlaced chỉ vẽ lại một nửa số dòng mỗi frame, nửa kia core còn giữ hình
    // từ trước khi nạp state. Ở frame đầu sau khi nạp, thay các dòng cũ đó bằng ảnh đã lưu.
    std::vector<uint32_t> fresh = frame;
    bool patched = false;
    if (patchNext && h > 288 * upscale && raw.size() == frame.size() && shown.size() == frame.size()) {
        for (unsigned y = 0; y < h; y++) {
            size_t at = (size_t) y * w;
            if (!memcmp(&fresh[at], &raw[at], w * 4)) memcpy(&frame[at], &shown[at], w * 4);
        }
        patched = true;
    }
    // patched: khung liền trước đúng là ảnh đã lưu, không phải hình core xuất trước lúc nạp.
    patchNext = false;
    // Hơn 288 dòng gốc nghĩa là game đang chạy xen kẽ.
    if (wantClean && h > 288 * upscale && raw.size() == fresh.size()) {
        clean.resize(frame.size());
        deinterlace(frame.data(), patched ? shown.data() : raw.data(), clean.data(), w, h, upscale);
    } else clean.clear();
    raw.swap(fresh);
}
void audioCb(int16_t l, int16_t r) { audio.push_back(l); audio.push_back(r); }
size_t audioBatchCb(const int16_t *d, size_t n) { audio.insert(audio.end(), d, d + n * 2); return n; }
void pollCb() {}
int16_t inputCb(unsigned port, unsigned device, unsigned, unsigned id) {
    if (port > 1 || (device & RETRO_DEVICE_MASK) != RETRO_DEVICE_JOYPAD || id > 15) return 0;
    return (pads[port] >> id) & 1;
}

void unload() {
    if (!lib) return;
    if (gameLoaded) p_retro_unload_game();
    p_retro_deinit();
    dlclose(lib);
    lib = nullptr; gameLoaded = false;
    frame.clear(); raw.clear(); shown.clear(); clean.clear(); patchNext = false; frameW = frameH = 0; audio.clear();
    pixFmt = RETRO_PIXEL_FORMAT_0RGB1555;
}
} // namespace

#define JNI(ret, name) extern "C" JNIEXPORT ret JNICALL Java_com_psneo_tas_Native_##name

JNI(jboolean, load)(JNIEnv *env, jclass, jstring corePath, jstring gamePath, jstring sysDir) {
    unload();
    const char *c = env->GetStringUTFChars(corePath, nullptr);
    const char *g = env->GetStringUTFChars(gamePath, nullptr);
    const char *s = env->GetStringUTFChars(sysDir, nullptr);
    systemDir = s;
    std::string game = g;
    lib = dlopen(c, RTLD_NOW | RTLD_LOCAL);
    env->ReleaseStringUTFChars(corePath, c);
    env->ReleaseStringUTFChars(gamePath, g);
    env->ReleaseStringUTFChars(sysDir, s);
    if (!lib) { __android_log_print(ANDROID_LOG_ERROR, "bridge", "%s", dlerror()); return false; }
#define LOAD(name) p_##name = (decltype(p_##name)) dlsym(lib, #name); \
    if (!p_##name) { dlclose(lib); lib = nullptr; return false; }
    LOAD(retro_init) LOAD(retro_deinit) LOAD(retro_set_environment) LOAD(retro_set_video_refresh)
    LOAD(retro_set_audio_sample) LOAD(retro_set_audio_sample_batch) LOAD(retro_set_input_poll)
    LOAD(retro_set_input_state) LOAD(retro_load_game) LOAD(retro_unload_game) LOAD(retro_run)
    LOAD(retro_serialize_size) LOAD(retro_serialize) LOAD(retro_unserialize)
    LOAD(retro_get_system_av_info) LOAD(retro_set_controller_port_device) LOAD(retro_reset) LOAD(retro_get_memory_data) LOAD(retro_get_memory_size)
    p_retro_set_environment(envCb);
    p_retro_init();
    p_retro_set_video_refresh(videoCb);
    p_retro_set_audio_sample(audioCb);
    p_retro_set_audio_sample_batch(audioBatchCb);
    p_retro_set_input_poll(pollCb);
    p_retro_set_input_state(inputCb);
    retro_game_info info = {game.c_str(), nullptr, 0, nullptr};
    gameLoaded = p_retro_load_game(&info);
    if (!gameLoaded) { unload(); return false; }
    p_retro_set_controller_port_device(0, RETRO_DEVICE_JOYPAD);
    p_retro_set_controller_port_device(1, RETRO_DEVICE_JOYPAD);
    retro_system_av_info av = {};
    p_retro_get_system_av_info(&av);
    fps = av.timing.fps; sampleRate = av.timing.sample_rate;
    return true;
}

JNI(void, unload)(JNIEnv *, jclass) { unload(); }
JNI(jdouble, fps)(JNIEnv *, jclass) { return fps; }
JNI(jint, sampleRate)(JNIEnv *, jclass) { return (jint) sampleRate; }

JNI(void, run)(JNIEnv *, jclass, jint input) {
    if (!gameLoaded) return;
    pads[0] = input & 0xFFFF; pads[1] = (input >> 16) & 0xFFFF;
    audio.clear();
    p_retro_run();
}

JNI(jshortArray, audio)(JNIEnv *env, jclass) {
    jshortArray a = env->NewShortArray((jsize) audio.size());
    env->SetShortArrayRegion(a, 0, (jsize) audio.size(), audio.data());
    return a;
}

// Chép khung hình vào góc trên trái của bitmap, trả về (w << 16 | h).
JNI(jint, video)(JNIEnv *env, jclass, jobject bitmap) {
    AndroidBitmapInfo bi; void *px;
    if (frame.empty() || AndroidBitmap_getInfo(env, bitmap, &bi) || frameW > bi.width || frameH > bi.height) return 0;
    if (AndroidBitmap_lockPixels(env, bitmap, &px)) return 0;
    for (unsigned y = 0; y < frameH; y++)
        memcpy((uint8_t *) px + y * bi.stride, &frame[(size_t) y * frameW], frameW * 4);
    AndroidBitmap_unlockPixels(env, bitmap);
    return (jint) ((frameW << 16) | frameH);
}

// Core xin dư chỗ cho save state: cắt phần số 0 ở cuối để nén nhanh hơn, khi nạp thì bù lại.
JNI(jbyteArray, save)(JNIEnv *env, jclass) {
    if (!gameLoaded) return nullptr;
    size_t n = p_retro_serialize_size();
    stateBuf.assign(n, 0);
    if (!n || !p_retro_serialize(stateBuf.data(), n)) return nullptr;
    while (n >= 8) {
        uint64_t tail;
        memcpy(&tail, stateBuf.data() + n - 8, 8);
        if (tail) break;
        n -= 8;
    }
    jbyteArray a = env->NewByteArray((jsize) n);
    if (a) env->SetByteArrayRegion(a, 0, (jsize) n, (const jbyte *) stateBuf.data());
    return a;
}

JNI(jboolean, restore)(JNIEnv *env, jclass, jbyteArray state) {
    if (!gameLoaded) return false;
    size_t n = env->GetArrayLength(state);
    size_t full = p_retro_serialize_size();
    stateBuf.assign(n > full ? n : full, 0);
    env->GetByteArrayRegion(state, 0, (jsize) n, (jbyte *) stateBuf.data());
    return p_retro_unserialize(stateBuf.data(), stateBuf.size());
}

JNI(void, reset)(JNIEnv *, jclass) { if (gameLoaded) p_retro_reset(); }

// Đặt lại khung hình sau khi nạp state, để khung trùng kế tiếp không hiện ảnh cũ.
JNI(void, setVideo)(JNIEnv *env, jclass, jintArray argb, jint w, jint h) {
    std::vector<jint> in((size_t) w * h);
    env->GetIntArrayRegion(argb, 0, w * h, in.data());
    frameW = w; frameH = h;
    frame.resize(in.size());
    for (size_t i = 0; i < in.size(); i++) {
        uint32_t p = (uint32_t) in[i];
        frame[i] = 0xFF000000u | ((p & 0xFF) << 16) | (p & 0xFF00) | ((p >> 16) & 0xFF);
    }
    shown = frame;
    patchNext = true;
    clean.clear();
}

// RAM chính của PS1 để áp cheat.
JNI(jobject, ram)(JNIEnv *env, jclass) {
    if (!gameLoaded) return nullptr;
    void *data = p_retro_get_memory_data(RETRO_MEMORY_SYSTEM_RAM);
    size_t n = p_retro_get_memory_size(RETRO_MEMORY_SYSTEM_RAM);
    return data && n ? env->NewDirectByteBuffer(data, (jlong) n) : nullptr;
}

JNI(void, setScale)(JNIEnv *, jclass, jint s) { upscale = s == 2 ? 2 : 1; }

// Chép hình đã qua bộ lọc vào bitmap hiển thị, trả về (w << 16 | h).
JNI(jint, filtered)(JNIEnv *env, jclass, jobject bitmap, jboolean deint, jboolean smooth) {
    wantClean = deint;
    AndroidBitmapInfo bi; void *px;
    if (frame.empty() || AndroidBitmap_getInfo(env, bitmap, &bi)) return 0;
    const uint32_t *src = deint && clean.size() == frame.size() ? clean.data() : frame.data();
    unsigned w = frameW, h = frameH;
    std::vector<uint32_t> big;
    if (smooth && w * 2 <= bi.width && h * 2 <= bi.height) {
        big.resize((size_t) w * h * 4);
        scale2x(src, big.data(), w, h);
        src = big.data(); w *= 2; h *= 2;
    }
    if (w > bi.width || h > bi.height || AndroidBitmap_lockPixels(env, bitmap, &px)) return 0;
    for (unsigned y = 0; y < h; y++)
        memcpy((uint8_t *) px + y * bi.stride, src + (size_t) y * w, w * 4);
    AndroidBitmap_unlockPixels(env, bitmap);
    return (jint) ((w << 16) | h);
}
