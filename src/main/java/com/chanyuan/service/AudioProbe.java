package com.chanyuan.service;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/** 从文件头估算歌曲时长，避免引入第三方音频库。解析不出来时返回 0，由客户端上报时长。 */
public final class AudioProbe {

    private static final Map<String, String> MIME = new HashMap<>();
    static {
        MIME.put("mp3", "audio/mpeg");
        MIME.put("wav", "audio/wav");
        MIME.put("flac", "audio/flac");
        MIME.put("m4a", "audio/mp4");
        MIME.put("aac", "audio/aac");
        MIME.put("ogg", "audio/ogg");
        MIME.put("oga", "audio/ogg");
        MIME.put("opus", "audio/ogg");
        MIME.put("webm", "audio/webm");
        MIME.put("wma", "audio/x-ms-wma");
    }

    private AudioProbe() {}

    public static String mime(String ext) {
        return MIME.getOrDefault(ext == null ? "" : ext.toLowerCase(), "application/octet-stream");
    }

    public static long durationMs(Path file, String ext, long size) {
        try {
            if ("wav".equalsIgnoreCase(ext)) return wavDuration(file);
            if ("mp3".equalsIgnoreCase(ext)) return mp3Duration(file, size);
        } catch (Exception ignored) {
            // 交给浏览器上报
        }
        return 0;
    }

    private static long wavDuration(Path file) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            if (raf.length() < 12) return 0;
            byte[] head = new byte[12];
            raf.readFully(head);
            if (str(head, 0, 4).equals("RIFF") && str(head, 8, 4).equals("WAVE")) {
                long byteRate = 0;
                long dataSize = 0;
                long pos = 12;
                while (pos + 8 <= raf.length()) {
                    raf.seek(pos);
                    byte[] chunk = new byte[8];
                    raf.readFully(chunk);
                    String id = str(chunk, 0, 4);
                    long len = u32le(chunk, 4);
                    if ("fmt ".equals(id) && len >= 16) {
                        byte[] fmt = new byte[16];
                        raf.readFully(fmt);
                        byteRate = u32le(fmt, 8);
                    } else if ("data".equals(id)) {
                        dataSize = len;
                        if (byteRate > 0) break;
                    }
                    long next = pos + 8 + len + (len % 2);
                    if (next <= pos || next > raf.length() + 8) break;
                    pos = next;
                }
                if (byteRate > 0 && dataSize > 0) return dataSize * 1000 / byteRate;
            }
        }
        return 0;
    }

    private static long mp3Duration(Path file, long size) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            long offset = 0;
            byte[] head = new byte[10];
            if (raf.length() >= 10) {
                raf.readFully(head);
                if (str(head, 0, 3).equals("ID3")) {
                    offset = 10 + ((head[6] & 0x7f) << 21 | (head[7] & 0x7f) << 14
                            | (head[8] & 0x7f) << 7 | (head[9] & 0x7f));
                }
            }
            int[] v1l3 = {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0};
            long limit = Math.min(raf.length(), offset + 65536);
            byte[] four = new byte[4];
            for (long p = offset; p + 4 <= limit; p++) {
                raf.seek(p);
                raf.readFully(four);
                int b0 = four[0] & 0xff, b1 = four[1] & 0xff, b2 = four[2] & 0xff;
                if (b0 == 0xff && (b1 & 0xe0) == 0xe0) {
                    int version = (b1 >> 3) & 0x03;   // 3 = MPEG1
                    int layer = (b1 >> 1) & 0x03;     // 1 = Layer III
                    int bitrateIdx = (b2 >> 4) & 0x0f;
                    if (layer == 1 && bitrateIdx > 0 && bitrateIdx < 15) {
                        int kbps = version == 3 ? v1l3[bitrateIdx] : v1l3[bitrateIdx] / 2;
                        // bytes * 8 / (kbps * 1000 bit/s) * 1000 = bytes * 8 / kbps
                        if (kbps > 0) return (size - offset) * 8 / kbps;
                    }
                }
            }
        }
        return 0;
    }

    private static String str(byte[] b, int off, int len) {
        StringBuilder sb = new StringBuilder();
        for (int i = off; i < off + len; i++) sb.append((char) (b[i] & 0xff));
        return sb.toString();
    }

    private static long u32le(byte[] b, int off) {
        return (b[off] & 0xffL) | (b[off + 1] & 0xffL) << 8
                | (b[off + 2] & 0xffL) << 16 | (b[off + 3] & 0xffL) << 24;
    }
}
