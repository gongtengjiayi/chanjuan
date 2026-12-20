# 婵娟 · 一起听

一个可以直接部署在服务器上的 **Java 17 + Spring Boot 3** 共享音乐播放器。手机、电脑用浏览器打开同一个地址即可进入房间；同一个房间里的所有人**同时听同一首歌**，谁都可以暂停、切歌、调顺序、点歌，还能在带「歌曲语境」的聊天室里聊天。

> 但愿人长久，千里共婵娟。

音乐不来自外网，也不依赖任何 CDN / 在线字体 / 第三方播放器：歌单就是服务器 `music/` 目录下的一个个**文件夹**，音频由服务端通过 HTTP Range 提供。

---

## 一、快速开始

环境：JDK 17+、Maven 3.8+（仅编译需要；部署时只需要 `target/chanyuan.jar` 与 JRE 17）。

```bash
cd chanyuan
mvn -DskipTests package          # 编译，产出 target/chanyuan.jar
java -jar target/chanyuan.jar      # 启动
```

Windows 可以直接双击 `run.bat`，Linux / macOS 用 `./run.sh`。

打开浏览器访问：

| 设备 | 地址 |
| --- | --- |
| 服务器本机 | `http://localhost:8080` |
| 同一局域网的手机 / 电脑 | `http://<服务器IP>:8080` |

默认监听 `0.0.0.0:8080`，所以手机和电脑可以同时访问；记得在服务器防火墙放行 8080 端口。

### 主界面怎么用

1. 输入**名称**和**房间号**，点「进入房间」即可加入。
2. 当前曲库里的房间（房间号由服务器**按文件夹名排序自动递增分配**，不是写死的）：

   | 房间号 | 房间名 | 曲目数 |
   | --- | --- | --- |
   | `0001` | 你的名字 | 27 |
   | `0002` | 晚风慢行 | 8 |
   | `0003` | 海边来信 | 6 |

3. **隐藏菜单**：在主界面的「房间号」输入框里输入 `0924`，会立刻出现房间菜单，列出所有已有房间名字以及对应的房间号；点击某一行会自动填入房间号。输入其他内容菜单立即消失。`0924` 是菜单口令，不是房间，不会被当成房间号加入。
4. **改房间号**：进入房间后，点顶栏房间号旁边的「改号」，输入 1~12 位数字即可修改本房间的房间号，全房间立即同步，菜单与分配表同时更新。

---

## 二、功能对照

| 需求 | 实现 |
| --- | --- |
| 输入名称 + 房间号加入房间 | 主界面两项输入，WebSocket `join` 携带名称进入指定房间，在线用户列表实时更新 |
| 一个房间 = 一个歌单 = 一个文件夹 | `music/` 的每个一级子文件夹就是一个房间；文件夹名就是房间名，里面的音频文件就是歌单 |
| 房间里所有人听同一首歌 | 服务端维护唯一播放状态（当前歌曲 + 播放锚点时间），WebSocket 广播；每个客户端按服务端时间对齐本地 `audio.currentTime`，并用播放速率微调漂移 |
| 暂停 / 下一首 / 上一首 / 调整顺序 | 每个用户都能操作；播放模式含列表循环、单曲循环、随机播放；「播放队列」标签页里可拖拽或点上下箭头重排、恢复歌单顺序，重排不会打断当前歌曲 |
| 搜索歌单里的歌 | 歌单页顶部搜索框按歌名 / 歌手实时过滤（`/` 快捷键聚焦） |
| 立即顶替播放 / 下一首再播放 | 每首歌一行的「顶替」「下一首」按钮；「下一首」优先级高于随机模式 |
| 聊天室显示时间 + 当时在播哪首歌 | 每条消息保存发送时间、当时的歌曲名和歌曲内位置（如「《晚风经过》 00:12 时」），聊天流按歌曲语境分段；记录落盘到 `server-data/chat/*.jsonl`，重启不丢 |
| 房间没人就不一直播放 | 房间状态机在最后一人离开时**冻结**（定格进度、不推进、不参与调度），第一个人进入时自动恢复播放（除非之前被听众手动暂停）；服务端定时任务只遍历有人的房间 |
| 只有输入 0924 才显示的房间菜单 | 前端严格按输入值匹配，且只有带 `key=0924` 的 `/api/rooms` 才会返回房间清单 |
| 服务器定时自动扫描文件夹 | 默认每 30 秒扫描一次曲库根目录（可配置），用「文件夹名 + 文件名 + 大小」签名做变化检测，没变化就不重复读文件；新建 / 删除文件夹、增删歌曲都会自动生效，不必重启 |
| 按文件夹名递增自动赋予房间号 | 每次扫描把文件夹名排序，对还没有号码的文件夹依次分配最小可用的递增编号 `0001`、`0002`……（跳过 0924）；号码持久化在 `server-data/room-codes.json`，已有号码一律保留 |
| 房间号可以由听众修改 | 房间内任何人在顶栏点「改号」即可修改；校验 1~12 位数字、不与其它房间冲突、不是 0924 口令；改完广播给全房间、同步菜单并落盘，重扫不会覆盖听众改过的号 |
| 本地立即静音 | 播放器上的「静音」按钮（或 `M` 键）纯本地生效：点击立即静音，再点取消并恢复原来的音量；不发任何消息给服务器，不影响同房间的其他人，刷新页面后仍保持 |

