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

1. 输入**名称**和**房间号**，点「进入房间」即可加入。**名称与最近输入的房间号都会记在本机浏览器里**，下次打开自动填好。**输入一个已存在的房间号时，输入框下方会立即提示这个号对应的房间名**（还附带曲目数与当前在线人数）；房间号被听众改过之后，提示也会跟着更新。
2. 有哪些房间、对应哪个房间号，直接在主界面输 `0924` 查菜单即可（房间号由服务器**按文件夹名排序自动递增分配**，不是写死的）。
3. **隐藏菜单**：在主界面的「房间号」输入框里输入 `0924`，会立刻出现房间菜单，列出所有已有房间名字、对应的房间号、曲目数，以及**每个房间当前有几个人在听**和全站在线总人数；菜单打开期间每 2 秒自动刷新人数，不必重新打开。点击某一行会自动填入房间号。输入其他内容菜单立即消失。`0924` 是菜单口令，不是房间，不会被当成房间号加入。
4. **最近加入的房间**：主界面「进入房间」按钮下方会列出**成功加入过的房间号历史**（最多 8 个），显示房间名与上次加入时间；点一行自动填入房间号，右侧 `×` 可单条移除，「清空」可全部删除。房间号被改过时历史里的旧号会自动更新为新号。
5. **改房间号**：进入房间后，点顶栏房间号旁边的「改号」，输入 1~12 位数字即可修改本房间的房间号，全房间立即同步，菜单与分配表同时更新。
6. **上传歌曲**：进入房间后，在「歌单」页点「上传歌曲」，可以一次选中多首本地歌曲上传，也可以**上传一个装着音乐的 zip 压缩包**由服务器自动解压提取；成功后立刻加入本房间歌单，房间里的所有人无需刷新就能看到并播放。

---

## 二、功能对照

