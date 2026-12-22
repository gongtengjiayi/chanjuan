/**
 * 婵娟自检脚本（需要 Node 22+，因为使用内置 WebSocket）
 * 用法：先启动 java -jar target/chanyuan.jar，再在项目根目录执行 node tools/smoke-test.mjs
 * 会临时新建一个文件夹验证定时自动扫描，结束后自动清理。
 */
import fs from 'node:fs';
import path from 'node:path';
import { makeZip } from './zip-util.mjs';

const HOST = process.env.CHANYUAN_TEST_HOST || '127.0.0.1:8080';
const BASE = 'http://' + HOST;
const WS = 'ws://' + HOST + '/ws';
const MUSIC = path.resolve('music');

let passed = 0, failed = 0;
function ok(cond, label, extra = '') {
  if (cond) { passed++; console.log('  PASS  ' + label); }
  else { failed++; console.log('  FAIL  ' + label + (extra ? ' -> ' + extra : '')); }
}
const sleep = ms => new Promise(r => setTimeout(r, ms));
const menu = async () => (await (await fetch(BASE + '/api/rooms?key=0924')).json()).rooms;

class Client {
  constructor(label) {
    this.label = label;
    this.msgs = [];
    this.cursor = 0;
    this.ws = new WebSocket(WS);
    this.ws.onmessage = e => { try { this.msgs.push(JSON.parse(e.data)); } catch (_) {} };
    this.ready = new Promise((res, rej) => {
      this.ws.onopen = res;
      this.ws.onerror = rej;
      setTimeout(() => rej(new Error(label + ' 连接超时')), 5000);
    });
  }
  send(o) { this.ws.send(JSON.stringify(o)); }
  join(name, room) { this.send({ type: 'join', name, room }); }
  async next(pred, timeout = 4000) {
    const deadline = Date.now() + timeout;
    let cursor = this.cursor;
    while (Date.now() < deadline) {
      while (cursor < this.msgs.length) {
        const m = this.msgs[cursor++];
        this.cursor = cursor;
        if (pred(m)) return m;
      }
      await sleep(30);
    }
    throw new Error(this.label + ' 等待消息超时');
  }
  /** 跳过已有消息，之后只匹配新消息 */
  mark() { this.cursor = this.msgs.length; }
  async state(pred, timeout = 4000) {
    return (await this.next(m => m.type === 'state' && (!pred || pred(m.state)), timeout)).state;
  }
  close() { this.ws.close(); }
}

