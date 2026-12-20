package com.chanyuan.web;

import com.chanyuan.config.AppProperties;
import com.chanyuan.service.MusicLibrary;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
public class ApiController {
    private final MusicLibrary library;
    private final AppProperties props;

    public ApiController(MusicLibrary library, AppProperties props) {
        this.library = library;
        this.props = props;
    }

    /** 隐藏房间菜单：只有主界面输入了口令房间号才会调用 */
    @GetMapping("/api/rooms")
    public ResponseEntity<?> rooms(@RequestParam(required = false) String key) {
        if (!props.getSecretCode().equals(key)) {
            return ResponseEntity.notFound().build();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rooms", library.summaries());
        return ResponseEntity.ok(out);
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
        return out;
    }
}
