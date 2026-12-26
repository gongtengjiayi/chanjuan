package com.chanyuan.model;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 一个房间 = 一个歌单 = 服务器上的一个文件夹。
 *
 * 房间本身不播放音频：音频由每个客户端通过 HTTP Range 自行拉取，
 * 服务端只维护一份「播放状态」（当前歌曲 / 锚点时间 / 队列 / 模式），
 * 客户端依据服务端时间对齐 audio.currentTime，从而实现「一起听」。
 *
 * 所有公共方法都同步在 room 实例上，保证多人同时操作时状态一致。
 */
public class Room {
    public static final String MODE_LOOP = "LOOP";
    public static final String MODE_SINGLE = "SINGLE";
    public static final String MODE_SHUFFLE = "SHUFFLE";

    /** 文件夹名：房间的稳定标识，房间号改变时不变（聊天记录、分配表都用它） */
    private final String key;
    /** 对外房间号，听众可以在页面里修改 */
    private String code;
    private final String name;
    private final Path folder;

    /** 文件夹里的原始歌单顺序 */
    private List<Song> songs = new ArrayList<>();
    private final Map<String, Song> songById = new HashMap<>();
    /** 播放队列（可重排），元素是 songId */
    private final List<String> queue = new ArrayList<>();
    /**
     * 接下来真正会播放的歌曲计划（由 next 按顺序消费）。
     * 顺序播放是一圈队列；随机播放是一轮洗牌；单曲循环是重复当前曲。
     * 它不是对外可编辑的歌单：snapshot 只返回其中可供界面预览的前缀 upcoming。
     */
    private final Deque<String> plan = new ArrayDeque<>();
    /** 房间实际切歌历史，独立于洗牌和待播计划。 */
    private static final int HISTORY_LIMIT = 500;
    private final Deque<String> played = new ArrayDeque<>();
    /** 客户端上报覆盖的歌曲时长 */
    private final Map<String, Long> knownDurations = new HashMap<>();

    private String currentSongId;
    /** 播放锚点：position = now - anchorTime */
    private long anchorTime;
    private long pausedPosition;
    private boolean playing;
    private String mode = MODE_LOOP;
    /** 「下一首播放」优先指定的歌曲 */
    private String nextSongId;

    /** 房间无人时冻结：不推进状态、不参与调度，节省资源 */
    private boolean frozen = true;
    /** 最后一人意外断联后的短暂宽限：无人但仍像有人在时一样推进，方便原进度重连 */
    private boolean reconnectGrace = false;
    /** 是否被听众手动暂停过：决定新人进入时是否自动恢复播放 */
    private boolean userPaused = false;

    /** sessionId -> 名称 */
    private final LinkedHashMap<String, String> users = new LinkedHashMap<>();
    private final List<ChatMessage> chatHistory = new ArrayList<>();

    private int chatLimit = 200;

    public Room(String key, String code, String name, Path folder) {
        this.key = key;
        this.code = code;
        this.name = name;
        this.folder = folder;
    }

    // ---------------------------------------------------------------- 基础

    public String getKey() { return key; }
    public String getCode() { return code; }
    public synchronized void setCode(String code) { this.code = code; }
    public String getName() { return name; }
    public Path getFolder() { return folder; }
    public int getChatLimit() { return chatLimit; }
    public void setChatLimit(int chatLimit) { this.chatLimit = chatLimit; }

    /** 仅排序浏览用副本，播放计划仍使用原始曲序。 */
    public List<Song> catalog() {
        List<Song> result = songsCopy();
        result.sort(Song.TITLE_ORDER);
        return result;
    }

    public synchronized List<Song> songsCopy() { return new ArrayList<>(songs); }
    public synchronized Song song(String id) { return id == null ? null : songById.get(id); }

