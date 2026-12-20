package com.chanyuan.model;

/** 一条聊天消息。发送瞬间的歌曲与歌曲内位置会随消息一起保存。 */
public class ChatMessage {
    private String id;
    private String name;
    private String text;
    /** 服务端 epoch 毫秒 */
    private long time;
    private String songId;
    private String songTitle;
    /** 发送时当前歌曲播放到的位置（毫秒） */
    private long positionMs;

    public ChatMessage() {}

    public ChatMessage(String id, String name, String text, long time,
                       String songId, String songTitle, long positionMs) {
        this.id = id;
        this.name = name;
        this.text = text;
        this.time = time;
        this.songId = songId;
        this.songTitle = songTitle;
        this.positionMs = positionMs;
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getText() { return text; }
    public void setText(String text) { this.text = text; }
    public long getTime() { return time; }
    public void setTime(long time) { this.time = time; }
    public String getSongId() { return songId; }
    public void setSongId(String songId) { this.songId = songId; }
    public String getSongTitle() { return songTitle; }
    public void setSongTitle(String songTitle) { this.songTitle = songTitle; }
    public long getPositionMs() { return positionMs; }
    public void setPositionMs(long positionMs) { this.positionMs = positionMs; }
}
