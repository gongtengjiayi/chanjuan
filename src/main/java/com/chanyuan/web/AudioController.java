package com.chanyuan.web;

import com.chanyuan.model.Song;
import com.chanyuan.service.AudioProbe;
import com.chanyuan.service.MusicLibrary;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;

/** 本地音频流，支持 HTTP Range（206 Partial Content），浏览器可以边下边播、随意拖动进度。 */
@RestController
public class AudioController {
    private final MusicLibrary library;

    public AudioController(MusicLibrary library) {
        this.library = library;
    }

    @GetMapping("/api/audio/{songId}")
    public void audio(@PathVariable String songId, HttpServletRequest req, HttpServletResponse resp)
            throws IOException {
        Song song = library.songById(songId);
        if (song == null) { resp.sendError(404); return; }
        Path file = song.getPath();
        Path root = library.root();
        if (file == null || !file.normalize().startsWith(root) || !Files.isRegularFile(file)) {
            resp.sendError(404);
            return;
        }
        long size = Files.size(file);
        if (size <= 0) { resp.sendError(404); return; }

        long start = 0;
        long end = size - 1;
        boolean partial = false;
        String range = req.getHeader("Range");
        if (range != null && range.startsWith("bytes=")) {
            String spec = range.substring(6).trim();
            int dash = spec.indexOf('-');
            if (dash < 0) { rangeError(resp, size); return; }
            String a = spec.substring(0, dash).trim();
            String b = spec.substring(dash + 1).trim();
            try {
                if (a.isEmpty()) {
                    long suffix = Long.parseLong(b);
                    if (suffix <= 0) { rangeError(resp, size); return; }
                    start = Math.max(0, size - suffix);
                } else {
                    start = Long.parseLong(a);
                    end = b.isEmpty() ? size - 1 : Long.parseLong(b);
                }
            } catch (NumberFormatException e) { rangeError(resp, size); return; }
            if (start < 0 || start > end || start >= size) { rangeError(resp, size); return; }
            end = Math.min(end, size - 1);
            partial = true;
        }

        resp.setStatus(partial ? 206 : 200);
        resp.setContentType(AudioProbe.mime(song.getExt()));
        resp.setHeader("Accept-Ranges", "bytes");
        resp.setHeader("Cache-Control", "public, max-age=3600");
        resp.setHeader("X-Content-Type-Options", "nosniff");
        resp.setContentLengthLong(end - start + 1);
        if (partial) resp.setHeader("Content-Range", "bytes " + start + "-" + end + "/" + size);
        if ("HEAD".equalsIgnoreCase(req.getMethod())) return;

        byte[] buf = new byte[64 * 1024];
        long remaining = end - start + 1;
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            raf.seek(start);
            var out = resp.getOutputStream();
            while (remaining > 0) {
                int n = raf.read(buf, 0, (int) Math.min(buf.length, remaining));
                if (n < 0) break;
                out.write(buf, 0, n);
                remaining -= n;
            }
            out.flush();
        } catch (IOException ignored) {
            // 客户端取消播放 / 拖动进度时会中断连接，属正常情况
        }
    }

    private void rangeError(HttpServletResponse resp, long size) throws IOException {
        resp.setStatus(416);
        resp.setHeader("Content-Range", "bytes */" + size);
        resp.setContentLength(0);
    }
}