async function main() {
  console.log('== HTTP 接口 ==');
  const index = await fetch(BASE + '/');
  ok(index.status === 200 && (await index.text()).includes('婵娟'), '主页可访问');
  const health = await (await fetch(BASE + '/api/health')).json();
  ok(health.secretCode === '0924' && health.rooms >= 1, '健康检查 / 菜单口令');
  ok(health.uploadMaxZipMb >= 10240 && health.uploadMaxZipEntries >= 20000 &&
     health.uploadMaxExtractMb >= 20480,
     '压缩包上限已放开到 10GB / 20000 条目 / 20GB 解压量', JSON.stringify(health));
  const secret = await menu();
  ok(Array.isArray(secret) && secret.length >= 1 &&
     secret.every(r => r.code && r.name), '0924 房间菜单含房间名与房间号');
  ok((await fetch(BASE + '/api/rooms')).status === 404, '不带口令时房间菜单不显示');

  console.log('== 主界面：输入房间号提示对应房间名 ==');
  const nameOf = async code => (await (await fetch(BASE + '/api/room-name?code=' + encodeURIComponent(code))).json());
  const known = secret[0];
  const hintOk = await nameOf(known.code);
  ok(hintOk.exists === true && hintOk.name === known.name,
     '输入已存在的房间号可查到对应房间名', JSON.stringify(hintOk));
  ok(typeof hintOk.count === 'number' && typeof hintOk.listeners === 'number',
     '房间名提示附带曲目数与在线人数');
  ok((await nameOf('9999')).exists === false, '不存在的房间号不会误报房间名');
  ok((await nameOf('0924')).exists === false, '0924 口令不会被当作房间名查询');

  if (secret.length < 2) {
    console.log('自检需要至少 2 个房间（music/ 下至少两个文件夹），当前只有 ' + secret.length + ' 个，后续用例已跳过。');
    process.exit(1);
  }

  console.log('== 自动按文件夹名递增编号 ==');
  ok(secret.every(r => /^\d{4}$/.test(r.code)), '自动分配的房间号是 4 位数字', JSON.stringify(secret));
  const names = secret.map(r => r.name).sort();
  const codeByName = Object.fromEntries(secret.map(r => [r.name, Number(r.code)]));
  // 号码是分批分配的：已有号一律保留、听众还能改号，所以不要求「全局按名字严格递增」；
  // 真正的「按文件夹名排序递增分配」由后面定时扫描同时新建两个文件夹的用例实测。
  const nums = Object.values(codeByName);
  ok(new Set(nums).size === nums.length && nums.every(v => v >= 1 && v <= 9999),
     '自动分配的房间号互不重复且为递增编号', names.map(n => n + '=' + codeByName[n]).join(' / '));
  const mainName = secret.find(r => r.name === names[0]).name;
  const mainCode = secret.find(r => r.name === mainName).code;
  const secondCode = secret.find(r => r.name !== mainName).code;

  console.log('== WebSocket 加入房间 ==');
  const a = new Client('A'), b = new Client('B');
  await Promise.all([a.ready, b.ready]);
  a.join('阿腾', mainCode);
  const joinedA = await a.next(m => m.type === 'joined');
  ok(joinedA.songs.length >= 2, '房间歌单来自文件夹', 'songs=' + joinedA.songs.length);
  ok(joinedA.state.code === mainCode && joinedA.state.queue.length === joinedA.songs.length,
     '房间状态含播放队列');
  const firstSong = joinedA.songs[0];
  ok(!!firstSong.title && !!firstSong.artist, '歌曲含歌名 / 歌手', JSON.stringify(firstSong));

  b.join('小娟', mainCode);
  const joinedB = await b.next(m => m.type === 'joined');
  // 房间里可能还有真实听众，故只校验测试用户都在列表里，不断言绝对人数
  const stateB = await a.state(s => s.users.length >= 2 && s.users.some(u => u.name === '小娟'));
  ok(stateB.users.length >= 2 && stateB.users.some(u => u.name === '小娟'), '在线用户实时同步');
  ok(joinedB.state.currentSongId === joinedA.state.currentSongId, '两人进入时听同一首歌');
  const liveMenu = await menu();
  const liveRoom = liveMenu.find(r => r.name === mainName);
  ok(liveRoom && typeof liveRoom.listeners === 'number' && liveRoom.listeners >= 2,
     '0924 菜单实时显示房间在线人数', JSON.stringify(liveMenu));

  console.log('== 播放控制 ==');
  // 房间里可能有真实听众留下的暂停状态，先把状态推到确定的「播放中」，
  // 否则 pause 不会改变状态、也就不会广播，导致误判超时。
  a.mark(); b.mark();
  a.send({ type: 'control', action: 'toggle' });
  let prep = await b.state(() => true);
  if (!prep.playing) {
    a.mark(); b.mark();
    a.send({ type: 'control', action: 'toggle' });
    prep = await b.state(s => s.playing === true);
  }
  a.mark(); b.mark();
  a.send({ type: 'control', action: 'pause' });
  await b.state(s => !s.playing);
  a.mark(); b.mark();
  a.send({ type: 'control', action: 'play' });
  const playState = await b.state(s => s.playing === true);
  ok(playState.playing === true, '一人点播放，另一人同步播放');

  a.mark(); b.mark();
  const third = joinedA.songs[2];
  a.send({ type: 'control', action: 'playNext', songId: third.id });
  ok((await b.state(s => s.nextSongId === third.id)).nextSongId === third.id, '「下一首播放」已指定');

  a.mark(); b.mark();
  b.send({ type: 'control', action: 'next' });
  const switched = await a.state(s => s.currentSongId === third.id);
  ok(switched.currentSongId === third.id && switched.nextSongId === null, '按「下一首」播放了指定的歌');

  a.mark(); b.mark();
  const fifth = joinedA.songs[4];
  b.send({ type: 'control', action: 'playNow', songId: fifth.id });
  const replaced = await a.state(s => s.currentSongId === fifth.id);
  ok(replaced.currentSongId === fifth.id && replaced.positionMs < 500, '「立即顶替播放」生效');

  a.mark(); b.mark();
  const queue = replaced.queue.slice().reverse();
  a.send({ type: 'control', action: 'reorder', queue });
  const reordered = await b.state(s => s.queue.join() === queue.join());
  ok(reordered.currentSongId === fifth.id, '调整顺序不打断当前歌曲');

  a.mark(); b.mark();
  b.send({ type: 'control', action: 'mode', mode: 'SHUFFLE' });
  ok((await a.state(s => s.mode === 'SHUFFLE')).mode === 'SHUFFLE', '切换播放模式');

  a.mark(); b.mark();
  b.send({ type: 'control', action: 'pause' });
  ok((await a.state(s => !s.playing)).playing === false, '暂停同步');

  console.log('== 聊天室 ==');
  a.mark(); b.mark();
  a.send({ type: 'chat', text: '这首歌真好听 <img onerror=alert(1)>' });
  const cm = (await b.next(m => m.type === 'chat')).message;
  ok(cm.text.includes('<img'), '消息按纯文本处理（含原始字符）');
  ok(cm.time > 0 && !!cm.songTitle && typeof cm.positionMs === 'number',
     '消息带发送时间 / 当时的歌曲 / 歌曲内位置', JSON.stringify(cm));
  ok(cm.songTitle === fifth.title, '歌曲语境是当前播放的歌');

  console.log('== 房间内上传本地歌曲（支持多首） ==');
  const beforeCount = (await menu()).find(r => r.name === mainName).count;
  const sampleName = fs.readdirSync(path.join(MUSIC, mainName)).find(f => /\.(mp3|wav)$/i.test(f));
  const sampleBuf = fs.readFileSync(path.join(MUSIC, mainName, sampleName));
  const upNames = ['自检上传甲.mp3', '自检上传乙.mp3'];
  const noToken = new FormData();
  noToken.append('files', new Blob([sampleBuf]), upNames[0]);
  const noTokenRes = await (await fetch(BASE + '/api/upload', { method: 'POST', body: noToken })).json();
  ok(!!noTokenRes.error && noTokenRes.error.includes('进入房间'), '未进入房间时不能上传歌曲');

  const fd = new FormData();
  fd.append('token', joinedA.uploadToken);
  fd.append('code', mainCode);
  upNames.forEach(n => fd.append('files', new Blob([sampleBuf]), n));
  fd.append('files', new Blob(['not audio']), '自检非法文件.txt');
  a.mark(); b.mark();
  const upRes = await (await fetch(BASE + '/api/upload', { method: 'POST', body: fd })).json();
  ok(upRes.ok === true && upRes.added && upRes.added.length === 2,
     '一次上传多首本地歌曲成功', JSON.stringify(upRes));
  ok(Object.keys(upRes.skipped || {}).some(n => n.includes('自检非法文件')), '非音频文件被跳过');
  ok(upNames.every(n => fs.existsSync(path.join(MUSIC, mainName, n))), '歌曲写入了当前房间的文件夹');
  const songsMsg = await b.next(m => m.type === 'songs', 6000);
  ok(upNames.every(n => (songsMsg.songs || []).some(s => s.fileName === n)),
     '房间内其他人无需刷新就收到新歌单');
  ok((await menu()).find(r => r.name === mainName).count === beforeCount + 2, '房间菜单曲目数同步更新');
  const newSong = (songsMsg.songs || []).find(s => s.fileName === upNames[0]);
  const upAudio = await fetch(BASE + '/api/audio/' + newSong.id, { headers: { Range: 'bytes=0-99' } });
  ok(upAudio.status === 206, '上传的歌曲立即可通过音频流播放');

  // 同名歌曲直接跳过：既不与房间里已有的歌重复，也不在同一次上传里重复
  const dupFd = new FormData();
  dupFd.append('token', joinedA.uploadToken);
  dupFd.append('code', mainCode);
  dupFd.append('files', new Blob([sampleBuf]), upNames[0]);       // 房间里已有
  dupFd.append('files', new Blob([sampleBuf]), '自检同名.mp3');
  dupFd.append('files', new Blob([sampleBuf]), '自检同名.mp3');   // 同批次里重复
  const dupUp = await (await fetch(BASE + '/api/upload', { method: 'POST', body: dupFd })).json();
  ok(dupUp.added?.length === 1 && dupUp.added[0] === '自检同名.mp3',
     '同名歌曲直接跳过，同批次重复的只保留一首', JSON.stringify(dupUp));
  ok(Object.values(dupUp.skipped || {}).some(w => w.includes('同名')),
     '被跳过的同名歌曲给出原因', JSON.stringify(dupUp.skipped));
  ok(!fs.existsSync(path.join(MUSIC, mainName, '自检上传甲_2.mp3')) &&
     !fs.existsSync(path.join(MUSIC, mainName, '自检同名_2.mp3')),
     '同名不再生成 _2 等副本');
  ok((await menu()).find(r => r.name === mainName).count === beforeCount + 3,
     '同名跳过后曲目数只增加真正的新歌');

  [...upNames, '自检同名.mp3'].forEach(n =>
      fs.rmSync(path.join(MUSIC, mainName, n), { force: true }));
  await fetch(BASE + '/api/rescan', { method: 'POST' });
  ok((await menu()).find(r => r.name === mainName).count === beforeCount, '清理测试歌曲后歌单恢复');

  console.log('== ZIP 压缩包上传（自动解压提取音频） ==');
  const zipSample = fs.readFileSync(path.join(MUSIC, mainName, sampleName));
  const zipNames = ['自检压缩包甲.mp3', '自检压缩包乙.mp3', '自检越界.mp3'];
  const zipUtf8 = makeZip([
    { name: '自检压缩包甲.mp3', data: zipSample },
    { name: '子目录/自检压缩包乙.mp3', data: zipSample },
    { name: '../自检越界.mp3', data: zipSample },          // Zip Slip 尝试，应被拍平到房间文件夹内
    { name: '说明.txt', data: 'not audio' },
    { name: '__MACOSX/._自检压缩包甲.mp3', data: zipSample },
  ]);
  const postZip = async (buffer, filename, token) => {
    const fd = new FormData();
    if (token) fd.append('token', token);
    fd.append('zip', new Blob([buffer]), filename);
    return (await fetch(BASE + '/api/upload/zip', { method: 'POST', body: fd })).json();
  };
  ok(!!(await postZip(zipUtf8, '自检曲库.zip', null)).error?.includes('进入房间'),
     '未进入房间时不能上传压缩包');
  ok((await postZip(Buffer.from('not a zip'), '自检曲库.txt', joinedA.uploadToken)).error?.includes('.zip'),
     '非 .zip 文件被拒绝');

  const zipBefore = (await menu()).find(r => r.name === mainName).count;
  a.mark(); b.mark();
  const zipRes = await postZip(zipUtf8, '自检曲库.zip', joinedA.uploadToken);
  ok(zipRes.ok === true && zipRes.added.length === 3,
     '上传 zip 后服务器自动解压出 3 首歌曲', JSON.stringify(zipRes.added));
  ok(zipRes.entries === 5 && zipRes.archive === '自检曲库.zip', '返回压缩包名与条目数');
  ok(Object.keys(zipRes.skipped || {}).some(n => n.includes('说明.txt')), '压缩包内非音频文件被跳过');
  ok(!zipRes.added.some(n => n.includes('._')), 'macOS 元数据不会被当成歌曲');
  ok(zipNames.every(n => fs.existsSync(path.join(MUSIC, mainName, n))),
     '内部子目录被拍平写入当前房间的文件夹');
  ok(!fs.existsSync(path.join(MUSIC, '自检越界.mp3')), 'Zip Slip 路径穿越被阻止');
  // 会有多次 songs 广播（上一次重扫的回执可能晚到），等到真正包含新歌的那一条
  const zipSongs = await b.next(m => m.type === 'songs' &&
      zipNames.every(n => (m.songs || []).some(s => s.fileName === n)), 6000);
  ok(!!zipSongs, '房间内其他人无需刷新就收到解压出来的新歌');
  ok((await menu()).find(r => r.name === mainName).count === zipBefore + 3, '菜单曲目数同步更新');

  // Windows 常用 GBK 编码的中文文件名：服务端应自动回退到 GBK 解码
  const zipGbk = makeZip([
    { name: Buffer.from('47424bd6d0cec4c7fa2e6d7033', 'hex'), data: zipSample, utf8: false },
    { name: 'ascii-song.mp3', data: zipSample, utf8: false },
  ]);
  const gbkRes = await postZip(zipGbk, '自检GBK.zip', joinedA.uploadToken);
  ok(gbkRes.ok === true && gbkRes.added.includes('GBK中文曲.mp3'),
     'GBK 编码的中文文件名被正确识别', JSON.stringify(gbkRes.added));

  const dupRes = await postZip(makeZip([{ name: '自检压缩包甲.mp3', data: zipSample }]),
      '自检重复.zip', joinedA.uploadToken);
  ok(dupRes.added?.length === 0 &&
     Object.values(dupRes.skipped || {}).some(w => w.includes('同名')),
     'zip 内与房间已有歌曲同名的条目被跳过', JSON.stringify(dupRes));
  ok(!fs.existsSync(path.join(MUSIC, mainName, '自检压缩包甲_2.mp3')),
     'zip 同名条目不会生成 _2 副本');

  const flatDupRes = await postZip(makeZip([
    { name: '甲/自检拍平同名.mp3', data: zipSample },
    { name: '乙/自检拍平同名.mp3', data: zipSample }
  ]), '自检拍平同名.zip', joinedA.uploadToken);
  ok(flatDupRes.added?.length === 1 && flatDupRes.added[0] === '自检拍平同名.mp3',
     'zip 子目录拍平后同名的歌只写入一首', JSON.stringify(flatDupRes.added));

  ['自检压缩包甲.mp3', '自检压缩包乙.mp3', '自检越界.mp3',
   'GBK中文曲.mp3', 'ascii-song.mp3', '自检拍平同名.mp3'].forEach(n =>
      fs.rmSync(path.join(MUSIC, mainName, n), { force: true }));
  await fetch(BASE + '/api/rescan', { method: 'POST' });
  ok((await menu()).find(r => r.name === mainName).count === zipBefore, '清理压缩包测试曲后歌单恢复');

  console.log('== 音频 Range ==');
  const range = await fetch(BASE + '/api/audio/' + firstSong.id, { headers: { Range: 'bytes=0-1023' } });
  ok(range.status === 206 && range.headers.get('content-range')?.startsWith('bytes 0-1023/'),
     '206 Partial Content', range.status + ' ' + range.headers.get('content-range'));
  ok(range.headers.get('accept-ranges') === 'bytes', 'Accept-Ranges: bytes');
  const full = await fetch(BASE + '/api/audio/' + firstSong.id, { method: 'HEAD' });
  ok(full.status === 200 && Number(full.headers.get('content-length')) > 0, 'HEAD 返回音频长度');

  console.log('== 听众修改房间号 ==');
  const newCode = '8888';
  a.mark(); b.mark();
  a.send({ type: 'control', action: 'setCode', newCode });
  ok((await b.state(s => s.code === newCode)).code === newCode, '听众改号后全房间同步新号');
  const menu2 = await menu();
  ok(menu2.some(r => r.code === newCode && r.name === mainName), '房间菜单同步显示新的房间号');
  ok(!menu2.some(r => r.code === mainCode), '旧房间号从菜单消失');
  ok((await nameOf(newCode)).name === mainName && (await nameOf(mainCode)).exists === false,
     '主界面房间名提示跟随改号实时更新');
  const old = new Client('OLD'); await old.ready;
  old.join('旧号', mainCode);
  ok((await old.next(m => m.type === 'error')).text.includes('房间号不存在'), '旧房间号已失效');
  old.close();
  const fresh = new Client('NEW'); await fresh.ready;
  fresh.join('新号', newCode);
  ok((await fresh.next(m => m.type === 'joined')).state.code === newCode, '可用新房间号加入');
  fresh.close();

  a.mark();
  a.send({ type: 'control', action: 'setCode', newCode: secondCode });
  ok((await a.next(m => m.type === 'error')).text.includes('已被'), '与其它房间号冲突被拒绝');
  a.mark();
  a.send({ type: 'control', action: 'setCode', newCode: '0924' });
  ok((await a.next(m => m.type === 'error')).text.includes('保留'), '0924 菜单口令被拒绝');
  a.mark();
  a.send({ type: 'control', action: 'setCode', newCode: 'abc' });
  ok((await a.next(m => m.type === 'error')).text.includes('数字'), '非数字房间号被拒绝');
  const saved = JSON.parse(fs.readFileSync(path.resolve('server-data/room-codes.json'), 'utf8'));
  ok(saved[mainName] === newCode, '改号结果落盘到 room-codes.json');

  // 把房间号改回去，不留测试痕迹（也让新文件夹能拿到递增的 0004）
  a.mark(); b.mark();
  a.send({ type: 'control', action: 'setCode', newCode: mainCode });
  await b.state(s => s.code === mainCode);

  console.log('== 定时自动扫描文件夹 ==');
  // 同时新建两个名字排序不同的文件夹，验证「按文件夹名排序、依次赋予递增号」
  const tmpA = path.join(MUSIC, 'AA自检临时甲');
  const tmpZ = path.join(MUSIC, 'ZZ自检临时乙');
  fs.rmSync(tmpA, { recursive: true, force: true });
  fs.rmSync(tmpZ, { recursive: true, force: true });
  fs.mkdirSync(tmpA, { recursive: true });
  fs.mkdirSync(tmpZ, { recursive: true });
  const sample = fs.readdirSync(path.join(MUSIC, names[0])).find(f => /\.(mp3|wav)$/i.test(f));
  for (const d of [tmpA, tmpZ]) fs.copyFileSync(path.join(MUSIC, names[0], sample),
      path.join(d, '自检测试曲.mp3'));
  let appearedA = null, appearedZ = null;
  for (let i = 0; i < 40; i++) {
    await sleep(1000);
    const list = await menu();
    appearedA = list.find(r => r.name === 'AA自检临时甲') || null;
    appearedZ = list.find(r => r.name === 'ZZ自检临时乙') || null;
    if (appearedA && appearedZ) break;
  }
  ok(!!appearedA && !!appearedZ && /^\d{4}$/.test(appearedA.code) && /^\d{4}$/.test(appearedZ.code),
     '无需重启，自动扫描发现新文件夹并编号',
     [appearedA && appearedA.code, appearedZ && appearedZ.code].join(' / '));
  // 号码回收后可复用，所以规则是「未被占用的最小递增号」（跳过 0924），而非大于历史最大号
  const used = new Set(secret.map(r => Number(r.code)));
  let expectCode = 1;
  while (used.has(expectCode) || expectCode === 924) expectCode++;
  ok(!!appearedA && Number(appearedA.code) === expectCode,
     '新文件夹得到最小可用的递增房间号', '期望 ' + expectCode + '，实际 ' + (appearedA ? appearedA.code : '-'));
  ok(!!appearedA && !!appearedZ && Number(appearedZ.code) === Number(appearedA.code) + 1,
     '按文件夹名字的递增顺序赋予新房间号',
     appearedA && appearedZ ? `AA=${appearedA.code} / ZZ=${appearedZ.code}` : '-');
  fs.rmSync(tmpA, { recursive: true, force: true });
  fs.rmSync(tmpZ, { recursive: true, force: true });
  await fetch(BASE + '/api/rescan', { method: 'POST' });
  const after = await menu();
  ok(!after.some(r => r.name === 'AA自检临时甲' || r.name === 'ZZ自检临时乙'), '文件夹删除后房间自动移除');
  const registry = JSON.parse(fs.readFileSync(path.resolve('server-data/room-codes.json'), 'utf8'));
  ok(registry['AA自检临时甲'] === undefined && registry['ZZ自检临时乙'] === undefined,
     '删除文件夹后回收其房间号');

  console.log('== 无人时冻结 ==');
  a.close(); b.close();
  await sleep(1800);
  const c = new Client('C');
  await c.ready;
  c.join('后来的人', mainCode);
  const joinedC = await c.next(m => m.type === 'joined');
  ok(joinedC.chat.length >= 1, '聊天记录在改号、重扫与新人加入后仍在');
  const left = joinedC.state.users || [];
  ok(left.some(u => u.name === '后来的人') && !left.some(u => ['阿腾', '小娟', '新号'].includes(u.name)),
     '离开后在线人数正确', JSON.stringify(left.map(u => u.name)));
  ok(joinedC.state.positionMs < 3000, '无人期间进度不空转', 'position=' + joinedC.state.positionMs);
  c.send({ type: 'control', action: 'play' });  // 恢复播放，不把暂停状态留给房间里的真实听众
  c.close();
  await sleep(800);
  const afterLeave = (await menu()).find(r => r.name === mainName);
  ok(afterLeave && afterLeave.listeners < liveRoom.listeners,
     '听众离开后菜单在线人数实时减少',
     liveRoom.listeners + ' -> ' + (afterLeave && afterLeave.listeners));

  console.log('\n结果：' + passed + ' 通过，' + failed + ' 失败');
  process.exit(failed ? 1 : 0);
}

main().catch(e => { console.error('测试异常：', e); process.exit(1); });
