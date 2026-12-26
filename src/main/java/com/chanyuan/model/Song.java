package com.chanyuan.model;

import com.fasterxml.jackson.annotation.JsonIgnore;

import java.nio.file.Path;

/** 曲库里的一首歌。path 只在服务端使用，不会发给前端。 */
public class Song {
    private String id;
    private String title;
    @JsonIgnore
    private String sortKey = "";

    private static final com.ibm.icu.text.Transliterator PINYIN =
            com.ibm.icu.text.Transliterator.getInstance("Han-Latin; Latin-ASCII");

    private void updateSortKey() {
        String name = title == null || title.isBlank() ? fileName : title;
        String normalized = java.text.Normalizer.normalize(name == null ? "" : name,
                java.text.Normalizer.Form.NFKC).strip();
        synchronized (PINYIN) {
            sortKey = PINYIN.transliterate(normalized).toUpperCase(java.util.Locale.ROOT).replace(" ", "");
        }
    }

    public String getInitial() {
        if (sortKey.isEmpty() || sortKey.charAt(0) < 'A' || sortKey.charAt(0) > 'Z') return "#";
        return sortKey.substring(0, 1);
    }

    public static final java.util.Comparator<Song> TITLE_ORDER = java.util.Comparator
            .comparing((Song song) -> "#".equals(song.getInitial()))
            .thenComparing(song -> song.sortKey);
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
        updateSortKey();
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; updateSortKey(); }
    public String getArtist() { return artist; }
    public void setArtist(String artist) { this.artist = artist; }
    public String getFileName() { return fileName; }
    public void setFileName(String fileName) { this.fileName = fileName; updateSortKey(); }
    public String getExt() { return ext; }
    public void setExt(String ext) { this.ext = ext; }
    public long getSize() { return size; }
    public void setSize(long size) { this.size = size; }
    public long getDurationMs() { return durationMs; }
    public void setDurationMs(long durationMs) { this.durationMs = durationMs; }
    public Path getPath() { return path; }
    public void setPath(Path path) { this.path = path; }
}