    /** 重扫曲库后更新歌单，尽量保持当前歌曲与队列位置 */
    public synchronized void replaceSongs(List<Song> newSongs) {
        this.songs = new ArrayList<>(newSongs);
        songById.clear();
        for (Song s : newSongs) songById.put(s.getId(), s);
        queue.removeIf(id -> !songById.containsKey(id));
        played.removeIf(id -> !songById.containsKey(id));
        for (Song s : newSongs) if (!queue.contains(s.getId())) queue.add(s.getId());
        if (currentSongId == null || !songById.containsKey(currentSongId)) {
            currentSongId = queue.isEmpty() ? null : queue.get(0);
            pausedPosition = 0;
            anchorTime = System.currentTimeMillis();
            playing = false;
        }
        if (nextSongId != null && !songById.containsKey(nextSongId)) nextSongId = null;
        rebuildPlan();
    }

    public synchronized long position(long now) {
        long p = (playing && !frozen) ? now - anchorTime : pausedPosition;
        long d = currentDuration();
        if (d > 0 && p > d) p = d;
        return Math.max(0, p);
    }

    public synchronized long currentDuration() {
        if (currentSongId == null) return 0;
        Long known = knownDurations.get(currentSongId);
        if (known != null && known > 0) return known;
        Song s = songById.get(currentSongId);
        return s == null ? 0 : s.getDurationMs();
    }

    public synchronized Song currentSong() {
        return currentSongId == null ? null : songById.get(currentSongId);
    }

