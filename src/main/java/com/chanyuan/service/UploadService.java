package com.chanyuan.service;

import com.chanyuan.config.AppProperties;
import com.chanyuan.model.Room;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 房间内上传本地歌曲：只有持有「进入房间时下发的令牌」的听众才能上传，
 * 文件写入该房间对应的文件夹，随后立即重扫曲库，房间里的所有人都会收到新歌单。
 *
 * 支持两种上传方式：一次选多首音频文件，或上传一个 zip 压缩包由服务端自动解压提取音频。
 */
@Service
public class UploadService {
    private static final Logger log = LoggerFactory.getLogger(UploadService.class);
    private static final long MB = 1024L * 1024L;
    /** Windows 压缩的中文文件名常用 GBK，先按 UTF-8 再按 GBK 回退 */
    private static final Charset GBK = Charset.forName("GBK");
    private static final int MAX_SKIPPED_DETAIL = 30;
    private static final String DUPLICATE_REASON = "房间里已有同名歌曲，已跳过";

    private final MusicLibrary library;
    private final RealtimeHub hub;
    private final AppProperties props;

    public UploadService(MusicLibrary library, RealtimeHub hub, AppProperties props) {
        this.library = library;
        this.hub = hub;
        this.props = props;
    }

    public static class Result {
        public String error;
        public final List<String> added = new ArrayList<>();
        public final Map<String, String> skipped = new LinkedHashMap<>();
        /** 被跳过但没逐条列出的条目数（避免超大的响应体） */
        public int skippedMore;
        public String roomName;
        public String archive;
        public int entries;
    }

    // ------------------------------------------------------------ 多首音频文件

    public Result upload(String token, List<MultipartFile> files) {
        Result r = new Result();
        Room room = hub.roomForUpload(token);
        if (room == null) { r.error = "请先进入房间后再上传歌曲"; return r; }
        r.roomName = room.getName();
        if (files == null || files.isEmpty()) { r.error = "没有选择文件"; return r; }

        Path dir = roomDir(room);
        if (dir == null) { r.error = "房间文件夹不存在，无法上传"; return r; }
        long maxBytes = Math.max(1, props.getUploadMaxFileMb()) * MB;
        // 房间现有文件名 + 本次已写入的文件名：同名的歌直接跳过，不覆盖也不加 _2 后缀
        Set<String> names = existingNames(dir);
        for (MultipartFile f : files) {
            String raw = f.getOriginalFilename() == null ? "" : f.getOriginalFilename();
            String label = raw.isEmpty() ? "(未命名)" : raw;
            String name = safeName(raw);
            if (name.isEmpty() || !MusicLibrary.isAudioFileName(name)) {
                skip(r, label, "不是支持的音频格式");
                continue;
            }
            if (f.isEmpty()) { skip(r, label, "文件为空"); continue; }
            if (f.getSize() > maxBytes) {
                skip(r, label, "超过 " + fmtMb(props.getUploadMaxFileMb()) + " 上限");
                continue;
            }
            if (duplicate(names, name)) { skip(r, label, DUPLICATE_REASON); continue; }
            Path target = dir.resolve(name);
            try (InputStream in = f.getInputStream()) {
                // 不带 REPLACE_EXISTING：并发上传同名时由文件系统原子地拒绝覆盖
                Files.copy(in, target);
                names.add(normKey(name));
                r.added.add(target.getFileName().toString());
            } catch (FileAlreadyExistsException e) {
                skip(r, label, DUPLICATE_REASON);
            } catch (IOException e) {
                skip(r, label, "写入失败：" + e.getMessage());
            }
        }
        finish(r, room);
        return r;
    }

    // ------------------------------------------------------------ zip 压缩包

