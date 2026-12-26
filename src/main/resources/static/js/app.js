(() => {
'use strict';

const $ = id => document.getElementById(id);
// 当前正在播放/待播放的元素会动态切换；其余槽位提前加载队列里的下两首。
const AUDIO_SLOTS = 3; // 1 首当前 + 2 首预加载
let A = $('audio');
const audioPool = [{ el: A, songId: null, lastUsed: 0 }];
let audioUseSeq = 0;
const pad = n => String(n).padStart(2, '0');
const esc = s => String(s == null ? '' : s).replace(/[&<>"']/g,
    c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

const S = {
  ws: null, joined: false, leaving: false,
  name: '', code: '', you: '', secret: '0924',
  songs: [], byId: {}, state: null, chat: [],
  offset: 0, pingSamples: [], stateServerTime: 0, currentSongId: null, trackActivatedAt: 0,
  listTab: 'songs', query: '', tab: 'player', lastListSig: '',
  draggingId: null, seeking: false, gestureBound: false,
  lastChatSong: null, unread: 0,
  volume: 0.8, muted: false,  // 本地音量与静音，只影响当前浏览器
  uploadToken: '', uploading: false, uploadMaxMb: 500, uploadMaxZipMb: 10240,
  menuTimer: null, menuKey: '',
  roomNameTimer: null, roomNameSeq: 0
};

/* ------------------------------------------------------------ 工具 */
/** 配置里上限仍以 MB 为单位，界面上整 GB 时显示成 10GB 更好读 */
function fmtMb(mb) {
  const n = Number(mb) || 0;
  return n > 0 && n % 1024 === 0 ? (n / 1024) + 'GB' : n + 'MB';
}
function fmtTime(ms) {
  const t = Math.max(0, Math.floor((ms || 0) / 1000));
  const h = Math.floor(t / 3600), m = Math.floor(t % 3600 / 60), s = t % 60;
  return h > 0 ? `${h}:${pad(m)}:${pad(s)}` : `${pad(m)}:${pad(s)}`;
}
function fmtClock(t) {
  const d = new Date(t || Date.now());
  return `${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`;
}
let toastTimer = null;
function toast(text) {
  const el = $('toast');
  el.textContent = text;
  el.classList.remove('hidden');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => el.classList.add('hidden'), 2800);
}
function setConn(ok, text) {
  const el = $('connStatus');
  el.textContent = text;
  el.classList.toggle('off', !ok);
}
function send(obj) { if (S.ws && S.ws.readyState === 1) S.ws.send(JSON.stringify(obj)); }
function sendControl(extra) { send(Object.assign({ type: 'control' }, extra)); }

/* ------------------------------------------------------------ 连接 */
function connect() {
  setConn(false, '连接中…');
  const url = (location.protocol === 'https:' ? 'wss://' : 'ws://') + location.host + '/ws';
  let ws;
  try { ws = new WebSocket(url); } catch (e) { toast('无法建立连接'); return; }
  S.ws = ws;
  ws.onopen = () => {
    setConn(true, '已连接');
    send({ type: 'join', name: S.name, room: S.code });
    ping(); setTimeout(ping, 300); setTimeout(ping, 900);
  };
  ws.onmessage = ev => { try { handle(JSON.parse(ev.data)); } catch (e) { console.warn('消息解析失败', e); } };
  ws.onerror = () => setConn(false, '连接异常');
  ws.onclose = () => {
    setConn(false, '已断开');
    if (!S.leaving) { toast('连接断开，正在重连…'); setTimeout(connect, 1600); }
  };
}
function ping() { send({ type: 'ping', t: Date.now() }); }

function handle(m) {
  switch (m.type) {
    case 'pong': {
      const t = Number(m.t) || Date.now();
      const rtt = Date.now() - t;
      S.pingSamples.push({ rtt, off: m.serverTime - (t + Date.now()) / 2 });
      if (S.pingSamples.length > 7) S.pingSamples.shift();
      // RTT 最小的样本最可信
      const best = S.pingSamples.reduce((a, b) => b.rtt < a.rtt ? b : a);
      S.offset = best.off;
      break;
    }
    case 'joined': {
      S.joined = true;
      S.you = m.you.name;
      S.uploadToken = m.uploadToken || '';
      S.songs = m.songs || [];
      S.byId = {};
      S.songs.forEach(s => S.byId[s.id] = s);
      S.chat = m.chat || [];
      S.currentSongId = null;
      S.lastListSig = '';
      resetAudioCache();
      showRoom();
      applyState(m.state, m.serverTime);
      renderChatAll();
      renderSongs();
      $('entryHint').textContent = '';
      if (m.state) rememberRoom(m.state.code, m.state.name);
      toast('已加入「' + m.state.name + '」');
      break;
    }
    case 'state': applyState(m.state, m.serverTime); break;
    case 'songs': {   // 有人上传歌曲或定时扫描到新歌：全房间同步最新歌单
      S.songs = m.songs || [];
      S.byId = {};
      S.songs.forEach(s => S.byId[s.id] = s);
      S.lastListSig = '';
      if (m.state) applyState(m.state, m.serverTime);
      renderSongs();
      if (m.state) $('uploadRoomName').textContent = m.state.name;
      break;
    }
    case 'chat':
      S.chat.push(m.message);
      appendChat(m.message, true);
      break;
    case 'notice':
      toast(m.text);
      if (m.text.includes('把房间号改成了')) {
        $('editCodePanel').classList.add('hidden');
        $('editCodeHint').textContent = '';
      }
      break;
    case 'error':
      toast(m.text);
      if (!$('editCodePanel').classList.contains('hidden')) $('editCodeHint').textContent = m.text;
      if (!S.joined) { S.leaving = true; if (S.ws) S.ws.close(); $('entryHint').textContent = m.text; }
      break;
  }
}

/* ------------------------------------------------------------ 同步核心 */
/** 依据服务端状态 + 时钟偏移，推算此刻应该播到哪里（毫秒） */
function expectedPosition() {
  const st = S.state;
  if (!st) return 0;
  const serverNow = Date.now() + S.offset;
  const elapsed = st.playing ? Math.max(0, serverNow - S.stateServerTime) : 0;
  return (st.positionMs || 0) + elapsed;
}

/* 每个槽位都是独立的 audio 元素。下一首被提升为当前元素时无需临时请求/解码，
   直接跳到房间的目标位置即可；只暂停旧元素而不销毁它，返回/循环时还能命中缓存。 */
function wireAudio(entry) {
  const el = entry.el;
  el.preload = 'auto';
  el.volume = S.volume;
  el.muted = S.muted;
  el.addEventListener('loadedmetadata', () => {
    if (el !== A) return; // 后台预加载的元数据不属于当前歌曲，不上报、不拖动
    const d = Math.round(el.duration * 1000);
    if (isFinite(d) && d > 0 && S.currentSongId) send({ type: 'reportDuration', songId: S.currentSongId, durationMs: d });
    setCurrentTime(expectedPosition());
  });
  el.addEventListener('ended', () => {
    if (el === A && S.currentSongId) send({ type: 'trackEnded', songId: S.currentSongId });
  });
  el.addEventListener('error', () => {
    if (el === A && el.getAttribute('src')) $('syncHint').textContent = '音频加载失败，请确认服务器上存在该文件';
  });
}

function clearAudioEntry(entry) {
  const el = entry.el;
  el.pause();
  el.playbackRate = 1;
  el.removeAttribute('src');
  el.load();
  entry.songId = null;
}

function resetAudioCache() {
  audioPool.forEach(clearAudioEntry);
  A = audioPool[0].el;
  S.trackActivatedAt = 0;
}

function acquireAudioEntry() {
  let entry = audioPool.find(e => !e.songId);
  if (!entry && audioPool.length < AUDIO_SLOTS) {
    entry = { el: new Audio(), songId: null, lastUsed: 0 };
    audioPool.push(entry);
    wireAudio(entry);
  }
  if (!entry) {
    // 空闲槽用完后淘汰最久未用的一首；即将被替换的旧当前曲通常最旧。
    entry = audioPool.slice().sort((a, b) => a.lastUsed - b.lastUsed)[0];
    clearAudioEntry(entry);
  }
  return entry;
}

function loadIntoAudioEntry(entry, songId) {
  entry.songId = songId;
  entry.lastUsed = ++audioUseSeq;
  entry.el.preload = 'auto';
  entry.el.src = 'api/audio/' + songId;
  entry.el.load();
}

function activateSong(songId) {
  if (!songId) {
    audioPool.forEach(e => { e.el.pause(); e.el.playbackRate = 1; });
    return;
  }
  let entry = audioPool.find(e => e.songId === songId);
  audioPool.forEach(e => {
    if (e === entry) return;
    e.el.pause();
    e.el.playbackRate = 1;
  });
  if (!entry) {
    entry = acquireAudioEntry();
    loadIntoAudioEntry(entry, songId);
  }
  entry.lastUsed = ++audioUseSeq;
  A = entry.el;
  A.volume = S.volume;
  A.muted = S.muted;
  S.trackActivatedAt = Date.now();
  try { A.currentTime = 0; } catch (e) { /* 元数据就绪后再由 loadedmetadata 定位 */ }
}

/** 只保留当前曲和队列中最前面的两首，其他槽位立即释放，避免白耗带宽。 */
function refreshPreloads(st) {
  if (!st || !st.currentSongId) {
    audioPool.forEach(e => { if (e.songId) clearAudioEntry(e); });
    return;
  }
  const wanted = [st.currentSongId];
  for (const id of (st.upcoming || [])) {
    if (!id || !S.byId[id] || wanted.includes(id)) continue;
    wanted.push(id);
    if (wanted.length === AUDIO_SLOTS) break;
  }
  for (const id of wanted) {
    const existing = audioPool.find(e => e.songId === id);
    if (existing) {
      // 先“续期”仍然需要的预加载，随后腾槽时 LRU 只会淘汰不再需要的歌。
      existing.lastUsed = ++audioUseSeq;
      continue;
    }
    loadIntoAudioEntry(acquireAudioEntry(), id);
  }
  const keep = new Set(wanted);
  audioPool.forEach(e => { if (e.songId && !keep.has(e.songId)) clearAudioEntry(e); });
}

/**
 * 旧版服务端只返回 queue，没有 upcoming。为避免队列页整页空白，在旧服务端上按
 * 当前曲/模式推断一份只读预览；新版服务端始终带 upcoming，直接使用其真实计划。
 */
function withLegacyUpcoming(st) {
  if (!st || Array.isArray(st.upcoming)) return st;
  const q = Array.isArray(st.queue) ? st.queue : [];
  const upcoming = [];
  if (q.length) {
    let ci = q.indexOf(st.currentSongId);
    if (ci < 0 && Number.isInteger(st.currentIndex) && st.currentIndex >= 0) ci = st.currentIndex;
    const current = ci >= 0 ? q[ci] : q[0];
    const override = st.nextSongId && q.includes(st.nextSongId) ? st.nextSongId : null;
    if (st.mode === 'SINGLE') {
      upcoming.push(override || current);
    } else {
      const seen = [];
      if (override) { seen.push(override); upcoming.push(override); }
      const start = override ? q.indexOf(override) : Math.max(0, ci);
      for (let k = 1; k <= q.length; k++) {
        const id = q[(start + k) % q.length];
        if (seen.includes(id)) continue;
        // 新版在下一首覆盖时预告整轮（包括覆盖前的当前曲）；旧版旧歌单没有可靠随机计划，
        // 这里用确定性的歌单环形顺序，仅作为只读预览，界面会明确标注。
        if (!override && id === current) continue;
        upcoming.push(id);
        seen.push(id);
      }
    }
  }
  return Object.assign({}, st, { upcoming, legacyQueue: true });
}

function applyState(st, serverTime) {
  if (!st) return;
  st = withLegacyUpcoming(st);
  const oldCode = S.state ? S.state.code : null;
  S.state = st;
  S.code = st.code;   // 房间号可能被听众修改，重连时要用最新的号
  if (oldCode && oldCode !== st.code) renameHistoryCode(oldCode, st.code, st.name);
  S.stateServerTime = serverTime || Date.now();
  const target = expectedPosition();

  if (st.currentSongId !== S.currentSongId) {
    S.currentSongId = st.currentSongId;
    activateSong(st.currentSongId && S.byId[st.currentSongId] ? st.currentSongId : null);
  }
  updatePlayerUI(st, target);
  setCurrentTime(target);
  if (st.playing) tryPlay(); else { A.pause(); A.playbackRate = 1; }
  refreshPreloads(st);
  renderUsers(st.users);
  renderListFromState();
}

function updatePlayerUI(st, target) {
  const song = st.currentSongId ? S.byId[st.currentSongId] : null;
  $('nowTitle').textContent = song ? song.title : '暂无歌曲';
  $('nowArtist').textContent = song ? song.artist : '往文件夹里放几首歌吧';
  $('roomName').textContent = st.name;
  $('roomCode').textContent = st.code;
  $('disc').classList.toggle('playing', !!st.playing);
  $('playBtn').innerHTML = `<svg class="icon"><use href="#i-${st.playing ? 'pause' : 'play'}"/></svg>`;
  $('playBtn').title = st.playing ? '暂停' : '播放';
  const modes = { LOOP: '列表循环', SINGLE: '单曲循环', SHUFFLE: '随机播放' };
  $('modeBtn').textContent = modes[st.mode] || '列表循环';
  $('onlineCount').textContent = (st.users ? st.users.length : 0) + ' 人在听';
  $('userCountSmall').textContent = '(' + (st.users ? st.users.length : 0) + ')';
  updateProgress(target);
}

function updateProgress(ms) {
  if (S.seeking) return;
  const dur = (S.state && S.state.durationMs) || (isFinite(A.duration) ? A.duration * 1000 : 0) || 0;
  $('curTime').textContent = fmtTime(ms);
  $('totalTime').textContent = fmtTime(dur);
  $('seekBar').value = dur > 0 ? Math.min(1000, Math.round(ms / dur * 1000)) : 0;
}

function setCurrentTime(ms) {
  if (!A.getAttribute('src')) return;
  const dur = (isFinite(A.duration) && A.duration > 0) ? A.duration : (S.state ? S.state.durationMs / 1000 : 0);
  let t = Math.max(0, ms / 1000);
  if (dur > 0) t = Math.min(t, Math.max(0, dur - 0.15));
  if (Math.abs(A.currentTime - t) > 0.3) { try { A.currentTime = t; } catch (e) { /* 尚未加载完成 */ } }
}

function tryPlay() {
  const p = A.play();
  if (p && p.catch) p.catch(() => {
    $('syncHint').textContent = '浏览器需要一次轻触才能开启声音，请点击页面任意位置';
    if (S.gestureBound) return;
    S.gestureBound = true;
    const once = () => {
      $('syncHint').textContent = '';
      A.play().catch(() => {});
      document.removeEventListener('click', once);
      document.removeEventListener('touchend', once);
      S.gestureBound = false;
    };
    document.addEventListener('click', once);
    document.addEventListener('touchend', once);
  });
}

/** 周期校正：小偏差用播放速率微调，大偏差直接跳转，保证所有人听到的位置一致 */
function align() {
  if (!S.state) return;
  const target = expectedPosition();
  updateProgress(target);
  if (!A.getAttribute('src')) return;
  if (S.state.playing && !A.paused) {
    const diff = target - A.currentTime * 1000;
    if (Math.abs(diff) > 900) { setCurrentTime(target); A.playbackRate = 1; }
    // 换歌后的缓冲/起播阶段以及正在 seek 时不加减速，避免开头几秒出现“快放”。
    else if (A.seeking || A.readyState < 3 || Date.now() - S.trackActivatedAt < 1200) A.playbackRate = 1;
    else if (Math.abs(diff) > 130) A.playbackRate = diff > 0 ? 1.035 : 0.965;
    else A.playbackRate = 1;
  } else {
    A.playbackRate = 1;
    setCurrentTime(target);
  }
}

/* ------------------------------------------------------------ 听众 */
function renderUsers(users) {
  const box = $('userList');
  box.innerHTML = '';
  (users || []).forEach(u => {
    const el = document.createElement('span');
    el.className = 'user-pill' + (u.name === S.you ? ' me' : '');
    const dot = document.createElement('i');
    el.appendChild(dot);
    el.appendChild(document.createTextNode(u.name + (u.name === S.you ? '（我）' : '')));
    box.appendChild(el);
  });
}

/* ------------------------------------------------------------ 歌单 / 队列 */
function listRenderSignature() {
  const st = S.state || {};
  return JSON.stringify([
    S.listTab, S.query,
    S.listTab === 'queue' ? (st.upcoming || []) : S.songs.map(s => s.id),
    st.currentSongId || '', st.nextSongId || '', st.mode || ''
  ]);
}

function renderListFromState() {
  if (listRenderSignature() !== S.lastListSig) renderSongs();
  else updateSongHighlights();
}

function renderLetters(list, box) {
  const nav = $('letters');
  nav.replaceChildren();
  const groups = new Map();
  list.forEach(({initial}, i) => {
    if (initial && !groups.has(initial)) groups.set(initial, i);
  });
  nav.style.setProperty('--count', groups.size);
  for (const [letter, i] of groups) {
    const button = document.createElement('button');
    button.textContent = letter;
    button.onclick = () => {
      const row = box.children[i];
      box.scrollTop += row.getBoundingClientRect().top - box.getBoundingClientRect().top;
      nav.querySelector('.picked')?.classList.remove('picked');
      button.classList.add('picked');
    };
    nav.appendChild(button);
  }
  function select(e) {
    const button = document.elementFromPoint(e.clientX, e.clientY);
    if (button?.parentNode === nav && !button.classList.contains('picked')) button.click();
  }
  nav.onpointerdown = e => {
    nav.setPointerCapture(e.pointerId);
    nav.querySelector('.picked')?.classList.remove('picked');
    select(e);
  };
  nav.onpointermove = e => { if (nav.hasPointerCapture(e.pointerId)) select(e); };
}

function renderSongs() {
  const box = $('songList');
  box.innerHTML = '';
  const q = S.query.trim().toLowerCase();
  const isQueue = S.listTab === 'queue';
  const st = S.state || {};
  const ids = isQueue
      ? (Array.isArray(st.upcoming) ? st.upcoming : [])
      : S.songs.map(s => s.id);
  const list = ids.map(id => S.byId[id]).filter(Boolean)
      .filter(s => !q || (s.title + ' ' + s.artist).toLowerCase().includes(q));
  const reorderable = isQueue && !!S.state && !st.legacyQueue && st.mode !== 'SINGLE' && (st.upcoming || []).length > 1;
  S.lastListSig = listRenderSignature();
  $('listCount').textContent = isQueue
      ? (q ? '显示 ' + list.length + ' / 共 ' + ids.length + ' 首待播' : '接下来 ' + list.length + ' 首')
      : list.length + ' 首';
  $('queueTools').classList.toggle('hidden', !reorderable);
  $('queueHint').textContent = isQueue && st.legacyQueue
      ? '当前服务端版本较旧，这里是待播预览；升级并重启服务端后可查看、调整真实队列'
      : isQueue && st.mode === 'SHUFFLE'
      ? '本轮随机顺序已固定，可拖动或用箭头调整接下来的播放顺序'
      : '拖动歌曲或用箭头调整接下来将播放的顺序';
  $('searchInput').placeholder = isQueue ? '搜索接下来会播放的歌曲' : '搜索房间歌单中的歌曲';
  document.querySelectorAll('[data-list-tab]').forEach(b => b.classList.toggle('active', b.dataset.listTab === S.listTab));
  renderLetters(isQueue ? [] : list, box);
  if (!list.length) {
    const tip = q ? '没有找到匹配的歌曲<br>试试别的关键词'
        : isQueue ? '接下来没有待播放的歌曲'
        : '这个房间的歌单还是空的<br>把音乐放进对应的文件夹后调用 /api/rescan';
    box.innerHTML = '<div class="empty-tip">' + tip + '</div>';
    return;
  }
  list.forEach((s, i) => box.appendChild(songRow(s, i, reorderable)));
}

function songRow(s, i, reorderable) {
  const st = S.state;
  const inQueue = S.listTab === 'queue';
  const cur = st && st.currentSongId === s.id;
  const nextTag = st && st.nextSongId === s.id;
  const firstUpcoming = inQueue && st && Array.isArray(st.upcoming) && st.upcoming[0] === s.id;
  const nextBadge = nextTag || firstUpcoming;
  const row = document.createElement('div');
  row.className = 'song-row' + (cur ? ' current' : '');
  row.dataset.id = s.id;
  row.innerHTML =
    `<div class="song-idx">${!inQueue && cur ? '♪' : (i + 1)}</div>` +
    `<div class="song-main"><div class="song-title">${esc(s.title)}</div>` +
    `<div class="song-sub">${esc(s.artist)}${cur && inQueue ? ' · <b style="color:var(--gold)">当前播放</b>' : ''}` +
    `${nextBadge ? ' · <b style="color:var(--gold)">下一首</b>' : ''}</div></div>` +
    `<div class="song-dur">${fmtTime(s.durationMs)}</div>` +
    `<div class="song-ops">` +
      (reorderable ? `<button class="move-btn" data-act="up" title="上移">↑</button><button class="move-btn" data-act="down" title="下移">↓</button>` : '') +
      `<button class="mini-btn" data-act="playNow" title="立即顶替当前播放">顶替</button>` +
      `<button class="mini-btn ${nextBadge ? 'next-tag' : ''}" data-act="playNext" ${cur ? 'disabled' : ''} title="设为下一首播放">下一首</button>` +
    `</div>`;
  if (reorderable) row.draggable = true;
  return row;
}

function updateSongHighlights() {
  const st = S.state;
  if (!st) return;
  const inQueue = S.listTab === 'queue';
  document.querySelectorAll('#songList .song-row').forEach((row, i) => {
    const id = row.dataset.id;
    const cur = id === st.currentSongId;
    row.classList.toggle('current', cur);
    const idx = row.querySelector('.song-idx');
    if (idx) idx.textContent = !inQueue && cur ? '♪' : (i + 1);
    const nextBtn = row.querySelector('[data-act="playNext"]');
    if (nextBtn) {
      nextBtn.disabled = cur;
      const firstUpcoming = inQueue && Array.isArray(st.upcoming) && st.upcoming[0] === id;
      nextBtn.classList.toggle('next-tag', id === st.nextSongId || firstUpcoming);
    }
  });
}

function upcomingIds() {
  return S.state && Array.isArray(S.state.upcoming) ? S.state.upcoming.slice() : [];
}

function visibleSongIds() {
  return Array.from(document.querySelectorAll('#songList .song-row')).map(r => r.dataset.id);
}

function moveInQueue(id, dir) {
  if (S.listTab === 'queue') {
    const ids = upcomingIds();
    const visible = visibleSongIds();
    const vi = visible.indexOf(id);
    const other = vi >= 0 ? visible[vi + (dir === 'up' ? -1 : 1)] : null;
    if (!other) return;
    const i = ids.indexOf(id), j = ids.indexOf(other);
    if (i < 0 || j < 0) return;
    [ids[i], ids[j]] = [ids[j], ids[i]];
    sendControl({ action: 'reorderUpcoming', queue: ids });
    return;
  }
  const q = ((S.state && S.state.queue) || []).slice();
  const i = q.indexOf(id);
  const j = dir === 'up' ? i - 1 : i + 1;
  if (i < 0 || j < 0 || j >= q.length) return;
  [q[i], q[j]] = [q[j], q[i]];
  sendControl({ action: 'reorder', queue: q });
}
function dropReorder(fromId, toId) {
  if (S.listTab === 'queue') {
    const ids = upcomingIds();
    const i = ids.indexOf(fromId), j = ids.indexOf(toId);
    if (i < 0 || j < 0 || i === j) return;
    ids.splice(i, 1);
    ids.splice(ids.indexOf(toId) + (i < j ? 1 : 0), 0, fromId);
    sendControl({ action: 'reorderUpcoming', queue: ids });
    return;
  }
  const q = ((S.state && S.state.queue) || []).slice();
  const i = q.indexOf(fromId), j = q.indexOf(toId);
  if (i < 0 || j < 0) return;
  q.splice(i, 1);
  q.splice(q.indexOf(toId) + (i < j ? 1 : 0), 0, fromId);
  sendControl({ action: 'reorder', queue: q });
}

/* ------------------------------------------------------------ 聊天 */
function renderChatAll() {
  const box = $('chatList');
  box.innerHTML = '';
  S.lastChatSong = null;
  S.chat.forEach(m => appendChat(m, false));
  scrollChat();
}
function appendChat(m, doScroll) {
  const box = $('chatList');
  if (m.songTitle && m.songTitle !== S.lastChatSong) {
    const d = document.createElement('div');
    d.className = 'song-divider';
    d.textContent = '播放《' + m.songTitle + '》时';
    box.appendChild(d);
    S.lastChatSong = m.songTitle;
  }
  const el = document.createElement('div');
  el.className = 'chat-msg' + (m.name === S.you ? ' mine' : '');
  const meta = document.createElement('div'); meta.className = 'msg-meta';
  const n = document.createElement('span'); n.className = 'msg-name'; n.textContent = m.name;
  const t = document.createElement('span'); t.className = 'msg-time'; t.textContent = fmtClock(m.time);
  meta.append(n, t);
  const body = document.createElement('div'); body.className = 'msg-body'; body.textContent = m.text;
  const song = document.createElement('div'); song.className = 'msg-song';
  song.textContent = `《${m.songTitle || '尚未播放'}》 ${fmtTime(m.positionMs || 0)} 时`;
  el.append(meta, body, song);
  box.appendChild(el);
  if (S.tab !== 'chat') { S.unread++; updateBadge(); }
  if (doScroll) scrollChat();
}
function scrollChat() { const b = $('chatList'); b.scrollTop = b.scrollHeight; }
function updateBadge() {
  const b = $('chatBadge');
  b.textContent = S.unread > 99 ? '99+' : S.unread;
  b.classList.toggle('hidden', S.unread <= 0);
}
function sendChat() {
  const el = $('chatInput');
  const text = el.value.trim();
  if (!text) return;
  send({ type: 'chat', text });
  el.value = ''; el.style.height = 'auto';
}

/* ------------------------------------------------------------ 界面切换 */
function setTab(tab) {
  S.tab = tab;
  document.querySelectorAll('.mobile-tabs button').forEach(b => b.classList.toggle('active', b.dataset.tab === tab));
  document.querySelectorAll('.panel').forEach(p => p.classList.toggle('active', p.dataset.tab === tab));
  if (tab === 'chat') { S.unread = 0; updateBadge(); scrollChat(); }
}
function showRoom() {
  $('entry').classList.add('hidden');
  $('roomView').classList.remove('hidden');
  setTab('player');
}
function showEntry() {
  $('roomView').classList.add('hidden');
  $('entry').classList.remove('hidden');
  $('editCodePanel').classList.add('hidden');
  onRoomInput();   // 回到主界面时重新提示当前房间号对应的房间名
}

/* ------------------------------------------------------------ 主界面 / 0924 菜单（实时在线人数） */
function stopMenuTimer() {
  if (S.menuTimer) { clearInterval(S.menuTimer); S.menuTimer = null; }
}
async function fetchRooms() {
  const r = await fetch('api/rooms?key=' + encodeURIComponent(S.secret));
  if (!r.ok) throw new Error('房间菜单口令无效');
  const d = await r.json();
  return d.rooms || [];
}
function menuKeyOf(list) { return list.map(x => x.name + '#' + x.code).join('|'); }
function onlineText(n) { return (Number(n) || 0) + ' 人在听'; }

function renderRoomList(list) {
  const box = $('roomList');
  box.innerHTML = '';
  if (!list.length) {
    box.innerHTML = '<div class="room-empty">曲库里还没有房间，请先在 music 目录下建文件夹并放入音乐。</div>';
    $('menuOnlineTotal').textContent = '0';
    return;
  }
  list.forEach(room => {
    const b = document.createElement('button');
    b.className = 'room-item';
    b.innerHTML =
      `<span class="r-code">${esc(room.code)}</span><span class="r-name">${esc(room.name)}</span>` +
      `<span class="r-meta"><span class="r-online${room.listeners ? '' : ' empty'}" data-live="${esc(room.code)}">${onlineText(room.listeners)}</span>` +
      `<span class="r-count" data-count="${esc(room.code)}">${room.count} 首</span></span>`;
    b.onclick = () => { $('roomInput').value = room.code; onRoomInput(); toast('已选择房间「' + room.name + '」'); };
    box.appendChild(b);
  });
  updateMenuLive(list);
}

/** 只更新人数数字，不重建 DOM，避免轮询时闪烁或打断点击 */
function updateMenuLive(list) {
  const map = {};
  let total = 0;
  list.forEach(room => {
    map[String(room.code)] = room;
    total += Number(room.listeners) || 0;
  });
  $('roomList').querySelectorAll('.r-online').forEach(el => {
    const room = map[el.dataset.live];
    if (!room) return;
    el.textContent = onlineText(room.listeners);
    el.classList.toggle('empty', !room.listeners);
  });
  $('roomList').querySelectorAll('.r-count').forEach(el => {
    const room = map[el.dataset.count];
    if (room) el.textContent = room.count + ' 首';
  });
  $('menuOnlineTotal').textContent = total;
}

async function refreshMenuListeners() {
  if ($('secretPanel').classList.contains('hidden')) { stopMenuTimer(); return; }
  try {
    const list = await fetchRooms();
    const key = menuKeyOf(list);
    if (key !== S.menuKey) { S.menuKey = key; renderRoomList(list); }
    else updateMenuLive(list);
  } catch (e) { /* 网络抖动时保留上一次的人数 */ }
}

async function showSecretPanel() {
  const panel = $('secretPanel');
  panel.classList.remove('hidden');
  $('joinBtn').disabled = true;
  $('joinBtn').textContent = '请从菜单中选择房间';
  $('entryHint').textContent = '房间菜单已打开，点击任一行即可填入房间号；人数会实时刷新';
  $('roomList').innerHTML = '<div class="room-empty">正在读取房间列表…</div>';
  stopMenuTimer();
  try {
    const list = await fetchRooms();
    S.menuKey = menuKeyOf(list);
    renderRoomList(list);
    S.menuTimer = setInterval(refreshMenuListeners, 2000);
  } catch (e) {
    $('roomList').innerHTML = '<div class="room-empty">读取房间列表失败，请确认服务已启动。</div>';
  }
}
function onRoomInput() {
  const v = $('roomInput').value.trim();
  // 记住最近输入的房间号（0924 是菜单口令，不算房间号；清空输入则一并清掉）
  if (v && v !== S.secret) {
    try { localStorage.setItem(LAST_ROOM_KEY, v); } catch (e) { /* 隐私模式下忽略 */ }
  } else if (!v) {
    try { localStorage.removeItem(LAST_ROOM_KEY); } catch (e) { /* 隐私模式下忽略 */ }
  }
  if (v === S.secret) { clearRoomNameHint(); showSecretPanel(); return; }
  $('secretPanel').classList.add('hidden');
  stopMenuTimer();
  S.menuKey = '';
  $('joinBtn').disabled = false;
  $('joinBtn').textContent = '进入房间';
  $('entryHint').textContent = '';
  updateRoomNameHint(v);
}

/* ------------------------------------------------------------ 本机记住：最近输入的房间号 / 加入过的房间
   名称、最近输入的房间号、加入过的房间号历史都只存在当前浏览器的 localStorage，
   不上传服务器，也不影响房间里其他人。 */
const LAST_ROOM_KEY = 'chanyuan-last-room';
const HISTORY_KEY = 'chanyuan-room-history';
const HISTORY_MAX = 8;

function fmtShortTime(t) {
  const d = t ? new Date(t) : null;
  if (!d || isNaN(d.getTime())) return '';
  const diff = Date.now() - t;
  if (diff < 60000) return '刚刚';
  if (diff < 3600000) return Math.floor(diff / 60000) + ' 分钟前';
  if (diff < 86400000) return Math.floor(diff / 3600000) + ' 小时前';
  return `${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
}
/** 容错读取：旧数据、非数组、坏 JSON 都不会让页面报错 */
function readHistory() {
  try {
    const v = JSON.parse(localStorage.getItem(HISTORY_KEY) || '[]');
    if (!Array.isArray(v)) return [];
    return v.filter(x => x && /^\d{1,12}$/.test(String(x.code)) && String(x.code) !== S.secret)
      .map(x => ({ code: String(x.code), name: String(x.name || ''), at: Number(x.at) || 0 }))
      .slice(0, HISTORY_MAX);
  } catch (e) { return []; }
}
function writeHistory(list) {
  try { localStorage.setItem(HISTORY_KEY, JSON.stringify(list)); } catch (e) { /* 隐私模式下忽略 */ }
}
/** 真正加入房间成功后才记入历史；同一个房间号只保留最新一条 */
function rememberRoom(code, name) {
  const c = String(code == null ? '' : code).trim();
  if (!/^\d{1,12}$/.test(c) || c === S.secret) return;
  const list = readHistory().filter(x => x.code !== c);
  list.unshift({ code: c, name: String(name || ''), at: Date.now() });
  writeHistory(list.slice(0, HISTORY_MAX));
  renderRoomHistory();
}
/** 房间号被听众修改时，把历史里的旧号改成新号，避免留下失效记录 */
function renameHistoryCode(oldCode, newCode, name) {
  const list = readHistory();
  let changed = false;
  const next = [];
  list.forEach(x => {
    if (x.code === oldCode) {
      changed = true;
      if (/^\d{1,12}$/.test(String(newCode)) && String(newCode) !== S.secret)
        next.push({ code: String(newCode), name: String(name || x.name), at: x.at });
    } else if (x.code !== String(newCode)) next.push(x);
  });
  if (changed) { writeHistory(next.slice(0, HISTORY_MAX)); renderRoomHistory(); }
}
function renderRoomHistory() {
  const panel = $('roomHistoryPanel'), box = $('roomHistoryList');
  const list = readHistory();
  box.innerHTML = '';
  if (!list.length) { panel.classList.add('hidden'); return; }
  panel.classList.remove('hidden');
  list.forEach(item => {
    const row = document.createElement('div');
    row.className = 'history-item';
    const pick = document.createElement('button');
    pick.type = 'button';
    pick.className = 'history-pick';
    pick.title = '填入房间号 ' + item.code;
    pick.innerHTML = `<span class="h-code">${esc(item.code)}</span>` +
      `<span class="h-name">${esc(item.name || '（房间名未知）')}</span>` +
      `<span class="h-time">${esc(fmtShortTime(item.at))}</span>`;
    pick.onclick = () => {
      $('roomInput').value = item.code;
      onRoomInput();
      $('roomInput').focus();
      toast('已填入房间号 ' + item.code);
    };
    const del = document.createElement('button');
    del.type = 'button';
    del.className = 'history-del';
    del.textContent = '×';
    del.title = '从历史记录中移除 ' + item.code;
    del.onclick = () => {
      writeHistory(readHistory().filter(x => x.code !== item.code));
      renderRoomHistory();
    };
    row.append(pick, del);
    box.appendChild(row);
  });
}

/* ------------------------------------------------------------ 主界面：房间号 → 房间名
   输入已存在的房间号时，主界面提示对应的房间名；防抖 + 序号避免旧请求覆盖新输入。 */
function clearRoomNameHint() {
  const el = $('roomNameHint');
  el.classList.add('hidden');
  el.classList.remove('not-found');
  el.innerHTML = '';
}
function updateRoomNameHint(code) {
  clearTimeout(S.roomNameTimer);
  const seq = ++S.roomNameSeq;
  const v = (code || '').trim();
  if (!v || v === S.secret) { clearRoomNameHint(); return; }
  S.roomNameTimer = setTimeout(async () => {
    try {
      const d = await (await fetch('api/room-name?code=' + encodeURIComponent(v))).json();
      if (seq !== S.roomNameSeq) return;   // 输入已经变过，丢弃过期结果
      const el = $('roomNameHint');
      if (d.exists) {
        el.classList.remove('hidden', 'not-found');
        el.innerHTML = `<span class="rn-tag">房间名</span>` +
          `<span class="rn-name">${esc(d.name)}</span>` +
          `<span class="rn-extra">${Number(d.count) || 0} 首 · ${Number(d.listeners) || 0} 人在听</span>`;
      } else if (/^\d{3,12}$/.test(v)) {
        el.classList.remove('hidden');
        el.classList.add('not-found');
        el.innerHTML = `<span class="rn-tag">房间名</span><span class="rn-extra">没有找到这个房间号</span>`;
      } else clearRoomNameHint();
    } catch (e) { /* 网络抖动时保持不提示，不打扰输入 */ }
  }, 220);
}

/* ------------------------------------------------------------ 本地静音 / 音量
   纯前端状态：不发给服务器、不影响房间内其他人、不打断同步播放。
   用 audio.muted 而不是把 volume 归零，因此取消静音时音量条数值不变，直接回到原来的声音。 */
function applyAudioPrefs(notify) {
  audioPool.forEach(e => { e.el.volume = S.volume; e.el.muted = S.muted; });
  $('volumeBar').value = Math.round(S.volume * 100);
  const btn = $('muteBtn');
  btn.classList.toggle('on', S.muted);
  btn.setAttribute('aria-pressed', String(S.muted));
  btn.title = S.muted ? '恢复声音（仅本机）' : '立即静音（仅本机，不影响房间里的其他人）';
  btn.querySelector('use').setAttribute('href', S.muted ? '#i-mute' : '#i-volume');
  $('muteLabel').textContent = S.muted ? '已静音' : '静音';
  $('volumeBar').closest('.volume').classList.toggle('is-muted', S.muted);
  localStorage.setItem('chanyuan-volume', String(Math.round(S.volume * 100)));
  localStorage.setItem('chanyuan-muted', S.muted ? '1' : '0');
  if (notify) toast(S.muted ? '已静音（仅本机）' : '已恢复原来的声音');
}
function toggleMute() { S.muted = !S.muted; applyAudioPrefs(true); }

/* ------------------------------------------------------------ 房间内上传（多首歌曲 / ZIP 压缩包）
   上传令牌是进入房间时服务端下发的，因此只有房间里的听众能传，且只能传到自己所在的房间。
   服务端接收后立即重扫曲库并广播新歌单，房间里的其他人无需刷新即可看到。 */
const UPLOAD_EXT = /\.(mp3|wav|flac|m4a|aac|ogg|oga|opus|webm|wma)$/i;

function doUpload(fileList) {
  if (S.uploading) { toast('正在上传，请稍候'); return; }
  if (!S.uploadToken) { $('uploadHint').textContent = '尚未加入房间，无法上传歌曲'; return; }
  const all = Array.from(fileList || []);
  if (!all.length) return;
  const picked = all.filter(f => UPLOAD_EXT.test(f.name));
  const ignored = all.length - picked.length;
  if (!picked.length) { $('uploadHint').textContent = '所选文件不是支持的音频格式'; return; }

  const fd = new FormData();
  fd.append('token', S.uploadToken);
  fd.append('code', S.code);
  picked.forEach(f => fd.append('files', f, f.name));
  postUpload(fd, `正在上传 ${picked.length} 首歌曲…` +
      (ignored ? `（已忽略 ${ignored} 个非音频文件）` : ''), 'api/upload');
}

function doUploadZip(file) {
  if (S.uploading) { toast('正在上传，请稍候'); return; }
  if (!S.uploadToken) { $('uploadHint').textContent = '尚未加入房间，无法上传歌曲'; return; }
  if (!file) return;
  if (!/\.zip$/i.test(file.name)) { $('uploadHint').textContent = '请选择 .zip 压缩包'; return; }
  if (file.size > S.uploadMaxZipMb * 1024 * 1024) {
    $('uploadHint').textContent = `压缩包超过 ${fmtMb(S.uploadMaxZipMb)} 上限`; return;
  }
  const fd = new FormData();
  fd.append('token', S.uploadToken);
  fd.append('code', S.code);
  fd.append('zip', file, file.name);
  postUpload(fd, `正在上传压缩包「${file.name}」，服务器会自动解压…`, 'api/upload/zip');
}

/** 两种上传共用的 XHR：进度条、逐项结果与提示 */
function postUpload(fd, label, endpoint) {
  S.uploading = true;
  $('uploadPick').disabled = true;
  $('uploadZipPick').disabled = true;
  $('uploadProgress').classList.remove('hidden');
  $('upBarFill').style.width = '0%';
  $('upBarText').textContent = '0%';
  $('uploadHint').textContent = label;

  const finish = (hint, good) => {
    S.uploading = false;
    $('uploadPick').disabled = false;
    $('uploadZipPick').disabled = false;
    $('upBarFill').style.width = good ? '100%' : '0%';
    $('upBarText').textContent = good ? '完成' : '失败';
    $('uploadHint').textContent = hint;
  };
  const xhr = new XMLHttpRequest();
  xhr.open('POST', endpoint);
  xhr.upload.onprogress = e => {
    if (!e.lengthComputable) return;
    const p = Math.round(e.loaded / e.total * 100);
    $('upBarFill').style.width = p + '%';
    $('upBarText').textContent = p + '%';
  };
  xhr.onload = () => {
    let d = {};
    try { d = JSON.parse(xhr.responseText); } catch (e) { /* 非 JSON 响应 */ }
    if (d.error) { finish(d.error, false); toast(d.error); return; }
    const added = (d.added || []).length;
    let skipped = Object.entries(d.skipped || {}).map(([n, why]) => n + '：' + why).join('；');
    if (d.skippedMore) skipped += (skipped ? '；' : '') + `另有 ${d.skippedMore} 项被跳过`;
    const hint = added
        ? `成功上传 ${added} 首，歌单已更新` + (skipped ? '；跳过：' + skipped : '')
        : '没有新歌加入（同名歌曲会被跳过）' + (skipped ? '：' + skipped : '');
    finish(hint, added > 0);
    if (added) toast(`已上传 ${added} 首到「${d.room || ''}」，房间里的所有人都能看到`);
  };
  xhr.onerror = () => { finish('上传失败，请检查网络、文件大小与服务器磁盘空间；大压缩包上传期间请勿关闭页面', false); toast('上传失败'); };
  xhr.send(fd);
}

/* ------------------------------------------------------------ 事件绑定 */
function bind() {
  $('nameInput').value = localStorage.getItem('chanyuan-name') || '';
  $('roomInput').value = localStorage.getItem(LAST_ROOM_KEY) || '';
  renderRoomHistory();
  onRoomInput();   // 回填后立即提示该房间号对应的房间名
  $('clearHistory').addEventListener('click', () => {
    writeHistory([]);
    renderRoomHistory();
    toast('已清空房间历史');
  });
  $('roomInput').addEventListener('input', onRoomInput);
  $('joinBtn').addEventListener('click', () => {
    const name = $('nameInput').value.trim() || '听友';
    const code = $('roomInput').value.trim();
    if (code === S.secret) { toast('请先从房间菜单中选择一个房间'); return; }
    if (!code) { toast('请输入房间号'); return; }
    S.name = name; S.code = code; S.leaving = false;
    localStorage.setItem('chanyuan-name', name);
    $('entryHint').textContent = '正在连接…';
    connect();
  });
  $('nameInput').addEventListener('keydown', e => { if (e.key === 'Enter') $('roomInput').focus(); });
  $('roomInput').addEventListener('keydown', e => { if (e.key === 'Enter' && !$('joinBtn').disabled) $('joinBtn').click(); });

  $('leaveBtn').addEventListener('click', () => {
    S.leaving = true;
    if (S.ws && S.ws.readyState === WebSocket.OPEN) {
      S.ws.send(JSON.stringify({ type: 'leave' }));
    }
    if (S.ws) S.ws.close();
    resetAudioCache();
    S.joined = false; S.state = null; S.currentSongId = null; S.chat = []; S.lastListSig = '';
    S.uploadToken = ''; S.uploading = false;
    $('uploadPanel').classList.add('hidden');
    $('uploadProgress').classList.add('hidden');
    showEntry();
  });

  $('editCodeBtn').addEventListener('click', () => {
    const panel = $('editCodePanel');
    panel.classList.toggle('hidden');
    if (!panel.classList.contains('hidden')) {
      $('newCodeInput').value = S.state ? S.state.code : '';
      $('editCodeHint').textContent = '';
      $('newCodeInput').focus();
    }
  });
  $('closeEditCode').addEventListener('click', () => $('editCodePanel').classList.add('hidden'));
  const submitCode = () => {
    const v = $('newCodeInput').value.trim();
    if (!/^\d{1,12}$/.test(v)) { $('editCodeHint').textContent = '房间号只能是 1~12 位数字'; return; }
    if (v === S.secret) { $('editCodeHint').textContent = '0924 是房间菜单口令，不能用作房间号'; return; }
    sendControl({ action: 'setCode', newCode: v });
    $('editCodeHint').textContent = '提交中…';
  };
  $('confirmEditCode').addEventListener('click', submitCode);
  $('newCodeInput').addEventListener('keydown', e => { if (e.key === 'Enter') submitCode(); });

  document.querySelectorAll('.mobile-tabs button').forEach(b => b.addEventListener('click', () => setTab(b.dataset.tab)));
  document.querySelectorAll('[data-list-tab]').forEach(b => b.addEventListener('click', () => {
    S.listTab = b.dataset.listTab;
    renderSongs();
  }));
  $('uploadBtn').addEventListener('click', () => {
    const p = $('uploadPanel');
    p.classList.toggle('hidden');
    if (p.classList.contains('hidden')) return;
    setTab('list');
    $('uploadRoomName').textContent = S.state ? S.state.name : '当前房间';
    $('uploadPick').title = '单首不超过 ' + fmtMb(S.uploadMaxMb);
    $('uploadZipPick').title = '压缩包不超过 ' + fmtMb(S.uploadMaxZipMb) + '，服务器自动解压提取音频';
    $('uploadHint').textContent = '';
    $('uploadProgress').classList.add('hidden');
  });
  $('closeUpload').addEventListener('click', () => $('uploadPanel').classList.add('hidden'));
  $('uploadPick').addEventListener('click', () => $('uploadFiles').click());
  $('uploadFiles').addEventListener('change', e => {
    if (e.target.files && e.target.files.length) doUpload(e.target.files);
    e.target.value = '';   // 允许再次选择同一批文件
  });
  $('uploadZipPick').addEventListener('click', () => $('uploadZipFile').click());
  $('uploadZipFile').addEventListener('change', e => {
    if (e.target.files && e.target.files.length) doUploadZip(e.target.files[0]);
    e.target.value = '';   // 允许再次选择同一个压缩包
  });

  $('searchInput').addEventListener('input', e => { S.query = e.target.value; renderSongs(); });
  $('clearSearch').addEventListener('click', () => { $('searchInput').value = ''; S.query = ''; renderSongs(); $('searchInput').focus(); });
  $('resetOrderBtn').addEventListener('click', () => sendControl({ action: 'resetOrder' }));

  $('songList').addEventListener('click', e => {
    const btn = e.target.closest('[data-act]');
    if (!btn || btn.disabled) return;
    const row = btn.closest('.song-row');
    if (!row) return;
    const id = row.dataset.id;
    const act = btn.dataset.act;
    if (act === 'playNow') sendControl({ action: 'playNow', songId: id });
    else if (act === 'playNext') sendControl({ action: 'playNext', songId: id });
    else if (act === 'up' || act === 'down') moveInQueue(id, act);
  });
  $('songList').addEventListener('dragstart', e => {
    const row = e.target.closest('.song-row');
    if (!row || S.listTab !== 'queue') return;
    S.draggingId = row.dataset.id;
    row.classList.add('dragging');
    if (e.dataTransfer) e.dataTransfer.effectAllowed = 'move';
  });
  $('songList').addEventListener('dragover', e => {
    if (S.listTab !== 'queue' || !S.draggingId) return;
    e.preventDefault();
    document.querySelectorAll('#songList .dragover').forEach(r => r.classList.remove('dragover'));
    const row = e.target.closest('.song-row');
    if (row) row.classList.add('dragover');
  });
  $('songList').addEventListener('dragend', () => {
    S.draggingId = null;
    document.querySelectorAll('#songList .dragging,#songList .dragover').forEach(r => r.classList.remove('dragging', 'dragover'));
  });
  $('songList').addEventListener('drop', e => {
    e.preventDefault();
    const row = e.target.closest('.song-row');
    if (row && S.draggingId && row.dataset.id !== S.draggingId) dropReorder(S.draggingId, row.dataset.id);
    S.draggingId = null;
  });

  $('playBtn').addEventListener('click', () => sendControl({ action: 'toggle' }));
  $('prevBtn').addEventListener('click', () => sendControl({ action: 'prev' }));
  $('nextBtn').addEventListener('click', () => sendControl({ action: 'next' }));
  $('modeBtn').addEventListener('click', () => {
    const order = ['LOOP', 'SINGLE', 'SHUFFLE'];
    const cur = S.state ? S.state.mode : 'LOOP';
    const next = order[(order.indexOf(cur) + 1) % order.length];
    sendControl({ action: 'mode', mode: next });
    toast('播放模式：' + ({ LOOP: '列表循环', SINGLE: '单曲循环', SHUFFLE: '随机播放' })[next]);
  });
  const savedVol = Number(localStorage.getItem('chanyuan-volume'));
  if (isFinite(savedVol) && savedVol >= 0 && savedVol <= 100) S.volume = savedVol / 100;
  S.muted = localStorage.getItem('chanyuan-muted') === '1';
  applyAudioPrefs(false);
  $('muteBtn').addEventListener('click', toggleMute);
  $('volumeBar').addEventListener('input', e => {
    S.volume = (+e.target.value) / 100;
    if (S.muted) S.muted = false;   // 拖动音量条即视为取消静音，音量以滑块为准
    applyAudioPrefs(false);
  });
  $('seekBar').addEventListener('input', e => {
    S.seeking = true;
    const dur = (S.state && S.state.durationMs) || (isFinite(A.duration) ? A.duration * 1000 : 0);
    $('curTime').textContent = fmtTime((+e.target.value) / 1000 * dur);
  });
  $('seekBar').addEventListener('change', e => {
    const dur = (S.state && S.state.durationMs) || (isFinite(A.duration) ? A.duration * 1000 : 0);
    sendControl({ action: 'seek', positionMs: Math.round((+e.target.value) / 1000 * dur) });
    S.seeking = false;
  });

  $('sendBtn').addEventListener('click', sendChat);
  $('chatInput').addEventListener('keydown', e => {
    if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); sendChat(); }
  });
  $('chatInput').addEventListener('input', e => {
    e.target.style.height = 'auto';
    e.target.style.height = Math.min(e.target.scrollHeight, 110) + 'px';
  });
  document.addEventListener('keydown', e => {
    if (!S.joined || e.ctrlKey || e.metaKey || e.altKey) return;
    const tag = document.activeElement.tagName;
    if (tag === 'TEXTAREA' || tag === 'INPUT') return;
    if (e.key === '/') { e.preventDefault(); setTab('list'); $('searchInput').focus(); }
    else if (e.key === 'm' || e.key === 'M') { e.preventDefault(); toggleMute(); }
  });

  audioPool.forEach(wireAudio);

  setInterval(align, 1500);
  setInterval(ping, 20000);
}

/* ------------------------------------------------------------ 启动 */
async function init() {
  try {
    const r = await fetch('api/health');
    const d = await r.json();
    if (d.secretCode) S.secret = String(d.secretCode);
    if (d.uploadMaxFileMb) S.uploadMaxMb = Number(d.uploadMaxFileMb);
    if (d.uploadMaxZipMb) S.uploadMaxZipMb = Number(d.uploadMaxZipMb);
  } catch (e) { /* 使用默认口令 */ }
  bind();
}
init();

})();