    public synchronized Map<String, Object> snapshot(long now) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("name", name);
        m.put("currentSongId", currentSongId);
        m.put("currentIndex", queue.indexOf(currentSongId));
        m.put("playing", playing && !frozen);
        m.put("positionMs", position(now));
        m.put("durationMs", currentDuration());
        m.put("mode", mode);
        m.put("nextSongId", nextSongId);
        m.put("queue", new ArrayList<>(queue));
        m.put("upcoming", upcomingPreview());
        m.put("frozen", frozen);
        m.put("users", usersList());
        return m;
    }

    public synchronized List<Map<String, String>> usersList() {
        List<Map<String, String>> list = new ArrayList<>();
        for (Map.Entry<String, String> e : users.entrySet()) {
            Map<String, String> u = new LinkedHashMap<>();
            u.put("id", e.getKey());
            u.put("name", e.getValue());
            list.add(u);
        }
        return list;
    }

    public synchronized int userCount() { return users.size(); }
    public synchronized boolean hasUsers() { return !users.isEmpty(); }
    public synchronized boolean isFrozen() { return frozen; }

    // ------------------------------------------------------------ 用户进出

    public synchronized boolean addUser(String sessionId, String name) {
        return users.put(sessionId, name) == null;
    }

    public synchronized boolean removeUser(String sessionId) {
        return users.remove(sessionId) != null;
    }

    /** 最后一人离开时调用：定格播放位置，房间不再推进 */
    public synchronized void freeze(long now) {
        if (frozen || !users.isEmpty()) return;
        pausedPosition = position(now);
        playing = false;
        anchorTime = 0;
        frozen = true;
        reconnectGrace = false;
    }

    /** 最后一人意外掉线：暂时仍允许自动切歌与推进，等待其重连 */
    public synchronized void beginReconnectGrace() {
        if (!frozen && users.isEmpty()) reconnectGrace = true;
    }

    /** 有人重新加入或房间已到期时结束宽限 */
    public synchronized void endReconnectGrace() {
        reconnectGrace = false;
    }

    private boolean hasListenersOrGrace() {
        return !users.isEmpty() || reconnectGrace;
    }

    /** 第一个人进入时调用：按冻结前的播放意图恢复 */
    public synchronized void unfreeze(long now) {
        if (!frozen || users.isEmpty()) return;
        frozen = false;
        // 只要不是听众手动暂停的，房间里一有人就继续（或开始）播放；无人期间一直冻结
        if (!userPaused && currentSongId != null) {
            playing = true;
            anchorTime = now - pausedPosition;
        } else {
            playing = false;
        }
    }

    // ------------------------------------------------------------ 播放控制

    private void setCurrent(String songId, long now, boolean rememberPrevious) {
        if (rememberPrevious && currentSongId != null && !currentSongId.equals(songId)) {
            played.addLast(currentSongId);
            if (played.size() > HISTORY_LIMIT) played.removeFirst();
        }
        currentSongId = songId;
        pausedPosition = 0;
        anchorTime = now;
        playing = !frozen && hasListenersOrGrace();
        userPaused = false;
    }

    public synchronized boolean play(long now) {
        if (currentSongId == null || playing) return false;
        long d = currentDuration();
        if (d > 0 && pausedPosition >= d - 100) pausedPosition = 0;
        anchorTime = now - pausedPosition;
        playing = !frozen && hasListenersOrGrace();
        userPaused = false;
        return true;
    }

    public synchronized boolean pause(long now) {
        if (!playing) return false;
        pausedPosition = position(now);
        playing = false;
        userPaused = true;
        return true;
    }

    public synchronized boolean seek(long now, long ms) {
        if (currentSongId == null) return false;
        long d = currentDuration();
        if (d > 0) ms = Math.max(0, Math.min(ms, d - 100));
        pausedPosition = Math.max(0, ms);
        if (playing) anchorTime = now - pausedPosition;
        return true;
    }

    public synchronized boolean setMode(String newMode) {
        if (!MODE_LOOP.equals(newMode) && !MODE_SINGLE.equals(newMode) && !MODE_SHUFFLE.equals(newMode)) return false;
        if (mode.equals(newMode)) return false;
        mode = newMode;
        rebuildPlan();
        return true;
    }

    /**
     * 从 anchor 开始补一整段计划。plan 可以比界面展示的 upcoming 更长：
     * 队列跨轮时 next 直接消费 plan，不会在切歌瞬间重新抽签导致预告失真。
     */
    private void appendRound(String anchor) {
        int n = queue.size();
        if (n == 0 || anchor == null) return;
        if (!queue.contains(anchor)) anchor = queue.get(0);
        if (MODE_SINGLE.equals(mode)) {
            for (int i = 0; i < n; i++) plan.addLast(anchor);
        } else if (MODE_SHUFFLE.equals(mode)) {
            List<String> rest = new ArrayList<>(queue);
            rest.removeIf(anchor::equals);
            Collections.shuffle(rest, ThreadLocalRandom.current());
            plan.addAll(rest);
            // 一轮必须覆盖全部歌曲；把本轮起点放最后，保证不立即重复，且下一轮有明确锚点。
            plan.addLast(anchor);
        } else {
            int i = queue.indexOf(anchor);
            for (int k = 1; k <= n; k++) plan.addLast(queue.get((i + k) % n));
        }
    }

    /** 从头生成：有「下一首播放」时先播放它，之后按新模式从它继续。 */
    private void rebuildPlan() {
        plan.clear();
        if (queue.isEmpty()) return;
        boolean override = nextSongId != null && queue.contains(nextSongId);
        String anchor = override ? nextSongId
                : (currentSongId != null && queue.contains(currentSongId) ? currentSongId : queue.get(0));
        if (override) plan.addLast(nextSongId);
        appendRound(anchor);
    }

    /** 补足到至少 N 个未来切歌，保证自动切歌始终消费同一份已确定的计划。 */
    private void ensurePlan() {
        if (queue.isEmpty()) { plan.clear(); return; }
        if (plan.isEmpty()) { rebuildPlan(); return; }
        String last = plan.peekLast();
        if (last == null || !queue.contains(last)) { rebuildPlan(); return; }
        if (plan.size() < queue.size()) appendRound(last);
    }

    /**
     * 给客户端的真实预告：只包含还没播放的曲目。
     * 顺序/随机展示到回到本轮起点之前（不重复展示当前曲）；单曲循环只展示下一次重播。
     * 「下一首播放」已排在第一，所以它之后仍额外包含一首，直到再次回到它。
     */
    private List<String> upcomingPreview() {
        ensurePlan();
        List<String> out = new ArrayList<>();
        if (plan.isEmpty()) return out;
        int n = queue.size();
        boolean override = nextSongId != null && queue.contains(nextSongId);
        int count;
        if (MODE_SINGLE.equals(mode)) count = 1;
        else count = Math.min(plan.size(), Math.max(1, n - (override ? 0 : 1)));
        for (String id : plan) {
            if (out.size() >= count) break;
            out.add(id);
        }
        return out;
    }

    /** @param auto true 表示歌曲自然播完触发（单曲循环会重播） */
    public synchronized boolean next(long now, boolean auto) {
        if (queue.isEmpty()) return false;
        boolean override = nextSongId != null && queue.contains(nextSongId);
        String target;
        if (override) {
            target = nextSongId;
            nextSongId = null;
        } else if (MODE_SINGLE.equals(mode) && !auto) {
            // 手动下一首在单曲循环下仍然跳歌；自然播完才重播当前曲。
            int i = queue.indexOf(currentSongId);
            target = queue.get((i + 1 + queue.size()) % queue.size());
            plan.clear();
        } else {
            ensurePlan();
            target = plan.isEmpty() ? currentSongId : plan.removeFirst();
        }
        if (override && !plan.isEmpty() && target.equals(plan.peekFirst())) plan.removeFirst();
        setCurrent(target, now, true);
        ensurePlan();
        return true;
    }

    public synchronized boolean prev(long now) {
        if (queue.isEmpty()) return false;
        if (MODE_SHUFFLE.equals(mode)) {
            // 回退不再写入历史，否则连续按上一首会在两首歌之间往返。
            while (!played.isEmpty() && played.peekLast().equals(currentSongId)) played.removeLast();
            if (played.isEmpty()) return seek(now, 0);
            String previous = played.removeLast();
            if (previous.equals(nextSongId)) {
                nextSongId = null;
                if (previous.equals(plan.peekFirst())) plan.removeFirst();
            }
            if (nextSongId == null) plan.addFirst(currentSongId);
            setCurrent(previous, now, false);
            return true;
        }
        if (position(now) > 3000) {
            return seek(now, 0);
        }
        int i = queue.indexOf(currentSongId);
        String target = queue.get((i - 1 + queue.size()) % queue.size());
        setCurrent(target, now, true);
        rebuildPlan();
        return true;
    }

    /** 立即顶替播放 */
    public synchronized boolean playNow(String songId, long now) {
        if (!songById.containsKey(songId)) return false;
        if (!queue.contains(songId)) {
            int i = queue.indexOf(currentSongId);
            queue.add(Math.min(i + 1, queue.size()), songId);
        }
        setCurrent(songId, now, true);
        nextSongId = null;
        rebuildPlan();
        return true;
    }

    /** 设为下一首播放（优先级高于当前播放模式） */
    public synchronized boolean playNext(String songId) {
        if (songId == null || !songById.containsKey(songId)) return false;
        if (songId.equals(currentSongId)) return false;
        nextSongId = songId;
        rebuildPlan();
        return true;
    }

    /** 调整播放顺序；当前歌曲保持不变，不会打断播放 */
    public synchronized boolean reorder(List<String> ids) {
        if (ids == null || ids.size() != queue.size()) return false;
        Set<String> distinct = new LinkedHashSet<>(ids);
        if (distinct.size() != queue.size()) return false;
        if (!distinct.containsAll(queue)) return false;
        queue.clear();
        queue.addAll(ids);
        nextSongId = null;
        rebuildPlan();
        return true;
    }

    /**
     * 调整「接下来真正播放」的预览顺序。
     * 传入的 ids 必须恰好是当前 upcoming 的一个排列（不能借机增删歌曲）。
     * 顺序循环时会同步改写基础队列；随机播放时只改写本轮固定顺序，并保持后续轮次可继续。
     */
    public synchronized boolean reorderUpcoming(List<String> ids) {
        if (ids == null || queue.isEmpty() || MODE_SINGLE.equals(mode)) return false;
        List<String> preview = upcomingPreview();
        if (ids.size() != preview.size()) return false;
        Set<String> distinct = new LinkedHashSet<>(ids);
        if (distinct.size() != ids.size() || !distinct.equals(new LinkedHashSet<>(preview))) return false;
        if (ids.equals(preview)) return false;
        int n = queue.size();
        boolean override = nextSongId != null && queue.contains(nextSongId);
        if (MODE_LOOP.equals(mode)) {
            if (override) {
                // 有「下一首播放」时预览是完整的一圈：队列本身按这圈排列，新的第一首成为优先曲。
                queue.clear();
                queue.addAll(ids);
                nextSongId = ids.get(0);
            } else {
                if (n <= 1) return false;
                List<String> nextQueue = new ArrayList<>();
                nextQueue.add(currentSongId);
                nextQueue.addAll(ids);
                queue.clear();
                queue.addAll(nextQueue);
                nextSongId = null;
            }
            rebuildPlan();
            return true;
        }
        // 随机播放：本轮其余曲目已经展示，直接替换本轮尚未播放的前缀；
        // 之后仍由 appendRound 生成完整的新一轮，不会因为调整而重复或漏歌。
        plan.clear();
        plan.addAll(ids);
        if (override) {
            nextSongId = ids.get(0);
        } else {
            plan.addLast(currentSongId);
        }
        ensurePlan();
        return true;
    }

    public synchronized boolean resetOrder() {
        List<String> original = new ArrayList<>();
        for (Song s : songs) original.add(s.getId());
        if (original.equals(queue)) return false;
        queue.clear();
        queue.addAll(original);
        nextSongId = null;
        rebuildPlan();
        return true;
    }

    public synchronized boolean setDuration(String songId, long ms) {
        if (songId == null || !songById.containsKey(songId) || ms <= 0 || ms > 24 * 3600_000L) return false;
        Long old = knownDurations.get(songId);
        if (old != null && Math.abs(old - ms) < 500) return false;
        knownDurations.put(songId, ms);
        Song s = songById.get(songId);
        if (s != null) s.setDurationMs(ms);
        return true;
    }

    /** 客户端 audio 播完上报；服务端校验歌曲未变且确实到达尾部才切歌 */
    public synchronized boolean trackEnded(String songId, long now) {
        if (frozen || users.isEmpty() || !playing || !songId.equals(currentSongId)) return false;
        long d = currentDuration();
        if (d <= 0 || position(now) < d - 800) return false;
        if (MODE_SINGLE.equals(mode) && nextSongId == null) {
            setCurrent(currentSongId, now, true);
        } else {
            next(now, true);
        }
        return true;
    }

    /** 定时推进：对有人或处于掉线宽限期的房间生效，其它无人房间跳过 */
    public synchronized boolean tick(long now) {
        if (frozen || !hasListenersOrGrace() || !playing) return false;
        long d = currentDuration();
        if (d <= 0) return false;
        if (position(now) < d - 150) return false;
        if (MODE_SINGLE.equals(mode) && nextSongId == null) {
            setCurrent(currentSongId, now, true);
        } else {
            next(now, true);
        }
        return true;
    }

    // -------------------------------------------------------------- 聊天

    public synchronized Map<String, Object> chatContext(long now) {
        Map<String, Object> m = new LinkedHashMap<>();
        Song s = currentSong();
        m.put("songId", s == null ? null : s.getId());
        m.put("songTitle", s == null ? "尚未播放" : s.getTitle());
        m.put("positionMs", s == null ? 0 : position(now));
        return m;
    }

    public synchronized void addChat(ChatMessage msg) {
        chatHistory.add(msg);
        while (chatHistory.size() > chatLimit) chatHistory.remove(0);
    }

    public synchronized List<ChatMessage> chatCopy() {
        return Collections.unmodifiableList(new ArrayList<>(chatHistory));
    }
}