| 需求 | 实现 |
| --- | --- |
| 输入名称 + 房间号加入房间 | 主界面两项输入，WebSocket `join` 携带名称进入指定房间，在线用户列表实时更新 |
| 记住名称、最近输入的房间号、加入过的房间历史 | 全部只存在当前浏览器的 `localStorage`（`chanyuan-name` / `chanyuan-last-room` / `chanyuan-room-history`）：名称与最近房间号下次自动回填；成功加入后把房间号、房间名、时间写入历史（最多 8 条、按房间号去重、最新在前），可单条删除或清空；改号时历史旧号同步更新 |
| 一个房间 = 一个歌单 = 一个文件夹 | `music/` 的每个一级子文件夹就是一个房间；文件夹名就是房间名，里面的音频文件就是歌单 |
| 房间里所有人听同一首歌 | 服务端维护唯一播放状态（当前歌曲 + 播放锚点时间），WebSocket 广播；每个客户端按服务端时间对齐本地 `audio.currentTime`，并用播放速率微调漂移 |
| 暂停 / 下一首 / 上一首 / 调整顺序 | 每个用户都能操作；播放模式含列表循环、单曲循环、随机播放。「播放队列」展示服务端已确定的接下来真实会播放的曲目顺序（按当前循环/随机/下一首优先状态计算），不是歌单的副本；队列页可拖拽或点上下箭头调整这些待播曲目的顺序、恢复歌单顺序，重排不打断当前歌曲。随机模式只调整已固定的本轮，下一轮仍完整重新随机 |
| 搜索歌单里的歌 | 歌单页顶部搜索框按歌名 / 歌手实时过滤（`/` 快捷键聚焦） |
| 立即顶替播放 / 下一首再播放 | 每首歌一行的「顶替」「下一首」按钮；「下一首」优先级高于随机模式 |
| 聊天室显示时间 + 当时在播哪首歌 | 每条消息保存发送时间、当时的歌曲名和歌曲内位置（如「《晚风经过》 00:12 时」），聊天流按歌曲语境分段；记录落盘到 `server-data/chat/*.jsonl`，重启不丢 |
| 房间没人就不一直播放 | 房间状态机在最后一人离开时**冻结**（定格进度、不推进、不参与调度），第一个人进入时自动恢复播放（除非之前被听众手动暂停）；服务端定时任务只遍历有人的房间 |
| 只有输入 0924 才显示的房间菜单 | 前端严格按输入值匹配，且只有带 `key=0924` 的 `/api/rooms` 才会返回房间清单 |
| 输入存在的房间号时提示房间名 | 主界面输入防抖 220ms 后查询 `GET /api/room-name?code=xxx`，返回该号对应的房间名（不会枚举房间清单），并显示曲目数 / 在线人数；不存在的号给出「没有找到这个房间号」，0924 口令不参与查询 |
| 0924 菜单实时查看房间里的人数 | `/api/rooms` 每个房间返回 `listeners`（服务端房间内的 WebSocket 会话数）；菜单打开期间每 2 秒轮询一次，只更新人数文字、不重建列表 DOM，顶部同时显示在线总人数 |
| 在房间里上传本地歌曲（可多首） | 进入房间时 WebSocket 下发一次性上传令牌；歌单页「上传歌曲」可多选文件，`POST /api/upload` 校验令牌后写入该房间文件夹，立即重扫并广播 `songs` 消息，全房间歌单同步更新 |
| 上传 zip 压缩包加快批量上传 | 歌单页「选择 ZIP 压缩包」→ `POST /api/upload/zip`；服务端自动解压并把里面的音频**拍平**提取到当前房间文件夹（UTF-8 / GBK 中文文件名均可识别），跳过非音频与 macOS 元数据，随后同样广播新歌单 |
| 服务器定时自动扫描文件夹 | 默认每 30 秒扫描一次曲库根目录（可配置），用「文件名 + 大小 + 修改时间」签名做变化检测，没变化就不重复读标签或文件；新建 / 删除文件夹、增删歌曲都会自动生效，不必重启 |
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
- 元数据优先，其次按**具体的文件名格式**解析：支持 MP3、FLAC、M4A、OGG 等容器里的标题 / 歌手标签，会清掉标签末尾多余的 ` / `，并修复旧式 GBK 中文标签被误当作 ISO-8859-1 解码的乱码（如 `ÍâÃæµÄÊÀ½ç` → `外面的世界`）；损坏、缺失或无法修复的标签不覆盖可读文件名。无标签时，`A - B` / `A – B` 这种带空格的格式逐首参考同目录标签、已出现的歌手名以及重复出现的一侧来判断 `歌手 - 歌名` 还是 `歌名 - 歌手`，同一目录混用两种约定也不会被一刀切；`Believer-Imagine_Dragons-20671173` 这类无空格、带数字曲库 ID 的格式按 `标题-歌手-ID` 解析，支持多歌手、下划线还空格和括号内的下划线；`Next World-牛奶咖啡-仙羽`、`Cake-Capper-NINEONE#` 这类无空格的紧凑命名同样按标题在前解析，多歌手用 ` / ` 展示；还会保护并去掉 `_14-17-07` 这类播放器缓存时间戳。支持 `歌手《歌名》.mp3`、保留歌名里的 `7 Years` / `11`，以及去掉 `01. 歌名.mp3` 这类真正的序号前缀。没有任何方向线索的带空格文件名默认标题在前；单段文件名无法判断歌手时保持 `本地曲库`，不随意猜测。
- WAV 和 MP3 时长由服务端读文件头估算，其它格式由浏览器加载后上报；时长用于进度条与自动切歌。

### 定时自动扫描

服务端每 `chanyuan.scan-interval-ms`（默认 **30000 毫秒 = 30 秒**）自动扫描一次 `music/`：

- 用「每个音频文件名 + 大小 + 修改时间」算签名；只有新增、删除或替换了文件才重新读取并解析歌曲标签，文件未变时不会反复读标签；
- 新建文件夹 → 自动建房间、建歌单、分配递增房间号；
- 删除文件夹 → 房间从菜单移除（里面还有人时先留着，不踢人）、号码回收；
- 往已有文件夹里增删歌曲 → 自动更新歌单，房间的播放状态与聊天记录保留；
- 想立刻生效可以调用 `POST /api/rescan`（例如 `curl -X POST http://localhost:8080/api/rescan`）。

