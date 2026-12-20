package com.chanyuan.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "chanyuan")
public class AppProperties {
    /** 曲库根目录，每个子文件夹是一个房间 */
    private String musicRoot = "./music";
    /** 运行数据目录（聊天记录等） */
    private String dataDir = "./server-data";
    /** 隐藏房间菜单口令 */
    private String secretCode = "0924";
    /** 每个房间保留的聊天条数 */
    private int chatHistoryLimit = 200;
    /** 自动扫描曲库文件夹的间隔（毫秒） */
    private long scanIntervalMs = 30000;

    public String getMusicRoot() { return musicRoot; }
    public void setMusicRoot(String musicRoot) { this.musicRoot = musicRoot; }
    public String getDataDir() { return dataDir; }
    public void setDataDir(String dataDir) { this.dataDir = dataDir; }
    public String getSecretCode() { return secretCode; }
    public void setSecretCode(String secretCode) { this.secretCode = secretCode; }
    public int getChatHistoryLimit() { return chatHistoryLimit; }
    public void setChatHistoryLimit(int chatHistoryLimit) { this.chatHistoryLimit = chatHistoryLimit; }
    public long getScanIntervalMs() { return scanIntervalMs; }
    public void setScanIntervalMs(long scanIntervalMs) { this.scanIntervalMs = scanIntervalMs; }
}
