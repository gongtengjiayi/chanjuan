package com.chanyuan.service;

import com.chanyuan.config.AppProperties;
import com.chanyuan.model.ChatMessage;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

/** 聊天记录以 JSONL 追加写盘，重启后仍在；每条消息自带歌曲语境。 */
@Service
public class ChatStore {
    private static final Logger log = LoggerFactory.getLogger(ChatStore.class);
    private final Path dir;
    private final ObjectMapper mapper;
    private final int limit;

    public ChatStore(AppProperties props, ObjectMapper mapper) {
        this.dir = Paths.get(props.getDataDir()).toAbsolutePath().normalize().resolve("chat");
        this.mapper = mapper;
        this.limit = props.getChatHistoryLimit();
        try { Files.createDirectories(dir); } catch (IOException e) { log.warn("无法创建聊天目录：{}", e.getMessage()); }
    }

    public List<ChatMessage> load(String roomCode) {
        Path f = file(roomCode);
        if (!Files.isRegularFile(f)) return List.of();
        try {
            List<String> lines = Files.readAllLines(f, StandardCharsets.UTF_8);
            int from = Math.max(0, lines.size() - limit);
            List<ChatMessage> out = new ArrayList<>();
            for (int i = from; i < lines.size(); i++) {
                String line = lines.get(i).trim();
                if (!line.isEmpty()) {
                    try { out.add(mapper.readValue(line, ChatMessage.class)); } catch (Exception ignored) {}
                }
            }
            return out;
        } catch (IOException e) {
            log.warn("读取聊天记录失败 {}: {}", f, e.getMessage());
            return List.of();
        }
    }

    public void append(String roomCode, ChatMessage msg) {
        try {
            String line = mapper.writeValueAsString(msg) + "\n";
            Files.writeString(file(roomCode), line, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            log.warn("写入聊天记录失败：{}", e.getMessage());
        }
    }

    /** 用稳定的文件夹名做哈希当文件名：房间号被修改后聊天记录仍然连续 */
    private Path file(String roomKey) {
        return dir.resolve(MusicLibrary.hash(roomKey) + ".jsonl");
    }
}