### 在网页里上传歌曲

除了直接往服务器文件夹里拷歌，房间里的听众也可以自己上传：

1. 进入房间后，在「歌单」页点右上角的「**上传歌曲**」，再点「选择本地歌曲（可多选）」一次选中多首；歌比较多时改点「**选择 ZIP 压缩包**」，选一个装着音乐的 `.zip`，上传一次即可（比逐个传多首快得多）。
2. 上传时浏览器会带上 `join` 成功时服务端下发的**上传令牌**，服务端据此确认「这个人确实在这个房间里」，并只写进**该房间对应的文件夹**；没有进入房间、连接已断开、令牌无效都会直接拒绝。
3. 服务端校验：扩展名必须在上面的音频白名单内、单首不超过 `chanyuan.upload-max-file-mb`（默认 **500MB**）、文件名去掉路径与非法字符；**同名的歌曲直接跳过**，不覆盖、也不会生成 `歌名_2.mp3` 这类副本，被跳过的文件会连同原因一起列在上传结果里。同一次选择里重复选中的同名文件也只保留第一首。
4. 写盘后立即重扫曲库，通过 WebSocket 广播 `songs` 消息（含新歌单与最新播放状态），**房间里的所有人无需刷新**即可在歌单里看到、顶替播放或设为下一首；`0924` 菜单的曲目数也会同步。
5. 页面上有进度条与逐项结果提示（成功几首、哪些文件因格式/大小被跳过）。定时扫描到新歌、别人上传时同样会广播，所以「网页上传」与「拷文件到文件夹」两条路效果一致。

### 上传 ZIP 压缩包

- 面板里的「选择 ZIP 压缩包」会把压缩包整体 `POST /api/upload/zip`（同样要带上传令牌，只能解压到**自己当前所在的房间**）。
- 服务端把包里的音频文件**拍平**提取到该房间文件夹：压缩包内部不管有几层子目录，只取文件名写进去；`__MACOSX/` 之类的元数据与隐藏文件会被忽略，非音频条目会被跳过并列入结果。
- 中文文件名先按 **UTF-8** 解码，遇到 Windows 常见的 **GBK** 编码会自动回退，不会变成乱码。
- 与房间已有歌曲同名、或压缩包内拍平后同名的条目**直接跳过**（不覆盖、不加 `_2`），避免同一首歌在服务器里反复堆积；解压完成后立即重扫并广播 `songs`，房间内所有人无需刷新就能看到新歌。
- 安全限制：条目名只取最后一段（防 Zip Slip 路径穿越）、单曲大小与多首上传一致（默认 **500MB**）、单个包默认 **≤10GB（10240MB）**、一个包最多 **20000 个条目**、累计解压量默认 **≤20GB（20480MB）**（防压缩包炸弹）；被跳过的条目超过 30 条时只汇总数量，避免返回超大结果。同名判定按清洗后的文件名（统一转小写比较，Windows / Linux 一致），**不比较文件内容**。JDK 自带 ZIP64 支持，超过 4GB 的包也能正常读中央目录。

#### 传 10GB 大包时的部署要点

上限已经默认放开到 10GB，但服务器和链路也要跟上，否则会先被别处拦下：

