(() => {
'use strict';

const $ = id => document.getElementById(id);
const A = $('audio');
const pad = n => String(n).padStart(2, '0');
const esc = s => String(s == null ? '' : s).replace(/[&<>"']/g,
    c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

const S = {
  ws: null, joined: false, leaving: false,
  name: '', code: '', you: '', secret: '0924',
  songs: [], byId: {}, state: null, chat: [],
  offset: 0, pingSamples: [], stateServerTime: 0, currentSongId: null,
  listTab: 'songs', query: '', tab: 'player', lastQueueKey: '',
  draggingId: null, seeking: false, gestureBound: false,
  lastChatSong: null, unread: 0,
  volume: 0.8, muted: false   // 本地音量与静音，只影响当前浏览器
};

/* ------------------------------------------------------------ 工具 */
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
      S.songs = m.songs || [];
      S.byId = {};
      S.songs.forEach(s => S.byId[s.id] = s);
      S.chat = m.chat || [];
      S.currentSongId = null;
      A.removeAttribute('src');
      showRoom();
      applyState(m.state, m.serverTime);
      renderChatAll();
      renderSongs();
      $('entryHint').textContent = '';
      toast('已加入「' + m.state.name + '」');
      break;
    }
    case 'state': applyState(m.state, m.serverTime); break;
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

function applyState(st, serverTime) {
  if (!st) return;
  const queueChanged = st.queue && st.queue.join(',') !== S.lastQueueKey;
  S.state = st;
  S.code = st.code;   // 房间号可能被听众修改，重连时要用最新的号
  S.stateServerTime = serverTime || Date.now();
  const target = expectedPosition();

  if (st.currentSongId !== S.currentSongId) {
    S.currentSongId = st.currentSongId;
    if (st.currentSongId && S.byId[st.currentSongId]) {
      A.src = 'api/audio/' + st.currentSongId;
      A.load();
    } else {
      A.removeAttribute('src');
      A.load();
    }
  }
  updatePlayerUI(st, target);
  setCurrentTime(target);
  if (st.playing) tryPlay(); else { A.pause(); A.playbackRate = 1; }
  renderUsers(st.users);
  if (queueChanged || !S.lastQueueKey) { S.lastQueueKey = (st.queue || []).join(','); renderSongs(); }
  else updateSongHighlights();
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
function renderSongs() {
  const box = $('songList');
  box.innerHTML = '';
  const q = S.query.trim().toLowerCase();
  const ids = S.listTab === 'queue'
      ? ((S.state && S.state.queue) || S.songs.map(s => s.id))
      : S.songs.map(s => s.id);
  const list = ids.map(id => S.byId[id]).filter(Boolean)
      .filter(s => !q || (s.title + ' ' + s.artist).toLowerCase().includes(q));
  $('listCount').textContent = list.length + ' 首';
  $('queueTools').classList.toggle('hidden', S.listTab !== 'queue');
  document.querySelectorAll('[data-list-tab]').forEach(b => b.classList.toggle('active', b.dataset.listTab === S.listTab));
  if (!list.length) {
    box.innerHTML = '<div class="empty-tip">' + (q ? '没有找到匹配的歌曲<br>试试别的关键词' :
        '这个房间的歌单还是空的<br>把音乐放进对应的文件夹后调用 /api/rescan') + '</div>';
    return;
  }
  list.forEach((s, i) => box.appendChild(songRow(s, i)));
}

function songRow(s, i) {
  const st = S.state;
  const cur = st && st.currentSongId === s.id;
  const nextTag = st && st.nextSongId === s.id;
  const row = document.createElement('div');
  row.className = 'song-row' + (cur ? ' current' : '');
  row.dataset.id = s.id;
  row.innerHTML =
    `<div class="song-idx">${cur ? '♪' : (i + 1)}</div>` +
    `<div class="song-main"><div class="song-title">${esc(s.title)}</div>` +
    `<div class="song-sub">${esc(s.artist)}${nextTag ? ' · <b style="color:var(--gold)">下一首</b>' : ''}</div></div>` +
    `<div class="song-dur">${fmtTime(s.durationMs)}</div>` +
    `<div class="song-ops">` +
      (S.listTab === 'queue' ? `<button class="move-btn" data-act="up" title="上移">↑</button><button class="move-btn" data-act="down" title="下移">↓</button>` : '') +
      `<button class="mini-btn" data-act="playNow" title="立即顶替当前播放">顶替</button>` +
      `<button class="mini-btn ${nextTag ? 'next-tag' : ''}" data-act="playNext" ${cur ? 'disabled' : ''} title="设为下一首播放">下一首</button>` +
    `</div>`;
  if (S.listTab === 'queue') row.draggable = true;
  return row;
}

function updateSongHighlights() {
  const st = S.state;
  if (!st) return;
  document.querySelectorAll('#songList .song-row').forEach((row, i) => {
    const id = row.dataset.id;
    row.classList.toggle('current', id === st.currentSongId);
    const idx = row.querySelector('.song-idx');
    if (idx) idx.textContent = id === st.currentSongId ? '♪' : (i + 1);
    const nextBtn = row.querySelector('[data-act="playNext"]');
    if (nextBtn) {
      nextBtn.disabled = id === st.currentSongId;
      nextBtn.classList.toggle('next-tag', id === st.nextSongId);
    }
  });
}

function moveInQueue(id, dir) {
  const q = ((S.state && S.state.queue) || []).slice();
  const i = q.indexOf(id);
  const j = dir === 'up' ? i - 1 : i + 1;
  if (i < 0 || j < 0 || j >= q.length) return;
  [q[i], q[j]] = [q[j], q[i]];
  sendControl({ action: 'reorder', queue: q });
}
function dropReorder(fromId, toId) {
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
}

/* ------------------------------------------------------------ 主界面 / 0924 菜单 */
async function showSecretPanel() {
  const panel = $('secretPanel');
  panel.classList.remove('hidden');
  $('joinBtn').disabled = true;
  $('joinBtn').textContent = '请从菜单中选择房间';
  $('entryHint').textContent = '房间菜单已打开，点击任一行即可填入房间号';
  $('roomList').innerHTML = '<div class="room-empty">正在读取房间列表…</div>';
  try {
    const r = await fetch('api/rooms?key=' + encodeURIComponent(S.secret));
    const d = await r.json();
    const list = $('roomList');
    list.innerHTML = '';
    if (!d.rooms || !d.rooms.length) {
      list.innerHTML = '<div class="room-empty">曲库里还没有房间，请先在 music 目录下建文件夹并放入音乐。</div>';
      return;
    }
    d.rooms.forEach(room => {
      const b = document.createElement('button');
      b.className = 'room-item';
      b.innerHTML = `<span class="r-code">${esc(room.code)}</span><span class="r-name">${esc(room.name)}</span><span class="r-count">${room.count} 首</span>`;
      b.onclick = () => { $('roomInput').value = room.code; onRoomInput(); toast('已选择房间「' + room.name + '」'); };
      list.appendChild(b);
    });
  } catch (e) {
    $('roomList').innerHTML = '<div class="room-empty">读取房间列表失败，请确认服务已启动。</div>';
  }
}
function onRoomInput() {
  const v = $('roomInput').value.trim();
  if (v === S.secret) { showSecretPanel(); return; }
  $('secretPanel').classList.add('hidden');
  $('joinBtn').disabled = false;
  $('joinBtn').textContent = '进入房间';
  $('entryHint').textContent = '';
}

/* ------------------------------------------------------------ 本地静音 / 音量
   纯前端状态：不发给服务器、不影响房间内其他人、不打断同步播放。
   用 audio.muted 而不是把 volume 归零，因此取消静音时音量条数值不变，直接回到原来的声音。 */
function applyAudioPrefs(notify) {
  A.volume = S.volume;
  A.muted = S.muted;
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

/* ------------------------------------------------------------ 事件绑定 */
function bind() {
  $('nameInput').value = localStorage.getItem('chanyuan-name') || '';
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
    if (S.ws) S.ws.close();
    A.pause(); A.removeAttribute('src'); A.load();
    S.joined = false; S.state = null; S.currentSongId = null; S.chat = []; S.lastQueueKey = '';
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

  A.addEventListener('loadedmetadata', () => {
    const d = Math.round(A.duration * 1000);
    if (isFinite(d) && d > 0 && S.currentSongId) send({ type: 'reportDuration', songId: S.currentSongId, durationMs: d });
    setCurrentTime(expectedPosition());
  });
  A.addEventListener('ended', () => { if (S.currentSongId) send({ type: 'trackEnded', songId: S.currentSongId }); });
  A.addEventListener('error', () => {
    if (A.getAttribute('src')) $('syncHint').textContent = '音频加载失败，请确认服务器上存在该文件';
  });

  setInterval(align, 1500);
  setInterval(ping, 20000);
}

/* ------------------------------------------------------------ 启动 */
async function init() {
  try {
    const r = await fetch('api/health');
    const d = await r.json();
    if (d.secretCode) S.secret = String(d.secretCode);
  } catch (e) { /* 使用默认口令 */ }
  bind();
}
init();

})();
