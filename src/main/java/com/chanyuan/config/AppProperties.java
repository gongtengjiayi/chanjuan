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
    /** 最后一位听众意外掉线后，保留房间播放进度等待重连的时间（毫秒） */
    private long emptyGraceMs = 60000;
    /** 单首上传歌曲 / zip 内单个条目的最大体积（MB），默认 500MB */
    private long uploadMaxFileMb = 500;
    /** 单个 zip 压缩包的最大体积（MB），默认 10240MB = 10GB */
    private long uploadMaxZipMb = 10240;
    /** 一个 zip 最多解压出来的总数据量（MB），防止压缩包炸弹；默认 20480MB = 20GB */
    private long uploadMaxExtractMb = 20480;
    /** 一个 zip 最多允许的条目数 */
    private int uploadMaxZipEntries = 20000;
    /** zip 落盘解压的临时目录，留空则用 data-dir/tmp */
    private String uploadTmpDir = "";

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
    public long getEmptyGraceMs() { return emptyGraceMs; }
    public void setEmptyGraceMs(long emptyGraceMs) { this.emptyGraceMs = emptyGraceMs; }
    public long getUploadMaxFileMb() { return uploadMaxFileMb; }
    public void setUploadMaxFileMb(long uploadMaxFileMb) { this.uploadMaxFileMb = uploadMaxFileMb; }
    public long getUploadMaxZipMb() { return uploadMaxZipMb; }
    public void setUploadMaxZipMb(long uploadMaxZipMb) { this.uploadMaxZipMb = uploadMaxZipMb; }
    public long getUploadMaxExtractMb() { return uploadMaxExtractMb; }
    public void setUploadMaxExtractMb(long uploadMaxExtractMb) { this.uploadMaxExtractMb = uploadMaxExtractMb; }
    public int getUploadMaxZipEntries() { return uploadMaxZipEntries; }
    public void setUploadMaxZipEntries(int uploadMaxZipEntries) { this.uploadMaxZipEntries = uploadMaxZipEntries; }
    public String getUploadTmpDir() { return uploadTmpDir; }
    public void setUploadTmpDir(String uploadTmpDir) { this.uploadTmpDir = uploadTmpDir; }
}