1. **五处上限要一起调**：`CHANYUAN_UPLOAD_MAX_ZIP_MB`（业务上限）、`CHANYUAN_UPLOAD_MAX_PART_MB`（multipart 单部件）、`CHANYUAN_UPLOAD_MAX_REQUEST_MB`（整次请求）、`CHANYUAN_UPLOAD_MAX_EXTRACT_MB`（累计解压量）、`CHANYUAN_UPLOAD_MAX_ZIP_ENTRIES`（条目数）。默认分别是 `10240 / 10240 / 10496 / 20480 / 20000`（单位 MB，最后一项是「个」），其中请求上限比包上限多留了 256MB 给表单字段与边界。单首歌 / zip 内单个条目的上限单独由 `CHANYUAN_UPLOAD_MAX_FILE_MB` 控制（默认 **500MB**），与包上限互不影响。
2. **磁盘要够**：Tomcat 会先把 multipart 的部件写进 `${java.io.tmpdir}`，服务端为了用 `ZipFile` 随机访问还会再落盘一份到 `server-data/tmp`，最后音频写进 `music/<房间>/`。峰值约为「包大小 ×2 + 解压量」，10GB 的包建议预留 **40GB 以上**可用空间。用 `CHANYUAN_UPLOAD_TMP_DIR` 可把第二份临时文件指到空间充足的磁盘（最好与曲库同盘）；Tomcat 那份可用 `java -Djava.io.tmpdir=/大磁盘/tmp -jar ...` 指定。空间不足时服务端会提前返回可读错误，不会把盘写爆。
3. **反代与超时**：Nginx 的 `client_max_body_size`、`client_body_timeout`、`proxy_read_timeout` / `proxy_send_timeout` 都要放大（见第五节示例）；Nginx 默认会把请求体先缓存到磁盘，`client_body_temp_path` 所在分区也要有空间。公网上传 10GB 容易中断，建议局域网或有线网络。
4. **上限值显示在前端**：`/api/health` 返回 `uploadMaxZipMb` 等字段，页面上的按钮提示和超限提示会自动显示成 `10GB`（配置值仍是 MB，整 GB 才换算）。

> 上传是「房间里的人往自己房间的歌单加歌」，不是账号体系；任何进入该房间的听众都能上传。接口本身不要求登录，但必须持有有效令牌，令牌随 WebSocket 会话建立、离开房间即失效。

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
        当前曲 + 接下来两首各用一个 audio 元素，按服务端 upcoming 预加载并复用
        每 1.5s 校正：开头预留约 1.2s 稳定缓冲；偏差 0.13~0.9s 用 playbackRate 微调，>0.9s 直接跳转
```

- 音频**不经过服务端混流**，服务端只下发一份状态，因此占用极低；各端听到的是同一首歌的同一位置。
- 网页端常驻「当前曲 + 下两首」三个音频槽位，切换时直接接管已预读的下一首，只跳到房间目标位置，不在开头倍速追赶；预加载集合随队列、模式、下一首优先与重排实时更新，不再需要的槽位立即释放。预加载受浏览器缓存策略约束，首次播放或网络慢时仍可能需要等待起播。
- 歌曲自然结束由客户端 `ended` 上报触发，同时服务端每 400ms 兜底检查一次；SINGLE 模式重播，否则按队列 / 随机 / 指定的「下一首」切歌。
- **仅剩的最后一人意外断联**时，房间不会立刻冻结：默认保留 **60 秒重连宽限期**，按原进度继续播放并允许自然切歌；期间原听众重连会无缝恢复播放并可追到实时进度。主动点「离开房间」仍立即冻结；宽限期到期（或配置为 0）后定格进度、停止推进，之后进入房间的人从定格位置继续。房间数据与聊天记录不会因无人而删除。可用 `chanyuan.empty-grace-ms` 调整，设 `0` 可关闭宽限。
- `@Scheduled` 只处理有听众、或仍处于断线宽限期内的房间；其它空房不推进、不广播、不读音频。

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
| `chanyuan.empty-grace-ms` | `CHANYUAN_EMPTY_GRACE_MS` | `60000` | 最后一人意外断联后房间继续等待重连 / 保持播放的宽限（毫秒）；`0` 为立即冻结，主动离开不受此限制 |
| `chanyuan.upload-max-file-mb` | `CHANYUAN_UPLOAD_MAX_FILE_MB` | `500` | 单首上传歌曲 / 单个 zip 条目上限（MB） |
| `chanyuan.upload-max-zip-mb` | `CHANYUAN_UPLOAD_MAX_ZIP_MB` | `10240` | 单个 zip 压缩包上限（MB，默认 10GB） |
| `chanyuan.upload-max-extract-mb` | `CHANYUAN_UPLOAD_MAX_EXTRACT_MB` | `20480` | 一个包累计解压量上限（MB，默认 20GB），防压缩包炸弹 |
| `chanyuan.upload-max-zip-entries` | `CHANYUAN_UPLOAD_MAX_ZIP_ENTRIES` | `20000` | 一个包最多允许的条目数 |
| `chanyuan.upload-tmp-dir` | `CHANYUAN_UPLOAD_TMP_DIR` | 空（=`data-dir/tmp`） | zip 落盘解压的临时目录，大包可指向空间充足的磁盘 |
| multipart 单部件上限 | `CHANYUAN_UPLOAD_MAX_PART_MB` | `10240` | `spring.servlet.multipart.max-file-size`，需 ≥ 压缩包上限 |
| multipart 请求上限 | `CHANYUAN_UPLOAD_MAX_REQUEST_MB` | `10496` | `spring.servlet.multipart.max-request-size`，一次请求的总上限（MB），比包上限多留 256MB |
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
    proxy_send_timeout 3600s;
    client_body_timeout 3600s;       # 10GB 请求体可能要传很久
    client_max_body_size 10500m;     # 与 multipart 请求上限（10496MB）一致，别被 Nginx 先拦下
    # client_body_temp_path /大磁盘/nginx-body;   # Nginx 会先缓存请求体，该分区要有足够空间
}
```

