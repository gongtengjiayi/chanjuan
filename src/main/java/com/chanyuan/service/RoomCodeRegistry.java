package com.chanyuan.service;

import com.chanyuan.config.AppProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 房间号分配表：文件夹名 -> 房间号，落盘到 server-data/room-codes.json。
 *
 * 规则：
 *  - 每次扫描按「文件夹名」排序，对还没有房间号的文件夹依次赋予递增的最小可用编号（0001、0002……，跳过菜单口令）。
 *  - 已经存在的编号一律保留，因此听众在页面里改过的房间号不会被自动扫描覆盖。
 *  - 文件夹被删除时回收它的编号，之后新建的文件夹可以复用。
 */
@Service
public class RoomCodeRegistry {
    private static final Logger log = LoggerFactory.getLogger(RoomCodeRegistry.class);
    private final Path file;
    private final ObjectMapper mapper;
    private final String secretCode;
    private final Map<String, String> codes = new LinkedHashMap<>();

    public RoomCodeRegistry(AppProperties props, ObjectMapper mapper) {
        this.file = Paths.get(props.getDataDir()).toAbsolutePath().normalize().resolve("room-codes.json");
        this.mapper = mapper;
        this.secretCode = props.getSecretCode();
        load();
    }

    private void load() {
        if (!Files.isRegularFile(file)) return;
        try {
            Map<String, String> saved = mapper.readValue(Files.readString(file, StandardCharsets.UTF_8),
                    mapper.getTypeFactory().constructMapType(LinkedHashMap.class, String.class, String.class));
            saved.forEach((k, v) -> { if (valid(v)) codes.put(k, v); });
            log.info("已载入房间号分配表（{} 个）：{}", codes.size(), file);
        } catch (Exception e) {
            log.warn("房间号分配表读取失败，将重新分配：{}", e.getMessage());
        }
    }

    /** 与当前文件夹列表对齐；返回是否发生变动 */
    public synchronized boolean reconcile(List<String> sortedFolders) {
        Set<String> current = new HashSet<>(sortedFolders);
        boolean changed = codes.keySet().retainAll(current);

        Set<String> used = new HashSet<>();
        for (String f : sortedFolders) {
            String c = codes.get(f);
            if (c == null || c.equals(secretCode) || !used.add(c)) {
                codes.remove(f);
                changed = true;
            }
        }
        for (String f : sortedFolders) {
            if (!codes.containsKey(f)) {
                String c = nextFree(used);
                codes.put(f, c);
                used.add(c);
                changed = true;
                log.info("自动分配房间号：{} -> {}", f, c);
            }
        }
        if (changed) save();
        return changed;
    }

    private String nextFree(Set<String> used) {
        for (int i = 1; i < 100000; i++) {
            String c = String.format("%04d", i);
            if (!c.equals(secretCode) && !used.contains(c)) return c;
        }
        throw new IllegalStateException("没有可用的房间号");
    }

    /** 听众修改房间号；成功返回 null，失败返回提示文字 */
    public synchronized String change(String folder, String newCode) {
        if (!valid(newCode)) return "房间号只能是 1~12 位数字";
        if (newCode.equals(secretCode)) return "该房间号是保留口令，不能作为房间号";
        if (!codes.containsKey(folder)) return "房间不存在";
        for (Map.Entry<String, String> e : codes.entrySet()) {
            if (!e.getKey().equals(folder) && e.getValue().equals(newCode)) {
                return "该房间号已被「" + e.getKey() + "」使用";
            }
        }
        if (newCode.equals(codes.get(folder))) return "新房间号和现在的一样";
        codes.put(folder, newCode);
        save();
        return null;
    }

    public synchronized Map<String, String> snapshot() { return new LinkedHashMap<>(codes); }
    public synchronized String codeOf(String folder) { return codes.get(folder); }
    public synchronized List<String> folders() { return new ArrayList<>(codes.keySet()); }

    private static boolean valid(String c) {
        return c != null && c.matches("\\d{1,12}");
    }

    private void save() {
        try {
            Files.createDirectories(file.getParent());
            mapper.writerWithDefaultPrettyPrinter().writeValue(file.toFile(), codes);
        } catch (IOException e) {
            log.warn("房间号分配表保存失败：{}", e.getMessage());
        }
    }
}