    /** 上传一个 zip，服务端自动解压并把里面的音频文件提取到该房间的文件夹（内部目录结构会被拍平） */
    public Result uploadZip(String token, MultipartFile zip) {
        Result r = new Result();
        Room room = hub.roomForUpload(token);
        if (room == null) { r.error = "请先进入房间后再上传歌曲"; return r; }
        r.roomName = room.getName();
        if (zip == null || zip.isEmpty()) { r.error = "没有选择压缩包"; return r; }
        String raw = zip.getOriginalFilename() == null ? "" : zip.getOriginalFilename();
        r.archive = raw.isEmpty() ? "(未命名)" : safeName(raw);
        if (!raw.toLowerCase().endsWith(".zip")) { r.error = "只支持 .zip 压缩包"; return r; }
        long maxZip = Math.max(1, props.getUploadMaxZipMb()) * MB;
        if (zip.getSize() > maxZip) {
            r.error = "压缩包超过 " + fmtMb(props.getUploadMaxZipMb()) + " 上限";
            return r;
        }
        Path dir = roomDir(room);
        if (dir == null) { r.error = "房间文件夹不存在，无法上传"; return r; }

        Path tmp = null;
        try {
            Path tmpDir = uploadTmpDir();
            Files.createDirectories(tmpDir);
            // 10GB 级别的包需要先落盘一份才能随机访问解压，磁盘不够时提前给出可读提示
            long usable = Files.getFileStore(tmpDir).getUsableSpace();
            if (usable > 0 && usable < zip.getSize() + 64 * MB) {
                r.error = "服务器临时目录空间不足，无法处理这么大的压缩包（可用 " + fmtBytes(usable) + "）";
                return r;
            }
            tmp = Files.createTempFile(tmpDir, "upload-", ".zip");
            try (InputStream in = zip.getInputStream()) {
                Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
            }
            extract(tmp, dir, r, room);
        } catch (IOException e) {
            r.error = "读取压缩包失败：" + e.getMessage();
        } finally {
            if (tmp != null) {
                try { Files.deleteIfExists(tmp); } catch (IOException ignored) {}
            }
        }
        if (r.error != null) return r;
        finish(r, room);
        return r;
    }

    /** 依次尝试 UTF-8 / GBK 解码压缩包里的条目名，成功即解压；防止 Zip Slip 与压缩包炸弹 */
    private void extract(Path tmp, Path dir, Result r, Room room) {
        long maxBytes = Math.max(1, props.getUploadMaxFileMb()) * MB;
        long maxExtract = Math.max(1, props.getUploadMaxExtractMb()) * MB;
        int maxEntries = Math.max(1, props.getUploadMaxZipEntries());
        String openError = null;

        for (Charset cs : new Charset[]{StandardCharsets.UTF_8, GBK}) {
            ZipFile zf = null;
            List<ZipEntry> entries = null;
            try {
                zf = new ZipFile(tmp.toFile(), cs);
                entries = new ArrayList<>();
                Enumeration<? extends ZipEntry> en = zf.entries();
                while (en.hasMoreElements()) entries.add(en.nextElement());
            } catch (IllegalArgumentException malformed) {
                if (zf != null) try { zf.close(); } catch (IOException ignored) {}
                openError = "无法识别压缩包里的文件名编码";
                continue;   // 文件名编码不匹配，换下一种
            } catch (IOException e) {
                // JDK 17 遇到 GBK 字节的条目名会抛 "invalid CEN header"，同样换 GBK 再试
                if (zf != null) try { zf.close(); } catch (IOException ignored) {}
                openError = "无法读取压缩包：" + e.getMessage();
                continue;
            }

            try {
                if (entries.size() > maxEntries) {
                    r.error = "压缩包内条目过多（上限 " + maxEntries + " 个，可用 CHANYUAN_UPLOAD_MAX_ZIP_ENTRIES 调整）";
                    return;
                }
                r.entries = entries.size();
                long extracted = 0;
                Set<String> names = existingNames(dir);
                for (ZipEntry e : entries) {
                    if (e.isDirectory()) continue;
                    String label = e.getName();
                    String norm = label.replace('\\', '/');
                    if (norm.contains("__MACOSX/")) continue;      // macOS 压缩包元数据
                    String name = safeName(norm);                  // 只取文件名，丢掉内部目录
                    if (name.isEmpty() || name.startsWith(".")) continue;
                    if (!MusicLibrary.isAudioFileName(name)) {
                        skip(r, label, "不是支持的音频格式");
                        continue;
                    }
                    long declared = e.getSize();
                    if (declared > maxBytes) {
                        skip(r, label, "超过 " + fmtMb(props.getUploadMaxFileMb()) + " 上限");
                        continue;
                    }
                    if (extracted + Math.max(0, declared) > maxExtract) {
                        skip(r, label, "解压总量超过 " + fmtMb(props.getUploadMaxExtractMb()) + " 上限");
                        continue;
                    }
                    if (duplicate(names, name)) { skip(r, label, DUPLICATE_REASON); continue; }
                    Path target = dir.resolve(name);
                    try (InputStream in = zf.getInputStream(e)) {
                        long written = copyLimited(in, target, maxBytes);
                        names.add(normKey(name));
                        extracted += written;
                        r.added.add(target.getFileName().toString());
                    } catch (FileAlreadyExistsException ex) {
                        skip(r, label, DUPLICATE_REASON);
                    } catch (IOException ex) {
                        try { Files.deleteIfExists(target); } catch (IOException ignored) {}
                        skip(r, label, "解压失败：" + ex.getMessage());
                    }
                }
                log.info("房间「{}」从压缩包「{}」解压出 {} 首歌曲（{} 个条目，共 {} MB）",
                        room.getName(), r.archive, r.added.size(), r.entries, extracted / MB);
                return;
            } finally {
                try { zf.close(); } catch (IOException ignored) {}
            }
        }
        r.error = openError == null ? "无法识别压缩包里的文件名编码" : openError;
    }

