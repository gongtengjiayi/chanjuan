/**
 * 婵娟自检脚本（需要 Node 22+，因为使用内置 WebSocket）
 * 用法：先启动 java -jar target/chanyuan.jar，再在项目根目录执行 node tools/smoke-test.mjs
 * 会临时新建一个文件夹验证定时自动扫描，结束后自动清理。
 */
import fs from 'node:fs';
import path from 'node:path';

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
  const secret = await menu();
  ok(Array.isArray(secret) && secret.length >= 1 &&
     secret.every(r => r.code && r.name), '0924 房间菜单含房间名与房间号');
  ok((await fetch(BASE + '/api/rooms')).status === 404, '不带口令时房间菜单不显示');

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
  const maxOld = Math.max(...secret.map(r => Number(r.code)));
  ok(!!appearedA && Number(appearedA.code) > maxOld,
     '新文件夹得到递增的下一个房间号', appearedA ? appearedA.code : '-');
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

  console.log('\n结果：' + passed + ' 通过，' + failed + ' 失败');
  process.exit(failed ? 1 : 0);
}

main().catch(e => { console.error('测试异常：', e); process.exit(1); });