其它细节：进度条拖动跳转、音量条与本地静音键、时钟往返校准（ping/pong 取最小 RTT 样本）、断线自动重连并重新加入、移动端单栏 + 标签切换、桌面三栏自适应、浏览器自动播放限制时提示轻触开启声音、用户输入按纯文本渲染（防 XSS）。

---

## 三、曲库、自动扫描与房间号

```
chanyuan/
├─ music/                      ← 曲库根目录（可配置）
│  ├─ 你的名字/                ← 一个文件夹 = 一个房间 = 一张歌单
│  │  ├─ 前前前世  movie ver.  - RADWIMPS.mp3
│  │  └─ ...
│  ├─ 晚风慢行/
│  ├─ 海边来信/
│  └─ 把歌放进文件夹里.txt     ← 曲库说明（自动生成）
└─ server-data/
   ├─ room-codes.json         ← 自动分配的房间号 / 听众改号结果（持久化）
   └─ chat/*.jsonl             ← 聊天记录（按文件夹名哈希命名，改号不影响）
```

- 支持 `mp3 / wav / flac / m4a / aac / ogg / oga / opus / webm / wma`（浏览器实际能播的格式取决于浏览器，推荐 **mp3**）。
- 文件名支持 `歌手 - 歌名.mp3`，会自动拆出歌手；也支持 `01 歌名.mp3` 这类序号前缀（会被去掉）。
- WAV 和 MP3 时长由服务端读文件头估算，其它格式由浏览器加载后上报；时长用于进度条与自动切歌。

### 定时自动扫描

服务端每 `chanyuan.scan-interval-ms`（默认 **30000 毫秒 = 30 秒**）自动扫描一次 `music/`：

- 用「文件夹名 + 每个音频文件名与大小」算签名，没有变化就跳过，不会反复读文件；
- 新建文件夹 → 自动建房间、建歌单、分配递增房间号；
- 删除文件夹 → 房间从菜单移除（里面还有人时先留着，不踢人）、号码回收；
- 往已有文件夹里增删歌曲 → 自动更新歌单，房间的播放状态与聊天记录保留；
- 想立刻生效可以调用 `POST /api/rescan`（例如 `curl -X POST http://localhost:8080/api/rescan`）。

### 房间号规则

1. 每次扫描把文件夹名排序，对还没有号码的文件夹**依次赋予递增的最小可用编号**：`0001`、`0002`、`0003`……（自动跳过 0924）。
2. 分配结果写入 `server-data/room-codes.json`，**已有的号码一律保留**，所以定时扫描不会把房间号改回去，也不会覆盖听众在页面上改过的号。
3. 文件夹被删除时回收它的号码，之后新建的文件夹可以复用这个号。
4. 房间里的任何听众都可以点顶栏的「**改号**」修改本房间号：只能 1~12 位数字、不能和其它房间重复、不能用 0924；改完立即广播给全房间，`0924` 房间菜单同步显示新号，旧号立即失效，结果落盘重启不丢。
5. 房间内部用**文件夹名**作为稳定标识，所以改号不会影响正在听的人、聊天记录或音频链接。

> 早期版本用 `music/rooms.json` 手工指定房间号的方式已经弃用（文件已改名为 `rooms.json.example` 留作备份）；现在完全由自动编号 + 听众改号决定。

---

## 四、同步与「无人停止」是怎么做到的

```
服务端 Room 状态：currentSongId / anchorTime(播放锚点) / positionMs / playing
                 / queue / mode / nextSongId / users
        │ WebSocket 广播 {type:"state", serverTime, state}
        ▼
客户端：offset = serverTime - 往返中点（ping/pong 校准）
        target = state.positionMs + (playing ? (Date.now()+offset - serverTime) : 0)
        audio.src = /api/audio/<songId>   （HTTP Range，206 边下边播）
        audio.currentTime ≈ target，playing ? play() : pause()
        每 1.5s 校正：偏差 0.13~0.9s 用 playbackRate 微调，>0.9s 直接跳转
```

