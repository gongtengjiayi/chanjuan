package com.chanyuan.service;

import com.chanyuan.config.AppProperties;
import com.chanyuan.model.ChatMessage;
import com.chanyuan.model.Room;
import com.chanyuan.model.Song;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** WebSocket 会话、房间状态广播与播放推进的中心。 */
@Service
public class RealtimeHub {
    private static final Logger log = LoggerFactory.getLogger(RealtimeHub.class);

    private final MusicLibrary library;
    private final ChatStore chatStore;
    private final AppProperties props;
    private final ObjectMapper mapper;

    /** sessionId -> 会话 */
    private final Map<String, WebSocketSession> sessions = new ConcurrentHashMap<>();
    private final Map<String, String> sessionRoom = new ConcurrentHashMap<>();
    private final Map<String, String> sessionName = new ConcurrentHashMap<>();
    private final Set<String> chatLoaded = ConcurrentHashMap.newKeySet();
    /** sessionId -> 上传令牌：只有真正进入房间的会话才能上传歌曲 */
    private final Map<String, String> uploadTokens = new ConcurrentHashMap<>();
    /** 因意外掉线而暂时无人的房间 -> 宽限截止时间 */
    private final Map<String, Long> emptyGraceUntil = new ConcurrentHashMap<>();
    private long lastLibraryVersion = -1;

    public RealtimeHub(MusicLibrary library, ChatStore chatStore, AppProperties props, ObjectMapper mapper) {
        this.library = library;
        this.chatStore = chatStore;
        this.props = props;
        this.mapper = mapper;
    }

    public void onOpen(WebSocketSession session) {
        sessions.put(session.getId(), session);
    }

    /** @param intentional 主动离开或正常关闭；网络异常断联应传 false */
    public void onClose(WebSocketSession session, boolean intentional) {
        leave(session, intentional);
        sessions.remove(session.getId());
    }

    /** 处理客户端消息，解析失败时静默忽略 */
    public void onMessage(WebSocketSession session, Map<String, Object> msg) {
        String type = str(msg.get("type"));
        switch (type) {
            case "ping" -> pong(session, msg);
            case "leave" -> leave(session, true);
            case "join" -> join(session, msg);
            case "control" -> control(session, msg);
            case "chat" -> chat(session, msg);
            case "reportDuration" -> reportDuration(session, msg);
            case "trackEnded" -> trackEnded(session, msg);
            default -> { /* 忽略未知消息 */ }
        }
    }

    // ------------------------------------------------------------ 加入 / 离开

    private void join(WebSocketSession session, Map<String, Object> msg) {
        String name = str(msg.get("name")).trim().replaceAll("[\\p{Cntrl}]", "");
        String code = str(msg.get("room")).trim();
        if (name.isEmpty()) name = "听友";
        if (name.length() > 20) name = name.substring(0, 20);
        Room room = library.room(code);
        if (room == null || code.equals(props.getSecretCode())) {
            send(session, Map.of("type", "error", "text", "房间号不存在，请确认后重试"));
            return;
        }
        if (sessionRoom.containsKey(session.getId())) leave(session, true);

        long now = System.currentTimeMillis();
        boolean wasEmpty;
        synchronized (room) {
            wasEmpty = !room.hasUsers();
            room.endReconnectGrace();
            room.addUser(session.getId(), name);
            if (wasEmpty) {
                emptyGraceUntil.remove(room.getKey());
                room.unfreeze(now);
            }
            ensureChat(room);
        }
        // 存稳定的文件夹名，房间号被听众修改后已有会话不受影响
        sessionRoom.put(session.getId(), room.getKey());
        sessionName.put(session.getId(), name);
        String token = UUID.randomUUID().toString().replace("-", "");
        uploadTokens.put(session.getId(), token);

        Map<String, Object> joined = new LinkedHashMap<>();
        joined.put("type", "joined");
        joined.put("serverTime", System.currentTimeMillis());
        joined.put("you", Map.of("id", session.getId(), "name", name));
        joined.put("uploadToken", token);
        joined.put("state", room.snapshot(System.currentTimeMillis()));
        List<Song> songs = room.catalog();
        List<ChatMessage> history = room.chatCopy();
        joined.put("songs", songs);
        joined.put("chat", history);
        send(session, joined);
        broadcastState(room);
        log.info("{} 加入房间 {}（{} 人）", name, code, room.userCount());
    }

    private void ensureChat(Room room) {
        if (chatLoaded.add(room.getKey())) {
            for (ChatMessage m : chatStore.load(room.getKey())) room.addChat(m);
        }
    }

