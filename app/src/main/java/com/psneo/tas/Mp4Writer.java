package com.psneo.tas;

import android.media.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;

/** Ghi MP4 (H.264, kèm AAC nếu audioRate > 0). Chỉ dùng từ một luồng. */
final class Mp4Writer {
    private static final class Sample {
        final boolean video;
        final byte[] data;
        final long pts;
        final int flags;
        Sample(boolean video, byte[] data, long pts, int flags) {
            this.video = video; this.data = data; this.pts = pts; this.flags = flags;
        }
    }

    final int w, h;
    private final int audioRate;
    private final MediaCodec video;
    private final MediaCodec audio;
    private final MediaMuxer muxer;
    private final List<Sample> early = new ArrayList<>(); // mẫu ra trước khi muxer chạy
    private int videoTrack = -1, audioTrack = -1;
    private boolean started;
    private long audioSamples, lastPts = -1;

    Mp4Writer(File file, int w, int h, int fps, int audioRate) throws IOException {
        this.w = w;
        this.h = h;
        this.audioRate = audioRate;
        MediaFormat f = MediaFormat.createVideoFormat("video/avc", w, h);
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
        f.setInteger(MediaFormat.KEY_BIT_RATE, (int) Math.max(3_000_000L, Math.min(30_000_000L, (long) w * h * fps / 4)));
        f.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        video = MediaCodec.createEncoderByType("video/avc");
        video.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        video.start();
        if (audioRate > 0) {
            MediaFormat a = MediaFormat.createAudioFormat("audio/mp4a-latm", audioRate, 2);
            a.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            a.setInteger(MediaFormat.KEY_BIT_RATE, 128_000);
            a.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);
            audio = MediaCodec.createEncoderByType("audio/mp4a-latm");
            audio.configure(a, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            audio.start();
        } else audio = null;
        muxer = new MediaMuxer(file.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
    }

    /** Khung nguồn sw x sh được phóng nearest-neighbor cho vừa w x h. */
    void frame(int[] argb, int sw, int sh, long ptsUs) {
        if (ptsUs <= lastPts) ptsUs = lastPts + 1000; // muxer cần thời gian tăng dần
        int in = input(video);
        Image img = video.getInputImage(in);
        Image.Plane[] p = img.getPlanes();
        ByteBuffer yb = p[0].getBuffer(), ub = p[1].getBuffer(), vb = p[2].getBuffer();
        byte[] row = new byte[w];
        int[] xs = new int[w];
        for (int x = 0; x < w; x++) xs[x] = x * sw / w;
        for (int y = 0; y < h; y++) {
            int base = (y * sh / h) * sw;
            for (int x = 0; x < w; x++) {
                int c = argb[base + xs[x]];
                int r = c >> 16 & 255, g = c >> 8 & 255, b = c & 255;
                row[x] = (byte) (((66 * r + 129 * g + 25 * b + 128) >> 8) + 16);
                if (((x | y) & 1) == 0) {
                    int u = ((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128;
                    int v = ((112 * r - 94 * g - 18 * b + 128) >> 8) + 128;
                    ub.put(y / 2 * p[1].getRowStride() + x / 2 * p[1].getPixelStride(), (byte) u);
                    vb.put(y / 2 * p[2].getRowStride() + x / 2 * p[2].getPixelStride(), (byte) v);
                }
            }
            yb.position(y * p[0].getRowStride());
            yb.put(row);
        }
        video.queueInputBuffer(in, 0, w * h * 3 / 2, ptsUs, 0);
        lastPts = ptsUs;
        drain(video, true, false);
    }

    void audio(short[] pcm) {
        if (audio == null) return;
        for (int at = 0; at < pcm.length; ) {
            int in = input(audio);
            ByteBuffer b = audio.getInputBuffer(in);
            b.clear();
            int n = Math.min(pcm.length - at, b.remaining() / 2);
            b.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer().put(pcm, at, n);
            audio.queueInputBuffer(in, 0, n * 2, audioSamples * 1_000_000 / audioRate, 0);
            audioSamples += n / 2;
            at += n;
            drain(audio, false, false);
        }
    }

    private int input(MediaCodec codec) {
        for (int tries = 0; tries < 500; tries++) {
            int i = codec.dequeueInputBuffer(10_000);
            if (i >= 0) return i;
            drain(video, true, false);
            if (audio != null) drain(audio, false, false);
        }
        throw new IllegalStateException("Bộ mã hóa video bị treo");
    }

    private void drain(MediaCodec codec, boolean isVideo, boolean toEnd) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        int idle = 0;
        while (true) {
            int i = codec.dequeueOutputBuffer(info, toEnd ? 10_000 : 0);
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (isVideo) videoTrack = muxer.addTrack(codec.getOutputFormat());
                else audioTrack = muxer.addTrack(codec.getOutputFormat());
                if (videoTrack >= 0 && (audio == null || audioTrack >= 0)) {
                    muxer.start();
                    started = true;
                    for (Sample s : early) write(s);
                    early.clear();
                }
            } else if (i >= 0) {
                if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    ByteBuffer b = codec.getOutputBuffer(i);
                    byte[] data = new byte[info.size];
                    b.position(info.offset);
                    b.get(data);
                    Sample s = new Sample(isVideo, data, info.presentationTimeUs, info.flags);
                    if (started) write(s);
                    else early.add(s);
                }
                codec.releaseOutputBuffer(i, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return;
            } else if (!toEnd || ++idle > 300) return;
        }
    }

    private void write(Sample s) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        info.set(0, s.data.length, s.pts, s.flags & ~MediaCodec.BUFFER_FLAG_END_OF_STREAM);
        muxer.writeSampleData(s.video ? videoTrack : audioTrack, ByteBuffer.wrap(s.data), info);
    }

    void close() {
        try {
            video.queueInputBuffer(input(video), 0, 0, lastPts + 16_000, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            drain(video, true, true);
            if (audio != null) {
                audio.queueInputBuffer(input(audio), 0, 0, audioSamples * 1_000_000 / audioRate, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                drain(audio, false, true);
            }
            if (started) muxer.stop();
        } finally {
            video.release();
            if (audio != null) audio.release();
            muxer.release();
        }
    }
}