用 HTTPS / WSS 时页面会自动使用 `wss://`，无需改代码。

---

## 六、接口一览

| 接口 | 说明 |
| --- | --- |
| `GET /` | 网页（响应式，手机 / 电脑通用） |
| `GET /api/health` | 健康检查，返回房间数与菜单口令 |
| `GET /api/rooms?key=0924` | 隐藏菜单的房间清单（口令不对返回 404）；每项含 `code` / `name` / `count` / `listeners` 实时人数 |
| `GET /api/room-name?code=xxxx` | 主界面输入房间号时查对应房间名：返回 `exists` / `name` / `count` / `listeners`；0924 口令不参与 |
| `POST /api/upload` | 房间内上传歌曲：`multipart/form-data`，`token`（进入房间时下发）+ 多个 `files`；返回 `added` / `skipped` |
| `POST /api/upload/zip` | 房间内上传 zip：`token` + `zip`，服务端自动解压提取音频；额外返回 `archive` / `entries` / `skippedMore` |
| `POST /api/rescan` | 重新扫描曲库文件夹 |
| `GET /api/audio/{songId}` | 音频流，支持 `Range` / `206 Partial Content` / `HEAD` |
| `WS /ws` | 实时通道：加入、状态广播、控制、聊天、时钟校准、歌单更新广播 |

WebSocket 客户端消息：`join` / `leave` / `ping` / `control` / `chat` / `reportDuration` / `trackEnded`；
服务端消息：`joined`（含 `uploadToken`）/ `state` / `songs`（歌单更新）/ `pong` / `chat` / `notice` / `error`。
`control.action` 支持：`play`、`pause`、`toggle`、`next`、`prev`、`seek`、`mode`、`playNow`、`playNext`、`reorder`、`reorderUpcoming`（带完整 `queue`，调整接下来真实待播顺序）、`resetOrder`、`setCode`（带 `newCode`，听众修改本房间号）。

`state.upcoming` 是服务端按当前模式、下一首优先与待播重排算出、并会真正兑现的后续顺序。尚未升级的旧服务端不返回 `upcoming`，此时网页端和 Android 端只能基于旧 `queue` 给出明确标注的只读预览，不能调整真实待播队列。

---

## 七、目录结构

```
src/main/java/com/chanyuan/
├─ ChanyuanApplication.java        启动类
├─ config/  AppProperties, WebSocketConfig
├─ model/  Song, ChatMessage, Room（播放状态机）
├─ service/ MusicLibrary（定时扫描 / 文件夹→房间）, RoomCodeRegistry（递增编号 / 改号 / 持久化）,
│            AudioProbe（时长探测）, ChatStore（聊天落盘）, SongMetadataResolver（标签与文件名解析）,
│            RealtimeHub（会话/广播/定时推进/断线宽限/上传令牌）,
│            UploadService（多文件上传 / zip 解压 / 校验 / 写盘 / 重扫）
├─ web/    ApiController（菜单 / 房间名 / 上传 / 重扫）, AudioController（Range 音频流）
└─ ws/     RoomWebSocketHandler
src/main/resources/
├─ application.yml, logback-spring.xml
└─ static/  index.html, css/style.css, js/app.js, favicon.svg
tools/     smoke-test.mjs（后端自检）, zip-util.mjs（自检用的 ZIP 构造器）
```

