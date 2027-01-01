package com.psneo.tas;

import android.graphics.Bitmap;

final class Native {
    static { System.loadLibrary("bridge"); }
    static native boolean load(String core, String game, String systemDir);
    static native void unload();
    static native double fps();
    static native int sampleRate();
    static native void run(int input);
    static native short[] audio();
    static native int video(Bitmap target);
    static native byte[] save();
    static native boolean restore(byte[] state);
    static native void reset();
    static native void setScale(int scale);
    static native int filtered(Bitmap target, boolean deinterlace, boolean scale2x);
    static native java.nio.ByteBuffer ram();
    static native void setVideo(int[] argb, int w, int h);
}
