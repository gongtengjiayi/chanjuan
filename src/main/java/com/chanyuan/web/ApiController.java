package com.chanyuan.web;

import com.chanyuan.config.AppProperties;
import com.chanyuan.model.Room;
import com.chanyuan.service.MusicLibrary;
import com.chanyuan.service.UploadService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
public class ApiController {
    private final MusicLibrary library;
    private final AppProperties props;
    private final UploadService uploadService;

    public ApiController(MusicLibrary library, AppProperties props, UploadService uploadService) {
        this.library = library;
        this.props = props;
        this.uploadService = uploadService;
    }

    /** 隐藏房间菜单：只有主界面输入了口令房间号才会调用；附带每个房间的实时在线人数 */
    @GetMapping("/api/rooms")
    public ResponseEntity<?> rooms(@RequestParam(required = false) String key) {
        if (!props.getSecretCode().equals(key)) {
            return ResponseEntity.notFound().build();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rooms", library.summaries());
        out.put("serverTime", System.currentTimeMillis());
        return ResponseEntity.ok(out);
    }

    /**
     * 主界面输入房间号时查询对应的房间名（不暴露整个房间清单，0924 口令不参与）。
     * 只在前端做了防抖之后调用，用于「输入已存在的房间号就提示房间名」。
     */
    @GetMapping("/api/room-name")
    public Map<String, Object> roomName(@RequestParam(required = false) String code) {
        String c = code == null ? "" : code.trim();
        Room room = props.getSecretCode().equals(c) ? null : library.room(c);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("code", c);
        out.put("exists", room != null);
        if (room != null) {
            out.put("name", room.getName());
            out.put("count", room.songsCopy().size());
            out.put("listeners", room.userCount());
        }
        return out;
    }

    /**
     * 房间内上传本地歌曲（支持一次多首）。
     * token 是进入房间时由 WebSocket 下发的，服务端据此确认上传者确实在该房间里。
     */
    @PostMapping("/api/upload")
    public Map<String, Object> upload(@RequestParam(required = false) String token,
                                      @RequestParam(value = "files", required = false) List<MultipartFile> files) {
        return result(uploadService.upload(token, files));
    }

    /** 房间内上传 zip 压缩包：服务端自动解压并把音频提取到当前房间文件夹 */
    @PostMapping("/api/upload/zip")
    public Map<String, Object> uploadZip(@RequestParam(required = false) String token,
                                         @RequestParam(value = "zip", required = false) MultipartFile zip) {
        return result(uploadService.uploadZip(token, zip));
    }

    private Map<String, Object> result(UploadService.Result r) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", r.error == null && !r.added.isEmpty());
        if (r.error != null) out.put("error", r.error);
        out.put("room", r.roomName);
        out.put("added", r.added);
        out.put("skipped", r.skipped);
        out.put("skippedMore", r.skippedMore);
        if (r.archive != null) { out.put("archive", r.archive); out.put("entries", r.entries); }
        return out;
    }

    /** 往文件夹里放了新歌之后，可以调这个接口（或重启服务）重新扫描曲库 */
    @PostMapping("/api/rescan")
    public Map<String, Object> rescan() {
        library.rescan();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("rooms", library.summaries());
        return out;
    }

    @GetMapping("/api/health")
    public Map<String, Object> health() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("app", "婵娟");
        out.put("rooms", library.rooms().size());
        out.put("secretCode", props.getSecretCode());
        out.put("uploadMaxFileMb", props.getUploadMaxFileMb());
        out.put("uploadMaxZipMb", props.getUploadMaxZipMb());
        out.put("uploadMaxExtractMb", props.getUploadMaxExtractMb());
        out.put("uploadMaxZipEntries", props.getUploadMaxZipEntries());
        return out;
    }
}