- 音频**不经过服务端混流**，服务端只下发一份状态，因此占用极低；各端听到的是同一首歌的同一位置。
- 歌曲自然结束由客户端 `ended` 上报触发，同时服务端每 400ms 兜底检查一次；SINGLE 模式重播，否则按队列 / 随机 / 指定的「下一首」切歌。
- `@Scheduled` 推进时先判断 `room.isFrozen() || !room.hasUsers()` 就 `continue`，空房间不推进、不广播、不读音频；冻结时定格进度，进入时从原位置接着听。

---

## 五、部署到服务器

```bash
# 1. 本地编译
mvn -DskipTests package

# 2. 把这几样拷到服务器（同一个目录）
#    target/chanyuan.jar   music/   (server-data/ 可选)
scp target/chanyuan.jar user@server:/opt/chanyuan/
scp -r music user@server:/opt/chanyuan/

# 3. 启动
cd /opt/chanyuan
CHANYUAN_PORT=8080 CHANYUAN_MUSIC_ROOT=./music CHANYUAN_DATA_DIR=./server-data \
  nohup java -Dfile.encoding=UTF-8 -jar chanyuan.jar > chanyuan.log 2>&1 &
```

**修改端口**：命令行参数优先级最高，直接跟在 `java -jar` 后面即可，**不需要改代码**：

```bash
java -Dfile.encoding=UTF-8 -jar chanyuan.jar --server.port=8090
# Windows 双击脚本时：run.bat --server.port=8090
# Linux 脚本：./run.sh --server.port=8090
# 或环境变量：CHANYUAN_PORT=8090 java -jar chanyuan.jar
```

优先级：命令行 `--server.port=8090` > 环境变量 `CHANYUAN_PORT` > `application.yml` 默认 `8080`。启动后日志会打印「婵娟已就绪：端口 8090，…」，配合 `Tomcat started on port 8090` 即可确认。换端口后记得放行防火墙 / 安全组，Nginx 反代的 `proxy_pass` 端口也要同步修改。

**必须用 Java 17 或更高版本运行**：项目基于 Spring Boot 3.3.5，class 文件版本 `61.0` 即 Java 17。用 Java 8 / 11 启动会报

```
UnsupportedClassVersionError: org/springframework/boot/loader/launch/JarLauncher : Unsupported major.minor version 61.0
```

这是**运行环境的 JVM 版本太低**，jar 本身没问题，也不是端口参数导致的。先执行 `java -version` 确认是 17+；Linux 服务器可 `sudo apt install openjdk-17-jre-headless`（或对应包管理器），也可把 `JAVA_HOME` 指向 JDK 17 目录。`run.bat` / `run.sh` 现在会先检查 Java 版本，过低时直接给出提示并以非零状态退出，而不是抛一长串堆栈。

常用配置（环境变量或 `java -jar chanyuan.jar --xxx=yyy`）：

| 配置项 | 环境变量 | 默认 | 说明 |
| --- | --- | --- | --- |
| `server.port` | `CHANYUAN_PORT` | `8080` | 端口；命令行 `--server.port=8090` 优先级最高 |
| `server.address` | `CHANYUAN_ADDRESS` | `0.0.0.0` | 只允许本机时设 `127.0.0.1` |
| `chanyuan.music-root` | `CHANYUAN_MUSIC_ROOT` | `./music` | 曲库根目录 |
| `chanyuan.data-dir` | `CHANYUAN_DATA_DIR` | `./server-data` | 聊天记录目录 |
| `chanyuan.secret-code` | `CHANYUAN_SECRET_CODE` | `0924` | 房间菜单口令 |
| `chanyuan.chat-history-limit` | — | `200` | 每房间保留的聊天条数 |
| `chanyuan.scan-interval-ms` | `CHANYUAN_SCAN_INTERVAL_MS` | `30000` | 自动扫描曲库文件夹的间隔（毫秒） |
| 日志（logback-spring.xml） | `CHANYUAN_CONSOLE_CHARSET` | `UTF-8` | 控制台日志编码；老式中文 cmd（代码页 936）设 `GBK` |
| 日志（logback-spring.xml） | `CHANYUAN_LOG_DIR` | `logs` | 文件日志目录，固定 UTF-8，按天 / 10MB 滚动保留 7 天 |