## 八、自检脚本

启动服务后，用 Node 22+ 运行：

```bash
node tools/smoke-test.mjs
```

会逐项检查 HTTP 接口、**输入房间号提示对应房间名**、0924 房间菜单（含实时在线人数）、按文件夹名递增编号、双人进入同一房间、播放 / 暂停 / 切歌 / 顶替 / 下一首 / 队列重排 / 播放模式、聊天的时间与歌曲语境、**多首歌曲上传（令牌校验 / 非音频跳过 / 写盘 / 全房间歌单广播 / 新歌音频流 / 清理）**、**ZIP 压缩包上传（UTF-8 / GBK 中文名、内部子目录拍平、Zip Slip 防护、非音频跳过、同名不覆盖、广播与清理）**、`206 Range` 音频流、听众改号（冲突 / 口令 / 非法字符 / 落盘 / 旧号失效 / 房间名提示跟随更新）、**等待真实的定时扫描发现新文件夹并自动编号再回收**、、**同名歌曲直接跳过（多首上传同批次重复、zip 与已有歌曲同名、zip 拍平后同名，且不产生 `_2` 副本）**、以及无人时冻结不空转，共 76 项（含「健康检查上报的 zip 上限确实是 10GB / 20000 条目 / 20GB 解压量」）。脚本会临时新建并清理测试文件夹、上传的测试歌曲；`tools/zip-util.mjs` 是零依赖的测试用 ZIP 构造器（不需要 Python / 第三方库）。也可用 `CHANYUAN_TEST_HOST=你的服务器:8080` 指向远程部署（脚本要求曲库至少有 2 个房间）。本地静音键与上传面板属于前端交互，另有真实浏览器检查，不在该脚本覆盖范围内。

## 九、已知边界

- 无账号体系：名称只是房间内的显示名，同名用户会显示成两个一样的名字；适合小范围共同听歌，不适合公开的匿名大群。名称、最近输入的房间号与加入过的房间历史都是**浏览器本地数据**，不会上传服务器，换设备或清理浏览器数据后不会保留。
- 同步精度依赖网络：服务端时间校准 + 周期校正一般在百毫秒级；跨公网高延迟时可用反向代理 / 局域网部署改善。
- 服务端不转码：浏览器不支持的编码（如部分 `wma` / `flac`）会加载失败，推荐统一放 mp3；上传只校验扩展名，不校验文件内容是否为有效音频。
- 判重只看文件名：同名（忽略大小写）直接跳过，但同一首歌改个文件名再传仍会被当成新歌加入；服务端不计算文件哈希 / 音频指纹，也不比较元信息。
- 上传体积上限默认单首 500MB、单个 zip **10GB（10240MB）**、单次请求 10496MB、单部件 10240MB、累计解压量 20GB、单包 20000 条目；用 Nginx 反代时 `client_max_body_size` 必须同步放大，否则大文件会被 Nginx 先拦下。要传更大的压缩包，需同时调大 `CHANYUAN_UPLOAD_MAX_ZIP_MB`、`CHANYUAN_UPLOAD_MAX_PART_MB`、`CHANYUAN_UPLOAD_MAX_REQUEST_MB`、`CHANYUAN_UPLOAD_MAX_EXTRACT_MB`、`CHANYUAN_UPLOAD_MAX_ZIP_ENTRIES` 五处；10GB 级上传对磁盘空间和网络稳定性有要求，详见「传 10GB 大包时的部署要点」。
- 单实例内存状态：房间状态与在线会话在单个 JVM 内，多实例部署需要引入共享状态存储；聊天记录本身已落盘。
