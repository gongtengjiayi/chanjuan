package com.chanyuan.service;

import com.chanyuan.config.AppProperties;
import com.chanyuan.model.Room;
import com.chanyuan.model.Song;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 曲库：音乐根目录下的每一个子文件夹就是一个房间，也就是一张歌单。
 *
 * 服务器会定时扫描文件夹：按文件夹名排序，依次赋予递增的房间号（0001、0002……）。
 * 号码保存在 server-data/room-codes.json 里，已存在的号码（包括听众在页面上改过的）不会被覆盖。
 */
@Service
public class MusicLibrary {
    private static final Logger log = LoggerFactory.getLogger(MusicLibrary.class);
    private static final Set<String> AUDIO_EXT = Set.of(
            "mp3", "wav", "flac", "m4a", "aac", "ogg", "oga", "opus", "webm", "wma");

    private final AppProperties props;
    private final RoomCodeRegistry registry;
    private Path root;
    /** 文件夹名（稳定 key）-> 房间 */
    private final Map<String, Room> rooms = new LinkedHashMap<>();
    /** 房间号 -> 文件夹名（稳定 key） */
    private final Map<String, String> codeIndex = new ConcurrentHashMap<>();
    private volatile Map<String, Song> allSongs = new LinkedHashMap<>();
    private volatile Set<String> activeKeys = new HashSet<>();
    private String lastSignature = null;
    /** 曲库版本号：任何一次真实重扫都会 +1，用于通知在线客户端刷新歌单 */
    private volatile long version = 0;

    public long version() { return version; }

    /** 上传时复用的音频扩展名白名单 */
    public static boolean isAudioFileName(String fileName) {
        return AUDIO_EXT.contains(extOf(fileName));
    }

    public MusicLibrary(AppProperties props, RoomCodeRegistry registry) {
        this.props = props;
        this.registry = registry;
    }

    @PostConstruct
    public void init() {
        root = Paths.get(props.getMusicRoot()).toAbsolutePath().normalize();
        try {
            Files.createDirectories(root);
            Path guide = root.resolve("把歌放进文件夹里.txt");
            Files.writeString(guide,
                    "婵娟曲库目录说明\r\n\r\n" +
                    "这个目录下的每一个子文件夹 = 一个房间 = 一张歌单，文件夹名就是房间名。\r\n" +
                    "把 mp3 / wav / flac 等音频文件直接放进文件夹即可。\r\n" +
                    "服务器每 " + (props.getScanIntervalMs() / 1000) + " 秒自动扫描一次，\r\n" +
                    "按文件夹名字的递增顺序自动分配房间号 0001、0002……\r\n" +
                    "房间里的听众也可以在网页顶栏直接修改自己房间的房间号。\r\n" +
                    "想立刻生效，可以调用 POST /api/rescan。\r\n",
                    StandardCharsets.UTF_8);
            if (Files.exists(root.resolve("rooms.json"))) {
                log.info("检测到旧的手工 rooms.json，已忽略：现在由自动编号与听众改号决定房间号");
            }
        } catch (IOException e) {
            log.warn("无法创建曲库目录 {}: {}", root, e.getMessage());
        }
        rescan();
    }

    public Path root() { return root; }

    /** 定时自动扫描：没有变化时不重复读文件，避免无谓开销 */
    @Scheduled(fixedDelayString = "${chanyuan.scan-interval-ms:30000}")
    public void autoScan() {
        try { rescan(false); }
        catch (Exception e) { log.warn("自动扫描曲库失败：{}", e.getMessage()); }
    }

    /** 手动重扫（/api/rescan），无条件执行 */
    public synchronized List<Room> rescan() { return rescan(true); }

    private synchronized List<Room> rescan(boolean force) {
        List<String> folders = sortedFolders();
        String sig = signature(folders);
        if (!force && sig.equals(lastSignature)) return activeRooms();
        lastSignature = sig;

        registry.reconcile(folders);
        Map<String, String> assigned = registry.snapshot();
        Map<String, Song> songs = new LinkedHashMap<>();
        Set<String> keys = new HashSet<>();

        for (String folder : folders) {
            Path dir = root.resolve(folder).normalize();
            if (!dir.startsWith(root) || !Files.isDirectory(dir)) continue;
            String code = assigned.get(folder);
            if (code == null) continue;
            Room room = rooms.get(folder);
            if (room == null) {
                room = new Room(folder, code, folder, dir);
                room.setChatLimit(props.getChatHistoryLimit());
                rooms.put(folder, room);
                log.info("发现新房间：{}（{}）", folder, code);
            }
            room.setCode(code);
            List<Song> list = scanFolder(folder, dir);
            room.replaceSongs(list);
            for (Song s : list) songs.put(s.getId(), s);
            keys.add(folder);
        }

        // 文件夹已删除且房间没人 → 回收房间；有人时先留着，避免把正在听的人踢出去
        rooms.entrySet().removeIf(e -> !keys.contains(e.getKey()) && !e.getValue().hasUsers());
        activeKeys = keys;
        codeIndex.clear();
        for (String key : keys) {
            Room r = rooms.get(key);
            if (r != null) codeIndex.put(r.getCode(), key);
        }
        allSongs = songs;
        version++;
        log.info("曲库已扫描：{} 个房间，{} 首歌曲，扫描间隔 {} ms（根目录 {}）",
                keys.size(), songs.size(), props.getScanIntervalMs(), root);
        return activeRooms();
    }

