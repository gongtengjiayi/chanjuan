package com.chanyuan.model;

import com.fasterxml.jackson.annotation.JsonIgnore;

import java.nio.file.Path;

/** 曲库里的一首歌。path 只在服务端使用，不会发给前端。 */
public class Song {
    private String id;
    private String title;
    private String artist;
    private String fileName;
    private String ext;
    private long size;
    private long durationMs;

    @JsonIgnore
    private Path path;

    public Song() {}

    public Song(String id, String title, String artist, String fileName, String ext, long size, long durationMs, Path path) {
        this.id = id;
        this.title = title;
        this.artist = artist;
        this.fileName = fileName;
        this.ext = ext;
        this.size = size;
        this.durationMs = durationMs;
        this.path = path;
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getArtist() { return artist; }
    public void setArtist(String artist) { this.artist = artist; }
    public String getFileName() { return fileName; }
    public void setFileName(String fileName) { this.fileName = fileName; }
    public String getExt() { return ext; }
    public void setExt(String ext) { this.ext = ext; }
    public long getSize() { return size; }
    public void setSize(long size) { this.size = size; }
    public long getDurationMs() { return durationMs; }
    public void setDurationMs(long durationMs) { this.durationMs = durationMs; }
    public Path getPath() { return path; }
    public void setPath(Path path) { this.path = path; }
}