    private void leave(WebSocketSession session, boolean intentional) {
        String key = sessionRoom.remove(session.getId());
        String name = sessionName.remove(session.getId());
        uploadTokens.remove(session.getId());
        if (key == null) return;
        Room room = library.byKey(key);
        if (room == null) return;
        boolean changed;
        synchronized (room) {
            changed = room.removeUser(session.getId());
            if (!room.hasUsers()) {
                if (intentional) {
                    emptyGraceUntil.remove(room.getKey());
                    room.endReconnectGrace();
                    room.freeze(System.currentTimeMillis());
                } else if (room.isFrozen()) {
                    emptyGraceUntil.remove(room.getKey());
                } else {
                    long now = System.currentTimeMillis();
                    long graceMs = Math.max(0, props.getEmptyGraceMs());
                    if (graceMs == 0) {
                        emptyGraceUntil.remove(room.getKey());
                        room.endReconnectGrace();
                        room.freeze(now);
                    } else {
                        room.beginReconnectGrace();
                        emptyGraceUntil.put(room.getKey(), now + graceMs);
                        log.info("房间 {} 最后一位听众意外掉线，保留播放状态等待重连（{} ms）",
                                key, graceMs);
                    }
                }
            }
        }
        if (changed && room.hasUsers()) broadcastState(room);
        log.info("{} {}房间 {}（{} 人）", name, intentional ? "离开" : "断联", key, room.userCount());
    }

    // ------------------------------------------------------------ 控制指令

    private void control(WebSocketSession session, Map<String, Object> msg) {
        Room room = library.byKey(sessionRoom.get(session.getId()));
        if (room == null) return;
        String action = str(msg.get("action"));
        if ("setCode".equals(action)) { changeCode(session, room, str(msg.get("newCode"))); return; }
        long now = System.currentTimeMillis();
        boolean changed = false;
        String note = null;
        synchronized (room) {
            switch (action) {
                case "play" -> changed = room.play(now);
                case "pause" -> changed = room.pause(now);
                case "toggle" -> changed = room.snapshot(now).get("playing").equals(Boolean.TRUE)
                        ? room.pause(now) : room.play(now);
                case "next" -> changed = room.next(now, false);
                case "prev" -> changed = room.prev(now);
                case "seek" -> changed = room.seek(now, num(msg.get("positionMs")));
                case "mode" -> changed = room.setMode(str(msg.get("mode")));
                case "playNow" -> {
                    changed = room.playNow(str(msg.get("songId")), now);
                    if (changed) note = sessionName.get(session.getId()) + " 顶替播放了新歌曲";
                }
                case "playNext" -> {
                    changed = room.playNext(str(msg.get("songId")));
                    if (changed) note = sessionName.get(session.getId()) + " 设置了下一首播放";
                    else note = "当前正在播放的歌曲不能设为下一首";
                }
                case "reorder" -> changed = room.reorder(strList(msg.get("queue")));
                case "reorderUpcoming" -> changed = room.reorderUpcoming(strList(msg.get("queue")));
                case "resetOrder" -> changed = room.resetOrder();
                default -> { return; }
            }
        }
        // 合法指令一律回一次状态：即使幂等操作（重复设置同一模式 / 已暂停时再点暂停）
        // 没改变状态，也让发起者与房间内其他人立刻拿到最新状态，不出现「点了没反应」。
        broadcastState(room);
        if (note != null) broadcast(room, Map.of("type", "notice", "text", note,
                "serverTime", System.currentTimeMillis()));
    }

    /** 房间里的听众修改本房间的房间号 */
    private void changeCode(WebSocketSession session, Room room, String newCode) {
        String err = library.changeRoomCode(room.getKey(), newCode);
        if (err != null) { send(session, Map.of("type", "error", "text", err)); return; }
        broadcastState(room);
        broadcast(room, Map.of("type", "notice", "text",
                sessionName.getOrDefault(session.getId(), "听众") + " 把房间号改成了 " + newCode.trim(),
                "serverTime", System.currentTimeMillis()));
    }

    private void chat(WebSocketSession session, Map<String, Object> msg) {
        Room room = library.byKey(sessionRoom.get(session.getId()));
        if (room == null) return;
        String text = str(msg.get("text")).trim();
        if (text.isEmpty()) return;
        if (text.length() > 500) text = text.substring(0, 500);
        long now = System.currentTimeMillis();
        ChatMessage message;
        synchronized (room) {
            Map<String, Object> ctx = room.chatContext(now);
            message = new ChatMessage(
                    UUID.randomUUID().toString().substring(0, 8),
                    sessionName.getOrDefault(session.getId(), "听友"),
                    text, now,
                    (String) ctx.get("songId"),
                    (String) ctx.getOrDefault("songTitle", "尚未播放"),
                    ((Number) ctx.getOrDefault("positionMs", 0)).longValue());
            room.addChat(message);
        }
        chatStore.append(room.getKey(), message);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", "chat");
        out.put("serverTime", now);
        out.put("message", message);
        broadcast(room, out);
    }