    /** 听众修改房间号；成功返回 null，失败返回提示文字 */
    public synchronized String changeRoomCode(String key, String newCode) {
        Room room = rooms.get(key);
        if (room == null) return "房间不存在";
        String err = registry.change(key, newCode.trim());
        if (err != null) return err;
        codeIndex.entrySet().removeIf(e -> e.getValue().equals(key));
        room.setCode(newCode.trim());
        codeIndex.put(newCode.trim(), key);
        log.info("房间「{}」的房间号改为 {}", key, newCode.trim());
        return null;
    }

    private List<Room> activeRooms() {
        List<Room> out = new ArrayList<>();
        for (String key : activeKeys) {
            Room r = rooms.get(key);
            if (r != null) out.add(r);
        }
        return out;
    }

    private List<String> sortedFolders() {
        List<String> names = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(root)) {
            for (Path p : ds) {
                if (Files.isDirectory(p) && !p.getFileName().toString().startsWith(".")) {
                    names.add(p.getFileName().toString());
                }
            }
        } catch (IOException e) {
            log.warn("无法读取曲库根目录：{}", e.getMessage());
        }
        names.sort(Comparator.naturalOrder());
        return names;
    }

    /** 文件夹名 + 每个音频文件名与大小，作为是否需要重扫的依据 */
    private String signature(List<String> folders) {
        StringBuilder sb = new StringBuilder();
        for (String f : folders) {
            sb.append(f).append('|');
            List<String> files = new ArrayList<>();
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(root.resolve(f))) {
                for (Path p : ds) {
                    if (Files.isRegularFile(p)) {
                        // 标签可在不改文件大小的情况下修改，所以把 mtime 也纳入签名。
                        files.add(p.getFileName().toString() + ":" + Files.size(p) + ":"
                                + Files.getLastModifiedTime(p).toMillis());
                    }
                }
            } catch (IOException ignored) {}
            files.sort(Comparator.naturalOrder());
            sb.append(String.join(",", files)).append(';');
        }
        return sb.toString();
    }

    private List<Song> scanFolder(String key, Path dir) {
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) {
                if (Files.isRegularFile(p)) {
                    String ext = extOf(p.getFileName().toString());
                    if (AUDIO_EXT.contains(ext)) files.add(p);
                }
            }
        } catch (IOException e) {
            log.warn("无法读取房间文件夹 {}：{}", dir, e.getMessage());
        }
        files.sort(Comparator.comparing(p -> p.getFileName().toString(), String.CASE_INSENSITIVE_ORDER));
        // 先读整文件夹的标签再统一解析：方向判断需要同目录其他歌曲作为证据。
        List<SongMetadataResolver.Input> inputs = new ArrayList<>(files.size());
        for (Path p : files) inputs.add(SongMetadataResolver.read(p));
        List<SongMetadataResolver.Resolved> metadata = SongMetadataResolver.resolve(inputs);

        List<Song> result = new ArrayList<>();
        for (int i = 0; i < files.size(); i++) {
            Path p = files.get(i);
            String fileName = p.getFileName().toString();
            String ext = extOf(fileName);
            long size;
            try { size = Files.size(p); } catch (IOException e) { size = 0; }
            long duration = AudioProbe.durationMs(p, ext, size);
            // 用稳定的文件夹名生成 id：房间号改变后音频链接依旧有效
            String id = hash(key + "/" + fileName);
            SongMetadataResolver.Resolved m = metadata.get(i);
            result.add(new Song(id, m.title(), m.artist(), fileName, ext, size, duration, p));
        }
        return result;
    }

    private static String extOf(String name) {
        int i = name.lastIndexOf('.');
        return i < 0 ? "" : name.substring(i + 1).toLowerCase();
    }

    public static String hash(String s) {
        try {
            byte[] d = MessageDigest.getInstance("MD5").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 6; i++) sb.append(String.format("%02x", d[i]));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    public List<Room> rooms() { return activeRooms(); }

    /** 按房间号找房间 */
    public Room room(String code) {
        if (code == null) return null;
        String key = codeIndex.get(code.trim());
        return key == null ? null : rooms.get(key);
    }

    /** 按稳定文件夹名找房间 */
    public Room byKey(String key) { return key == null ? null : rooms.get(key); }

    public Song songById(String id) { return id == null ? null : allSongs.get(id); }

    /** 隐藏菜单用的房间清单（只显示当前存在的文件夹，按房间号排序） */
    public List<Map<String, Object>> summaries() {
        List<Room> list = activeRooms();
        list.sort(Comparator.comparing(Room::getCode));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Room r : list) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", r.getCode());
            m.put("name", r.getName());
            m.put("count", r.songsCopy().size());
            m.put("listeners", r.userCount());   // 实时在线人数，供 0924 房间菜单显示
            out.add(m);
        }
        return out;
    }
}