**关于后端日志的语言与乱码**：`Tomcat initialized with port 8080` 这类是 Spring Boot / Tomcat 框架自带的英文日志，框架不会随系统语言变成中文，属于正常现象；我们自己打印的中文（如「发现新房间：你的名字」）才是需要能正常显示的部分。中文 Windows 上 Java 17 的默认编码是 GBK，如果控制台代码页已经是 UTF-8（例如 `run.bat` 里的 `chcp 65001`、Windows Terminal、Git Bash），两者不一致就会显示成 `????뷿???` 这样的乱码。现在用 `logback-spring.xml` 把控制台日志固定为 UTF-8，并在 `run.bat` / `run.sh` 里显式加 `-Dfile.encoding=UTF-8`；直接 `java -jar` 时也建议带上该参数。若必须在默认 936 代码页的老式 cmd 里看日志，设 `CHANYUAN_CONSOLE_CHARSET=GBK` 即可；或者直接看 UTF-8 的 `logs/chanyuan.log`。

若用 Nginx 反代，需要转发 WebSocket 升级头：

```nginx
location / {
    proxy_pass http://127.0.0.1:8080;
    proxy_http_version 1.1;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection "upgrade";
    proxy_set_header Host $host;
    proxy_read_timeout 3600s;
    client_max_body_size 1m;
}
```

用 HTTPS / WSS 时页面会自动使用 `wss://`，无需改代码。

---

## 六、接口一览

| 接口 | 说明 |
| --- | --- |
| `GET /` | 网页（响应式，手机 / 电脑通用） |
| `GET /api/health` | 健康检查，返回房间数与菜单口令 |
| `GET /api/rooms?key=0924` | 隐藏菜单的房间清单（口令不对返回 404） |
| `POST /api/rescan` | 重新扫描曲库文件夹 |
| `GET /api/audio/{songId}` | 音频流，支持 `Range` / `206 Partial Content` / `HEAD` |
| `WS /ws` | 实时通道：加入、状态广播、控制、聊天、时钟校准 |

WebSocket 客户端消息：`join` / `ping` / `control` / `chat` / `reportDuration` / `trackEnded`；
服务端消息：`joined` / `state` / `pong` / `chat` / `notice` / `error`。
`control.action` 支持：`play`、`pause`、`toggle`、`next`、`prev`、`seek`、`mode`、`playNow`、`playNext`、`reorder`、`resetOrder`、`setCode`（带 `newCode`，听众修改本房间号）。

---

## 七、目录结构

```
src/main/java/com/chanyuan/
├─ ChanyuanApplication.java        启动类
├─ config/  AppProperties, WebSocketConfig
├─ model/  Song, ChatMessage, Room（播放状态机）
├─ service/ MusicLibrary（定时扫描 / 文件夹→房间）, RoomCodeRegistry（递增编号 / 改号 / 持久化）,
│            AudioProbe（时长探测）, ChatStore（聊天落盘）, RealtimeHub（会话/广播/定时推进）
├─ web/    ApiController, AudioController（Range 音频流）
└─ ws/     RoomWebSocketHandler
src/main/resources/
├─ application.yml
└─ static/  index.html, css/style.css, js/app.js, favicon.svg
```

## 八、自检脚本

启动服务后，用 Node 22+ 运行：

```bash
node tools/smoke-test.mjs
```

会逐项检查 HTTP 接口、0924 房间菜单、按文件夹名递增编号、双人进入同一房间、播放 / 暂停 / 切歌 / 顶替 / 下一首 / 队列重排 / 播放模式、聊天的时间与歌曲语境、`206 Range` 音频流、听众改号（冲突 / 口令 / 非法字符 / 落盘 / 旧号失效）、**等待真实的定时扫描发现新文件夹并自动编号再回收**、以及无人时冻结不空转，共 40 项。脚本会临时新建并清理一个测试文件夹。也可用 `CHANYUAN_TEST_HOST=你的服务器:8080` 指向远程部署。本地静音键属于纯前端行为，不在该脚本覆盖范围内，直接在页面上点击即可验证。

## 九、已知边界

- 无账号体系：名称只是房间内的显示名，同名用户会显示成两个一样的名字；适合小范围共同听歌，不适合公开的匿名大群。
- 同步精度依赖网络：服务端时间校准 + 周期校正一般在百毫秒级；跨公网高延迟时可用反向代理 / 局域网部署改善。
- 服务端不转码：浏览器不支持的编码（如部分 `wma` / `flac`）会加载失败，推荐统一放 mp3。
- 单实例内存状态：房间状态与在线会话在单个 JVM 内，多实例部署需要引入共享状态存储；聊天记录本身已落盘。