    private void finish(Result r, Room room) {
        if (!r.added.isEmpty()) {
            library.rescan();   // 版本号变化后由 RealtimeHub.tick 广播给房间内所有人
            // 10GB 的包可能一次加进上万首歌，日志里只列前 20 首，避免一条日志就有几 MB
            log.info("房间「{}」上传成功 {} 首歌曲：{}", room.getName(), r.added.size(),
                    r.added.size() > 20 ? r.added.subList(0, 20) + " …" : r.added.toString());
        }
    }

    /** zip 落盘解压的临时目录：默认 data-dir/tmp，大包可通过 CHANYUAN_UPLOAD_TMP_DIR 指到大磁盘 */
    private Path uploadTmpDir() {
        String configured = props.getUploadTmpDir();
        if (configured != null && !configured.isBlank()) return Paths.get(configured.trim());
        return Paths.get(props.getDataDir()).resolve("tmp");
    }

    private Path roomDir(Room room) {
        Path root = library.root();
        Path dir = room.getFolder().normalize();
        return dir.startsWith(root) && Files.isDirectory(dir) ? dir : null;
    }

    /** 把 MB 数值显示成 10GB / 500MB 这样的可读文本 */
    private static String fmtMb(long mb) {
        return mb > 0 && mb % 1024 == 0 ? (mb / 1024) + "GB" : mb + "MB";
    }

    private static String fmtBytes(long bytes) {
        long gb = bytes / (1024L * MB);
        return gb > 0 ? gb + "GB" : (bytes / MB) + "MB";
    }

    private static void skip(Result r, String label, String why) {
        if (r.skipped.size() < MAX_SKIPPED_DETAIL) r.skipped.put(label, why);
        else r.skippedMore++;
    }

    /** 边解压边计数，防止声明大小不准的条目撑爆磁盘；CREATE_NEW 保证不会覆盖同名文件 */
    private static long copyLimited(InputStream in, Path target, long maxBytes) throws IOException {
        long total = 0;
        try (OutputStream out = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) {
                total += n;
                if (total > maxBytes) throw new IOException("解压后超过单曲大小上限");
                out.write(buf, 0, n);
            }
        }
        return total;
    }

    /** 只取文件名，去掉路径与 Windows 非法字符，避免路径穿越与隐藏文件 */
    private static String safeName(String raw) {
        String n = raw.replace('\\', '/');
        int i = n.lastIndexOf('/');
        if (i >= 0) n = n.substring(i + 1);
        n = n.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        while (n.startsWith(".")) n = n.substring(1);
        if (n.length() > 180) {
            int dot = n.lastIndexOf('.');
            String ext = dot > 0 ? n.substring(dot) : "";
            n = n.substring(0, Math.max(1, 170 - ext.length())) + ext;
        }
        return n;
    }

    /** 统一小写比较，让 Windows 与 Linux 上「同名」的判定一致 */
    private static String normKey(String name) { return name.toLowerCase(Locale.ROOT); }

    /** 列出房间文件夹里已有的文件名，作为本次上传判重的起点 */
    private static Set<String> existingNames(Path dir) {
        Set<String> names = new HashSet<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) {
                if (Files.isRegularFile(p)) names.add(normKey(p.getFileName().toString()));
            }
        } catch (IOException ignored) {}
        return names;
    }

    private static boolean duplicate(Set<String> names, String name) {
        return names.contains(normKey(name));
    }
}