    private void reportDuration(WebSocketSession session, Map<String, Object> msg) {
        Room room = library.byKey(sessionRoom.get(session.getId()));
        if (room == null) return;
        boolean changed;
        synchronized (room) {
            changed = room.setDuration(str(msg.get("songId")), num(msg.get("durationMs")));
        }
        if (changed) broadcastState(room);
    }

    private void trackEnded(WebSocketSession session, Map<String, Object> msg) {
        Room room = library.byKey(sessionRoom.get(session.getId()));
        if (room == null) return;
        boolean changed;
        synchronized (room) {
            changed = room.trackEnded(str(msg.get("songId")), System.currentTimeMillis());
        }
        if (changed) broadcastState(room);
    }

    private void pong(WebSocketSession session, Map<String, Object> msg) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", "pong");
        out.put("t", msg.get("t"));
        out.put("serverTime", System.currentTimeMillis());
        send(session, out);
    }

    // ------------------------------------------------------------ 定时推进

    /** 遍历有人的房间，以及最后一人意外掉线后仍在宽限期内的房间 */
    @Scheduled(fixedDelay = 400)
    public void tick() {
        long now = System.currentTimeMillis();
        // 曲库发生变化（网页上传、定时扫描到新歌）时，把最新歌单推给房间里的所有人
        long v = library.version();
        if (v != lastLibraryVersion) {
            lastLibraryVersion = v;
            for (Room room : library.rooms()) {
                if (room.hasUsers()) broadcastSongs(room);
            }
        }
        for (Room room : library.rooms()) {
            boolean grace = !room.hasUsers() && emptyGraceUntil.containsKey(room.getKey());
            if (room.isFrozen() || (!room.hasUsers() && !grace)) continue;
            boolean changed;
            synchronized (room) {
                if (room.isFrozen()) continue;
                if (!room.hasUsers()) {
                    Long deadline = emptyGraceUntil.get(room.getKey());
                    if (deadline == null || now >= deadline) {
                        emptyGraceUntil.remove(room.getKey());
                        room.endReconnectGrace();
                        room.freeze(now);
                        log.info("房间 {} 空闲宽限到期，已冻结播放进度", room.getKey());
                        continue;
                    }
                }
                changed = room.tick(now);
            }
            if (changed) broadcastState(room);
        }
    }

    // ------------------------------------------------------------ 发送

    public void broadcastState(Room room) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", "state");
        out.put("serverTime", System.currentTimeMillis());
        out.put("state", room.snapshot(System.currentTimeMillis()));
        broadcast(room, out);
    }

    /** 供上传服务使用：凭令牌找到「该听众当前所在的房间」，否则返回 null */
    public Room roomForUpload(String token) {
        if (token == null || token.isEmpty()) return null;
        for (Map.Entry<String, String> e : uploadTokens.entrySet()) {
            if (!e.getValue().equals(token)) continue;
            WebSocketSession s = sessions.get(e.getKey());
            String key = sessionRoom.get(e.getKey());
            if (s != null && s.isOpen() && key != null) return library.byKey(key);
        }
        return null;
    }

    /** 歌单更新后广播给房间内所有人（附带最新播放状态） */
    public void broadcastSongs(Room room) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", "songs");
        out.put("serverTime", System.currentTimeMillis());
        out.put("songs", room.catalog());
        out.put("state", room.snapshot(System.currentTimeMillis()));
        broadcast(room, out);
    }

    private void broadcast(Room room, Map<String, Object> payload) {
        String json;
        try { json = mapper.writeValueAsString(payload); } catch (Exception e) { return; }
        TextMessage tm = new TextMessage(json);
        List<String> ids;
        synchronized (room) {
            ids = new ArrayList<>();
            for (Map<String, String> u : room.usersList()) ids.add(u.get("id"));
        }
        for (String id : ids) {
            WebSocketSession s = sessions.get(id);
            if (s != null && s.isOpen()) sendRaw(s, tm);
        }
    }

    private void send(WebSocketSession session, Map<String, Object> payload) {
        try { sendRaw(session, new TextMessage(mapper.writeValueAsString(payload))); }
        catch (Exception e) { log.debug("序列化消息失败：{}", e.getMessage()); }
    }

    private void sendRaw(WebSocketSession session, TextMessage tm) {
        try {
            synchronized (session) {
                if (session.isOpen()) session.sendMessage(tm);
            }
        } catch (IOException e) {
            log.debug("发送失败（{}）：{}", session.getId(), e.getMessage());
        }
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }
    private static long num(Object o) {
        if (o instanceof Number n) return n.longValue();
        try { return Long.parseLong(String.valueOf(o)); } catch (Exception e) { return 0; }
    }
    @SuppressWarnings("unchecked")
    private static List<String> strList(Object o) {
        if (!(o instanceof List<?> l)) return List.of();
        List<String> out = new ArrayList<>();
        for (Object x : l) out.add(String.valueOf(x));
        return out;
    }
}
