import {setupNotifications} from './notifications.js?v=20261128c';
import {setupRelationLists} from './relation-lists.js';
import {setupFollows} from './follow.js?v=20261128';
import {setupVideoLikes} from './video-likes.js';
import {setupProfiles} from './profile.js?v=20261128c';
import {setupSubmission} from './submission.js?v=20261128e';
import {setupPlayReporting} from './play-reporting.js';
import {setupRankings} from './ranking.js?v=20261128c';
const $ = id => document.getElementById(id);
const api = '/api/v1';
async function request(path, options = {}, expectedStatus) {
  const res = await fetch(api + path, {credentials: 'same-origin', signal: AbortSignal.timeout(20000), ...options});
  if (res.ok && expectedStatus && res.status !== expectedStatus) throw new Error('请求结果未确认，请重试');
  if (res.status === 204 || (expectedStatus === 202 && res.status === 202)) return;
  const body = await res.json().catch(() => ({}));
  if (!res.ok) throw Object.assign(new Error(body.message || '请求失败，请稍后重试'), {status: res.status, code: body.code});
  return body.data;
}
const postOptions = (value, token) => ({
  method: 'POST', headers: {'Content-Type':'application/json', 'X-CSRF-Token':token}, body: JSON.stringify(value)
});
const deletedVideos = new Set();
const rankings = setupRankings(request, id => deletedVideos.has(id));
const videos = [], drafts = new Map(), sending = new Set(), notices = new Map();
let index = -1, feedNext = null, loadingFeed = false, sort = 'hot', view, user, csrf, authRevision = 0;
let screen = '', routeVersion = 0, workVideo = null, mineAfterLogin = false, feedResume = null;
const active = () => screen === 'work' ? workVideo : screen === 'feed' ? videos[index] : null;
const player = $('video');
let playCsrfRequest;
const playReporting = setupPlayReporting({
  player, request, authVersion:() => authRevision,
  invalidateToken:() => { csrf = null; },
  token:async () => {
    if (csrf) return csrf;
    if (!playCsrfRequest) {
      const version = authRevision;
      playCsrfRequest = request('/auth/csrf').then(data => {
        if (version === authRevision) csrf = data.csrfToken;
        return data.csrfToken;
      }).finally(() => { playCsrfRequest = null; });
    }
    return playCsrfRequest;
  }
});
const pathFor = id => '/videos/' + encodeURIComponent(id) + '/comments';
const formatCount = n => n >= 10000 ? (n / 10000).toFixed(1).replace(/\.0$/, '') + '万' : String(n ?? '');
let retryAction;
function message(text, retry = null) {
  $('feed-status').textContent = text;
  retryAction = retry;
  $('media-retry').hidden = !retry;
}
function nav() {
  $('prev').disabled = screen !== 'feed' || index <= 0 || loadingFeed;
  $('next').disabled = screen !== 'feed' || loadingFeed || (index + 1 >= videos.length && !feedNext);
  $('toggle').disabled = !active();
  if (!active()) $('quality').hidden = true;
  $('position').textContent = screen === 'feed' && active() ? '第 ' + (index + 1) + ' 条' : '';
}
function counts() {
  const n = active()?.commentCount;
  $('count').textContent = $('panel-count').textContent = n == null ? '' : formatCount(n);
}
async function move(direction) {
  if (screen !== 'feed' || loadingFeed) return;
  let target = index + direction;
  if (target < 0) return;
  if (target >= videos.length) {
    if (videos.length && !feedNext) return;
    loadingFeed = true; nav();
    const start = feedNext;
    try {
      const data = await feedPage(start);
      for (const item of data.items) {
        if (!deletedVideos.has(item.id) && !videos.some(v => v.id === item.id)) videos.push({...item, start});
      }
      feedNext = data.hasMore ? data.next : null;
      if (screen !== 'feed') return;
      if (!videos.length) { message('还没有可播放的视频', () => move(1)); return; }
      if (target >= videos.length) { message(feedNext ? '请继续切换以加载下一页' : '已经是最后一条'); return; }
    } catch (err) { if (screen === 'feed') message(err.message, () => move(direction)); return; }
    finally { loadingFeed = false; nav(); }
  }
  playReporting.stop();
  player.pause();
  player.removeAttribute('src'); player.load();
  index = target;
  showVideo(active());
}
function forgetVideo(id) {
  deletedVideos.add(id);
  const wasPlaying = active()?.id === id;
  const position = videos.findIndex(video => video.id === id);
  if (position >= 0) {
    videos.splice(position,1);
    if (position < index || index >= videos.length) index--;
  }
  if (feedResume?.id === id) feedResume = null;
  if (workVideo?.id === id) workVideo = null;
  panels.delete(id); drafts.delete(id); notices.delete(id);
  if (!wasPlaying && (screen === 'feed' || screen === 'work')) return;
  if (!wasPlaying && videos.length) return;
  if (!$('panel').hidden) openPanel(false);
  ++playRevision;
  playReporting.stop();
  player.pause(); player.removeAttribute('src'); player.load();
  $('author').hidden = true; $('author-name').textContent = ''; $('caption').textContent = '';
  nav(); counts(); syncVideoLikes();
  if (screen === 'feed') {
    if (active()) showVideo(active()); else move(1);
  } else if (screen === 'work') message('作品已删除');
}
// 封面背景：先下好再换，换视频时不会黑一下；
// 上一次的背景继续留着，直到新封面可用（弱网下很重要）。
let backdropToken = 0;
const backdropReady = new Set();
function setBackdrop(coverUrl) {
  const el = $('stage-bg'), token = ++backdropToken;
  if (!coverUrl) return;
  const apply = () => {
    if (token !== backdropToken) return;
    el.style.backgroundImage = 'url("' + coverUrl + '")';
    el.classList.add('on');
  };
  if (backdropReady.has(coverUrl)) { apply(); return; }
  const image = new Image();
  image.onload = () => { backdropReady.add(coverUrl); apply(); };
  image.src = coverUrl;
}

function showVideo(v, resume = null) {
  playReporting.start(v.id);
  // 背景取封面做模糊：两侧不再是死黑，也避免纯色割裂。
  setBackdrop(v.coverUrl);
  $('author').hidden = false; $('author').href = '#user/' + v.author.id;
  const badge = document.createElement('span'); badge.className = 'avatar';
  badge.textContent = Array.from(v.author.nickname)[0] || '·';
  if (v.author.avatarUrl && v.author.avatarUrl !== '/images/default-avatar.png') {
    const image = new Image(); image.alt = ''; image.className = 'avatar';
    image.onload = () => badge.replaceChildren(image); image.src = v.author.avatarUrl;
  }
  $('author').replaceChildren(badge);
  $('author-name').textContent = '@' + v.author.nickname;
  $('author-name').href = '#user/' + v.author.id;
  $('caption').textContent = v.caption;
  nav(); counts(); message(''); syncVideoLikes();
  qualityButton(v);
  const src = selectedSource(v);
  if (resume && player.src === src.url && player.readyState >= 1 && !player.error && Date.parse(src.expiresAt) > Date.now()) {
    if (Math.abs(player.currentTime - resume.time) > 0.25) player.currentTime = Math.min(resume.time,player.duration || resume.time);
    if (resume.playing) player.play().catch(() => {});
  } else playVideo(v,false,resume);
  if (!$('panel').hidden) resetComments();
}
function feedPage(start) {
  const q = new URLSearchParams(start || {});
  return request('/videos/feed' + (q.size ? '?' + q : ''));
}
let playRevision = 0;
function selectedSource(v) {
  return v.economy && !v.original ? v.economy : {url:v.playbackUrl, expiresAt:v.playbackExpiresAt};
}
function qualityButton(v) {
  const button = $('quality');
  button.hidden = false;
  // 只显示当前画质，点击即切换。
  button.textContent = v.original || !v.economy ? '原画' : '省流';
  if (!v.economy) {
    // 没有省流版本（例如源片本身就是 480p），当前只能是原画。
    button.title = '这条视频没有省流版本';
    button.disabled = true;
    return;
  }
  button.title = '点击切换画质';
  button.disabled = false;
}
async function playVideo(v, refresh = false, resume = null) {
  const rev = ++playRevision;
  $('quality').disabled = true;
  try {
    if (refresh || Date.parse(selectedSource(v).expiresAt) <= Date.now()) {
      const fresh = await request('/videos/' + v.id + '/playback');
      if (rev !== playRevision) return;
      v.playbackUrl = fresh.url; v.playbackExpiresAt = fresh.expiresAt;
      v.economy = fresh.economy;
    } else if (v.economy === undefined) {
      // 推荐页已有原画地址。只为实际打开的视频查询省流版。
      try {
        const economy = await request('/videos/' + v.id + '/playback?economy', {signal:AbortSignal.timeout(1500)});
        if (rev !== playRevision) return;
        v.economy = economy ?? null;
      } catch (err) {
        if (rev !== playRevision) return;
        if (err.status === 404 || err.status === 403) throw err;
        // 省流地址暂不可用时，本次沿用列表中的原画地址。
      }
    }
    const src = selectedSource(v);
    player.src = src.url;
    qualityButton(v);
    if (resume) {
      $('quality').disabled = true;
      // 分片 MP4 的 mvhd 可能是 0，loadedmetadata 时 duration 只有几十毫秒。
      // 这时不能拿它去 clamp，否则进度会被重置到开头（表现为"切画质就卡住"）。
      let waited = 0;
      const seekWhenReady = () => {
        if (rev !== playRevision) return;
        const known = Number.isFinite(player.duration) && player.duration > 0.5;
        if (!known && waited < 8000) {
          // 老的分片 MP4 要下够数据才知道时长，这段时间不要乱 seek。
          waited += 120;
          message('正在切换画质…');
          setTimeout(seekWhenReady, 120);
          return;
        }
        const target = known ? Math.min(resume.time, player.duration - 0.05) : 0;
        if (Math.abs(player.currentTime - target) > 0.25) player.currentTime = Math.max(0, target);
        qualityButton(v);
        message('');
        if (resume.playing) player.play().catch(() => {});
      };
      player.addEventListener('loadedmetadata', seekWhenReady, {once:true});
      message('正在切换画质…');
    } else player.play().catch(() => {});
  } catch (err) {
    if (rev === playRevision) message(err.message, () => playVideo(v,true,resume));
  }
}
$('quality').onclick = () => {
  const v = active();
  if (!v?.economy) return;
  const resume = {time:player.currentTime,playing:!player.paused};
  v.original = !v.original;
  playVideo(v,false,resume);
};
player.addEventListener('error', () => message('视频暂时无法播放', () => active() && playVideo(active(), true)));
player.addEventListener('loadeddata', () => message(''));
$('media-retry').onclick = () => { const retry = retryAction; message(''); retry?.(); };
let wheelAt = 0;
document.querySelector('.stage').addEventListener('wheel', event => {
  if (screen !== 'feed' || Math.abs(event.deltaY) < 24) return;
  event.preventDefault();
  if (Date.now() - wheelAt < 650) return;
  wheelAt = Date.now(); move(event.deltaY > 0 ? 1 : -1);
}, {passive:false});
$('prev').onclick = () => move(-1);
$('next').onclick = () => move(1);
document.addEventListener('keydown', event => {
  if (screen !== 'feed' || $('login').open || event.target.closest('#panel,input,textarea,button,video')) return;
  if (event.key === 'ArrowDown') { event.preventDefault(); move(1); }
  else if (event.key === 'ArrowUp') { event.preventDefault(); move(-1); }
  else if (event.key === 'l' || event.key === 'L') { event.preventDefault(); $('video-like').click(); }
  else if (event.key === 'c' || event.key === 'C') { event.preventDefault(); $('toggle').click(); }
  else if (event.key === 'f' || event.key === 'F') { event.preventDefault(); $('video-follow').click(); }
  else if (event.key === ' ') { event.preventDefault(); player.paused ? player.play().catch(() => {}) : player.pause(); }
});

// 只在当前页面记住最近 6 个视频。点赞状态由同一视频的两种排序共用。
const panels = new Map(), replyTargets = new Map();
const refreshingCounts = new Set();
function panelFor(id) {
  const panel = panels.get(id) || {id, sorts:new Map(), states:new Map(), threads:new Map(), removed:new Set(), deleteVersion:0};
  panels.delete(id); panels.set(id, panel);
  if (panels.size > 6) panels.delete(panels.keys().next().value);
  return panel;
}
const scrollBox = $('panel').querySelector('.scroll');
function openPanel(open) {
  if (view) view.scroll = scrollBox.scrollTop;
  $('panel').hidden = !open;
  $('toggle').setAttribute('aria-expanded', String(open));
  if (open) resetComments();
  else view = null;
}
$('toggle').onclick = () => openPanel($('panel').hidden);
$('close').onclick = () => openPanel(false);
for (const b of document.querySelectorAll('[data-sort]')) b.onclick = () => {
  if (sort !== b.dataset.sort) { sort = b.dataset.sort; resetComments(); }
};
$('refresh').onclick = () => resetComments(true);
function resetComments(refresh = false) {
  const v = active();
  if (!v) return;
  if (view) view.scroll = scrollBox.scrollTop;
  if (refresh && busyWriting(v.id)) return;
  const panel = panelFor(v.id);
  if (refresh) {
    const opened = [...panel.threads.values()].filter(t => t.open).map(t => t.root);
    panel.threads.clear();
    for (const root of opened) threadFor(panel,root).open = true;
    for (const [id, state] of panel.states) if (!state.writing) panel.states.delete(id);
  }
  if (refresh || !panel.sorts.has(sort)) {
    panel.sorts.set(sort, {id:v.id, panel, sort, rows:new Map(), cursor:null, busy:false, loaded:false,
      error:null, retry:false, pinned:null, scroll:0, needsCount:refresh});
  }
  view = panel.sorts.get(sort);
  view.video = v;
  for (const b of document.querySelectorAll('[data-sort]')) b.setAttribute('aria-pressed', String(sort === b.dataset.sort));
  $('content').value = drafts.get(v.id) || '';
  renderPanel(view); composer(); scrollBox.scrollTop = view.scroll;
  if (!view.loaded && !view.error) readPage(view);
  else syncLikes(view);
}
function renderPanel(target) {
  if (target !== view) return;
  renderRows();
  $('list-status').textContent = target.busy ? '加载中…' : target.error || (target.rows.size || target.pinned ? '' : '还没有评论，来说第一句吧。');
  $('more').textContent = target.retry ? '重试' : '加载更多';
  $('more').hidden = target.busy || !(target.retry || target.cursor);
}
$('more').onclick = () => { if (view) readPage(view); };
async function readPage(target) {
  if (target.busy || (target.needsCount && busyWriting(target.id))) return;
  target.busy = true; target.error = null; target.retry = false; renderPanel(target);
  const q = new URLSearchParams({sort:target.sort});
  if (target.cursor) q.set('cursor', target.cursor);
  const version = target.panel.deleteVersion;
  const withCount = target.needsCount && !target.cursor;
  if (withCount) {
    q.set('includeCommentCount', 'true'); refreshingCounts.add(target.id); composer();
  }
  try {
    const data = await request(pathFor(target.id) + '?' + q);
    if (target.panel.sorts.get(target.sort) !== target) return;
    if (withCount) {
      const video = target.video;
      video.commentCount = data.commentCount;
      if (active() === video) counts();
      target.needsCount = false;
    }
    for (const row of data.items) {
      if (target.panel.removed.has(row.id)) continue;
      const known = target.rows.get(row.id);
      if (known && version !== target.panel.deleteVersion) row.replyCount = known.replyCount;
      target.rows.set(row.id,row);
    }
    if (target.pinned && target.rows.has(target.pinned.id)) target.pinned = null;
    target.cursor = data.nextCursor; target.loaded = true;
    if (view === target) {
      syncLikes(target);
      for (const id of target.rows.keys()) {
        const thread = target.panel.threads.get(id);
        if (thread?.open && !thread.loaded && !thread.error) loadReplies(thread);
      }
    }
  } catch (err) {
    target.error = err.code === 'INVALID_CURSOR' ? '列表已变化，请点刷新重新加载' : err.message;
    target.retry = err.status !== 404 && err.code !== 'INVALID_CURSOR';
    if (err.status === 404 && target.panel.sorts.get(target.sort) === target) {
      target.panel.sorts.clear(); target.rows.clear(); target.pinned = null; target.cursor = null;
    }
  } finally {
    if (withCount) refreshingCounts.delete(target.id);
    target.busy = false; renderPanel(target); composer();
  }
}
async function syncLikes(target) {
  if (!user) return;
  const states = target.panel.states, revision = authRevision;
  const visible = new Set(target.rows.keys());
  if (target.pinned) visible.add(target.pinned.id);
  for (const id of [...visible]) {
    const thread = target.panel.threads.get(id);
    if (thread?.open) for (const key of [...thread.rows.keys(), ...thread.own.keys()]) visible.add(key);
  }
  const ids = [...visible].filter(id => !states.has(id));
  // 翻页时只查新出现的 ID；切换身份时可能要补查多页。
  for (let i = 0; i < ids.length; i += 50) {
    const batch = ids.slice(i,i+50).filter(id => !states.has(id));
    if (!batch.length || revision !== authRevision) continue;
    const marker = {};
    batch.forEach(id => states.set(id, marker));
    try {
      const data = await request('/comments/viewer-states?' + new URLSearchParams({commentIds:batch.join(',')}));
      if (revision !== authRevision) return;
      const result = new Map(data.items.map(item => [item.commentId,item.liked]));
      for (const id of batch) if (states.get(id) === marker) states.set(id, {liked:result.get(id), absent:!result.has(id)});
    } catch (err) {
      if (revision !== authRevision) return;
      if (err.status === 401) { setUser(null); csrf = null; return; }
      for (const id of batch) if (states.get(id) === marker) states.set(id, {error:true});
    }
    if (view?.panel === target.panel) renderRows();
  }
}
function likeButton(c) {
  const button = document.createElement('button'), state = view.panel.states.get(c.id);
  const liked = state?.liked === true;
  button.className = 'comment-like'; button.dataset.commentLike = c.id;
  button.textContent = (liked ? '♥ ' : '♡ ') + (state?.count ?? c.likeCount);
  button.setAttribute('aria-label',state?.error ? '重试读取点赞状态' : liked ? '取消评论点赞' : '点赞评论');
  if (!user || typeof state?.liked === 'boolean') button.setAttribute('aria-pressed', String(liked));
  button.disabled = !!user && (state?.writing || state?.absent || (!state?.error && typeof state?.liked !== 'boolean'));
  button.onclick = () => changeLike(view, c);
  return button;
}
async function changeLike(target, c) {
  if (!user) { showLogin(); return; }
  const panel = target.panel, states = panel.states, previous = states.get(c.id), revision = authRevision;
  if (previous?.error) { states.delete(c.id); syncLikes(target); return; }
  if (previous?.writing || typeof previous?.liked !== 'boolean') return;
  const liked = !previous.liked;
  const change = {liked, count:Math.max(0,(previous.count ?? c.likeCount) + (liked ? 1 : -1)), writing:true};
  states.set(c.id, change); renderRows();
  let submitted = false;
  try {
    csrf ??= (await request('/auth/csrf')).csrfToken;
    submitted = true;
    await request('/comments/' + encodeURIComponent(c.id) + '/like', {
      method:liked ? 'PUT' : 'DELETE', headers:{'X-CSRF-Token':csrf}
    });
    change.writing = false;
    for (const cached of panel.sorts.values()) {
      const row = cached.rows.get(c.id);
      if (row) row.likeCount = change.count;
    }
    for (const thread of panel.threads.values()) {
      const row = thread.rows.get(c.id) || thread.own.get(c.id);
      if (row) row.likeCount = change.count;
    }
  } catch (err) {
    if (revision !== authRevision) return;
    if (err.status === 401) { csrf = null; setUser(null); }
    else if (err.code === 'CSRF_INVALID') csrf = null;
    const uncertain = submitted && (!err.status || err.status >= 500);
    if (states.get(c.id) === change) states.set(c.id, uncertain ? {error:true} : previous);
    notices.set(target.id, uncertain ? '点赞结果未确认，请刷新评论查看。' : err.message);
  } finally {
    if (view?.panel === panel) { renderRows(); composer(); }
  }
}
// 回复串以一级评论 ID 为键；切换最热/最新、收起再展开都复用它。
function threadFor(panel, root) {
  if (!panel.threads.has(root)) panel.threads.set(root, {
    root, panel, open:false, loaded:false, busy:false, cursor:null, error:'', rows:new Map(), own:new Map()
  });
  return panel.threads.get(root);
}
async function loadReplies(thread) {
  if (thread.busy) return;
  thread.busy = true; thread.error = '';
  if (view?.panel === thread.panel) renderRows();
  const query = thread.cursor ? '?' + new URLSearchParams({cursor:thread.cursor}) : '';
  try {
    const page = await request('/comments/' + thread.root + '/replies' + query);
    if (thread.panel.threads.get(thread.root) !== thread) return;
    for (const row of page.items) {
      if (thread.panel.removed.has(row.id)) continue;
      hideRemovedTarget(thread.panel,row);
      thread.rows.set(row.id,row); thread.own.delete(row.id);
    }
    thread.cursor = page.nextCursor; thread.loaded = true;
    if (view?.panel === thread.panel) syncLikes(view);
  } catch (err) {
    thread.error = err.message || '回复加载失败，请重试';
  } finally {
    thread.busy = false;
    if (view?.panel === thread.panel) renderRows();
  }
}
function action(text, fn) {
  const b = document.createElement('button'); b.type = 'button'; b.textContent = text; b.onclick = fn;
  return b;
}
function selectReply(root, c) {
  const id = active().id;
  if (sending.has(id)) return;
  replyTargets.set(id,{root, id:c.id, nickname:c.author.nickname});
  notices.delete(id); composer(); $('content').focus();
}
function threadNode(root) {
  const box = document.createElement('section'); box.className = 'thread';
  const thread = view.panel.threads.get(root.id);
  if (!root.replyCount && !thread) return box;
  const toggle = action(thread?.open ? '收起回复' : '展开 ' + root.replyCount + ' 条回复', () => {
    const t = threadFor(view.panel,root.id); t.open = !t.open;
    if (t.open && !t.loaded && !t.busy) loadReplies(t);
    else { renderRows(); if (t.open) syncLikes(view); }
  });
  toggle.setAttribute('aria-expanded',String(!!thread?.open)); box.append(toggle);
  if (!thread?.open) return box;
  const list = document.createElement('ul');
  for (const row of thread.rows.values()) list.append(commentNode(row,root.id));
  box.append(list);
  if (thread.own.size) {
    const label = document.createElement('small'); label.textContent = '刚刚回复'; box.append(label);
    const mine = document.createElement('ul');
    for (const row of thread.own.values()) mine.append(commentNode(row,root.id));
    box.append(mine);
  }
  if (thread.busy || thread.error) {
    const status = document.createElement('small');
    status.setAttribute('role', thread.error ? 'alert' : 'status');
    status.textContent = thread.error || '加载中…'; box.append(status);
  }
  if (!thread.busy && (!thread.loaded || thread.cursor || thread.error)) {
    box.append(action(thread.error ? '重试加载回复' : thread.loaded ? '再看 10 条' : '查看前 10 条', () => loadReplies(thread)));
  }
  return box;
}
const deletions = new Set();
function busyWriting(id) {
  return sending.has(id) || deletions.has(id) || refreshingCounts.has(id);
}
function hideRemovedTarget(panel, row) {
  if (panel.removed.has(row.replyToCommentId)) {
    delete row.replyToNickname; delete row.replyToCommentId;
  }
}
function removeFromPanel(panel, item, rootId) {
  if (panel.removed.has(item.id)) return;
  panel.removed.add(item.id); panel.deleteVersion++;
  for (const cached of panel.sorts.values()) {
    if (rootId === null) {
      cached.rows.delete(item.id);
      if (cached.pinned?.id === item.id) cached.pinned = null;
    } else {
      const parent = cached.rows.get(rootId) || (cached.pinned?.id === rootId ? cached.pinned : null);
      if (parent) parent.replyCount = Math.max(0, parent.replyCount - 1);
    }
  }
  if (rootId === null) {
    panel.threads.delete(item.id);
  } else {
    const thread = panel.threads.get(rootId);
    if (thread) {
      thread.rows.delete(item.id); thread.own.delete(item.id);
      for (const row of thread.rows.values()) hideRemovedTarget(panel, row);
      for (const row of thread.own.values()) hideRemovedTarget(panel, row);
    }
  }
  panel.states.delete(item.id);
}
async function deleteComment(item, rootId) {
  const video = active(), panel = view?.panel;
  if (!video || !panel || user?.id !== item.author.id || busyWriting(video.id)) return;
  const prompt = rootId === null ? '删除这条评论？它和下面的所有回复都会被移除。' : '删除这条回复？其他人的回复会保留。';
  if (!window.confirm(prompt)) return;
  const displayed = rootId === null ? 1 + item.replyCount : 1;
  deletions.add(video.id); notices.delete(video.id); renderRows(); composer();
  let submitted = false;
  try {
    csrf ??= (await request('/auth/csrf')).csrfToken;
    submitted = true;
    await request('/comments/' + encodeURIComponent(item.id), {method:'DELETE',headers:{'X-CSRF-Token':csrf}});
    removeFromPanel(panel,item,rootId);
    const currentPanel = panels.get(video.id);
    if (currentPanel && currentPanel !== panel) removeFromPanel(currentPanel,item,rootId);
    video.commentCount = Math.max(0,video.commentCount - displayed);
    const target = replyTargets.get(video.id);
    if (target && (target.id === item.id || target.root === item.id)) {
      target.removed = true;
      notices.set(video.id,'回复目标已删除，可选择其他评论或取消回复。');
    }
  } catch (err) {
    if (err.status === 401) { csrf = null; setUser(null); }
    if (err.code === 'CSRF_INVALID') csrf = null;
    notices.set(video.id, submitted && (!err.status || err.status >= 500)
      ? '删除结果未确认，请刷新评论查看。' : '删除失败：' + err.message);
  } finally {
    deletions.delete(video.id);
    if (active() === video) { counts(); if (view) renderPanel(view); composer(); }
  }
}
// 抖音式相对时间：刚刚 / 12分钟前 / 3小时前 / 2天前 / 5月6日
function relativeTime(iso) {
  const time = Date.parse(iso);
  if (!Number.isFinite(time)) return '';
  const diff = Math.max(0, (Date.now() - time) / 1000);
  if (diff < 60) return '刚刚';
  if (diff < 3600) return Math.floor(diff / 60) + '分钟前';
  if (diff < 86400) return Math.floor(diff / 3600) + '小时前';
  if (diff < 86400 * 7) return Math.floor(diff / 86400) + '天前';
  const date = new Date(time);
  return (date.getMonth() + 1) + '月' + date.getDate() + '日';
}

function commentNode(c, rootId = null) {
  const li = document.createElement('li'); li.className = 'comment'; li.dataset.id = c.id;
  const avatar = document.createElement('a'); avatar.className = 'avatar';
  avatar.href = '#user/' + c.author.id; avatar.setAttribute('aria-label','查看' + c.author.nickname + '的主页');
  avatar.textContent = Array.from(c.author.nickname)[0] || '·';
  if (c.author.avatarUrl && c.author.avatarUrl !== '/images/default-avatar.png') {
    const img = new Image(); img.alt = ''; img.className = 'avatar';
    img.onload = () => avatar.replaceChildren(img); img.src = c.author.avatarUrl;
  }
  const body = document.createElement('div'), name = document.createElement('a');
  name.href = avatar.href; name.className = 'author-link';
  const text = document.createElement('p'), detail = document.createElement('small');
  name.textContent = c.author.nickname; text.textContent = c.content;
  detail.textContent = relativeTime(c.createdAt) + (c.replyCount ? ' · 展开 ' + c.replyCount + ' 条回复' : '');
  body.append(name);
  if (rootId !== null) {
    const who = document.createElement('small');
    who.className = 'reply-to';
    who.textContent = c.replyToNickname ? '回复 @' + c.replyToNickname : '回复的评论已删除';
    body.append(who);
  }
  body.append(text, detail);
  // 动作行单独一行（抖音式：回复 / 点赞 / 删除 一排小字）
  const actions = document.createElement('div'); actions.className = 'comment-actions';
  actions.append(likeButton(c), action('回复', () => selectReply(rootId ?? c.id,c)));
  if (user && user.id === c.author.id) {
    const del = action('删除', () => deleteComment(c, rootId));
    del.className = 'comment-delete'; del.disabled = busyWriting(active().id); actions.append(del);
  }
  body.append(actions);
  if (rootId === null) body.append(threadNode(c));
  li.append(avatar, body); return li;
}
function renderRows() {
  $('comments').replaceChildren(...[...view.rows.values()].map(row => commentNode(row)));
  $('just-posted').hidden = !view.pinned;
  $('just-posted').replaceChildren();
  if (view.pinned) $('just-posted').append('刚刚发布', commentNode(view.pinned));
}
function composer() {
  const id = active()?.id, target = replyTargets.get(id);
  $('reply-label').textContent = target ? '回复 @' + target.nickname : '说点什么';
  $('cancel-reply').hidden = !target;
  $('cancel-reply').disabled = sending.has(id);
  $('refresh').disabled = busyWriting(id);
  document.querySelectorAll('#panel .comment-delete').forEach(button => { button.disabled = $('refresh').disabled; });
  $('send').disabled = $('refresh').disabled || !!target?.removed || !$('content').value.trim();
  $('send-status').textContent = notices.get(id) || '';
  $('send').textContent = sending.has(id) ? '发送中…' : '发送';
}
$('cancel-reply').onclick = () => { replyTargets.delete(active().id); notices.delete(active().id); composer(); };
$('content').oninput = () => { if (active()) drafts.set(active().id, $('content').value); composer(); };
$('composer').onsubmit = async event => {
  event.preventDefault();
  const v = active(), draft = $('content').value, text = draft.trim();
  if (!v || !text || busyWriting(v.id) || replyTargets.get(v.id)?.removed) return;
  if ([...text].length > 300) { notices.set(v.id,'最多可以输入 300 个字符'); composer(); return; }
  if (user === null) { showLogin(); return; }
  const target = replyTargets.get(v.id);
  sending.add(v.id); notices.delete(v.id); composer();
  let posted = false;
  try {
    csrf ??= (await request('/auth/csrf')).csrfToken;
    posted = true;
    const comment = await request(pathFor(v.id), postOptions(target ? {content:text,replyToCommentId:target.id} : {content:text}, csrf));
    v.commentCount += 1;
    if (drafts.get(v.id) === draft) { drafts.delete(v.id); replyTargets.delete(v.id); }
    const panel = panels.get(v.id);
    if (panel) {
      if (target) {
        const thread = threadFor(panel,target.root); thread.open = true;
        if (!thread.rows.has(comment.id)) thread.own.set(comment.id,comment);
        const parents = new Set();
        for (const cached of panel.sorts.values()) {
          const parent = cached.rows.get(target.root) || (cached.pinned?.id === target.root ? cached.pinned : null);
          if (parent) parents.add(parent);
        }
        for (const parent of parents) parent.replyCount++;
      } else for (const cached of panel.sorts.values()) {
        if (cached.sort === 'latest') cached.rows = new Map([[comment.id,comment], ...cached.rows]);
        else if (!cached.rows.has(comment.id)) cached.pinned = comment;
      }
      if (user) panel.states.set(comment.id,{liked:false});
    }
    if (active() === v) {
      counts();
      if (view?.panel === panel && view) {
        $('content').value = drafts.get(v.id) || '';
        renderPanel(view);
      }
    }
  } catch (err) {
    if (err.status === 401) {
      setUser(null); csrf = null; notices.set(v.id,'请登录后再发送');
      if (view?.id === v.id) showLogin();
    } else if (err.code === 'CSRF_INVALID') {
      csrf = null; notices.set(v.id,'凭证已过期，请再点一次发送');
    } else notices.set(v.id, posted && (!err.status || err.status >= 500)
      ? '发送结果未确认，请刷新评论后决定是否重发。' : '发送失败：' + err.message);
  } finally {
    sending.delete(v.id);
    if (active() === v) composer();
  }
};
const inbox = setupNotifications(request, async () => (csrf ??= (await request('/auth/csrf')).csrfToken),
  err => { if (err.code === 'CSRF_INVALID') csrf = null; if (err.status === 401) setUser(null); });
// 顶栏头像 + hover 卡片：有头像就显示图片，否则显示昵称首字。
function renderAccountChip(value) {
  const initial = Array.from(value?.nickname || '登')[0] || '登';
  for (const id of ['account-avatar','card-avatar']) {
    const chip = $(id);
    if (!chip) continue;
    chip.replaceChildren(initial);
    if (!value?.avatarUrl) continue;
    const image = new Image(); image.alt = '';
    image.onload = () => chip.replaceChildren(image);
    image.src = value.avatarUrl;
  }
  $('card-name').textContent = value?.nickname || '未登录';
  $('card-bio').textContent = value?.bio
    || (value ? '还没有填写简介' : '登录后可以点赞、评论和投稿');
  $('account').setAttribute('aria-label', value ? '账号：' + value.nickname : '登录');
}

function setUser(value) {
  authRevision++;
  for (const panel of panels.values()) panel.states.clear();
  const changedAccount = user?.id !== value?.id;
  user = value;
  inbox.setUser(value?.id);
  if (changedAccount) submission.authChanged();
  if (changedAccount) { relationLists.reset(); follows.reset(); videoLikes.reset(); }
  syncVideoLikes();
  if (view) { renderRows(); syncLikes(view); }
  renderAccountChip(value);
  $('logout').hidden = !value;
  $('account-status').textContent = '';
  if (changedAccount) profiles.authChanged(); else profiles.render();
  $('nav-me').setAttribute('aria-pressed',String(!!value && !history.state?.fromRanking && (location.hash === '#user/' + value.id || location.hash.startsWith('#user/' + value.id + '/work/'))));
  if (mineAfterLogin && value) {
    mineAfterLogin = false; if ($('login').open) $('login').close(); location.hash = 'user/' + value.id;
  }
}
const authForm = $('login-form');
let registering = false;
function authMode(register) {
  registering = register;
  $('auth-title').textContent = register ? '注册 VibeStream' : '登录 VibeStream';
  $('submit-login').textContent = register ? '注册' : '登录';
  $('auth-switch').textContent = register ? '已有账号？去登录' : '没有账号？去注册';
  $('register-name').hidden = authForm.elements.nickname.disabled = !register;
  authForm.elements.password.autocomplete = register ? 'new-password' : 'current-password';
  authForm.elements.password.value = '';
  $('login-status').textContent = register ? '账号限 4–32 位字母、数字或下划线，昵称最多 20 字，密码至少 8 个字符。' : '';
}
function showLogin() {
  if ($('login').open) return;
  authMode(false);
  $('login').showModal();
  authForm.elements.username.focus();
}
function openMine() {
  if (user) location.hash = 'user/' + user.id;
  else { mineAfterLogin = true; showLogin(); }
}
$('account').onclick = openMine;
$('card-me').onclick = openMine;
$('card-post').onclick = () => { location.hash = 'post'; };
$('nav-me').onclick = openMine;
$('dismiss').onclick = () => $('login').close();
$('login').oncancel = event => { if ($('submit-login').disabled) event.preventDefault(); };
$('login').onclose = () => { mineAfterLogin = false; authForm.reset(); };
$('auth-switch').onclick = () => { authMode(!registering); authForm.elements.username.focus(); };
authForm.onsubmit = async event => {
  event.preventDefault();
  const submit = $('submit-login'), status = $('login-status');
  if (submit.disabled) return;
  const {username,password,nickname} = authForm.elements;
  const payload = {username:username.value.trim(),password:password.value};
  if (registering) {
    payload.nickname = nickname.value.trim();
    if (!/^[A-Za-z0-9_]{4,32}$/.test(payload.username)) { status.textContent = '账号须为 4–32 位字母、数字或下划线'; return; }
    if (!payload.nickname || Array.from(payload.nickname).length > 20) { status.textContent = '昵称须为 1–20 个字'; return; }
    if (!payload.password.trim() || Array.from(payload.password).length < 8 || new TextEncoder().encode(payload.password).length > 72) {
      status.textContent = '密码至少 8 个字符，最多 72 个 UTF-8 字节，不能全为空白'; return;
    }
  }
  submit.disabled = $('auth-switch').disabled = $('dismiss').disabled = true;
  status.textContent = registering ? '正在注册…' : '正在登录…';
  try {
    const token = (await request('/auth/csrf')).csrfToken;
    if (registering) {
      await request('/auth/register',postOptions(payload,token));
      authMode(false);
      username.value = payload.username;
      status.textContent = '注册成功，请输入密码登录';
      password.focus();
    } else {
      const result = await request('/auth/login',postOptions(payload,token));
      csrf = result.csrfToken; setUser(result.user);
      if ($('login').open) $('login').close();
      if (active()) { notices.set(active().id, '已登录'); composer(); }
    }
  } catch (err) { status.textContent = err.message; }
  finally { submit.disabled = $('auth-switch').disabled = $('dismiss').disabled = false; }
};
$('logout').onclick = async () => {
  if (!user || $('logout').disabled) return;
  if (submission.busy()) { $('account-status').textContent = '投稿处理中，请完成后再退出'; return; }
  $('logout').disabled = true;
  $('account-status').textContent = '正在退出…';
  try {
    const token = csrf ?? (await request('/auth/csrf')).csrfToken;
    await request('/auth/logout',{method:'POST',headers:{'X-CSRF-Token':token}});
    csrf = null; setUser(null);
    history.replaceState(null,'',location.pathname + '#feed');
    location.reload();
  } catch (err) {
    if (err.code === 'CSRF_INVALID') csrf = null;
    $('account-status').textContent = '退出未确认，请重试：' + err.message;
  } finally { $('logout').disabled = false; }
};
const relationLists = setupRelationLists({
  request, ownId:() => user?.id,
  token:async () => (csrf ??= (await request('/auth/csrf')).csrfToken),
  authError:err => {
    if (err.code === 'CSRF_INVALID') csrf = null;
    if (err.status === 401) { csrf = null; setUser(null); showLogin(); }
  },
  followChanged:(id,following) => {
    follows.updated(id,following);
    profiles.relationsChanged(id);
  },
  removed:id => profiles.relationsChanged(id)
});
const follows = setupFollows({
  changed:id => profiles.relationsChanged(id),
  ownId:() => user?.id, login:showLogin, request,
  token:async () => (csrf ??= (await request('/auth/csrf')).csrfToken),
  authError:err => {
    if (err.code === 'CSRF_INVALID') csrf = null;
    if (err.status === 401) { csrf = null; setUser(null); showLogin(); }
  }
});
const profiles = setupProfiles(request,() => user?.id, {
  token:async () => (csrf ??= (await request('/auth/csrf')).csrfToken),
  onVideoDeleted:forgetVideo,
  openRelations:kind => relationLists.open(kind),
  showFollow:id => follows.show('profile',id),
  onUpdate:profile => {
    if (!user) return;
    user.nickname = profile.nickname;
    user.avatarUrl = profile.avatarUrl;
    user.bio = profile.bio;
    renderAccountChip(user);
  },
  authError:err => {
    if (err.status === 401) { csrf = null; setUser(null); showLogin(); }
    else if (err.code === 'CSRF_INVALID') csrf = null;
  }
});
const submission = setupSubmission({
  ownerId:() => user?.id, login:showLogin,
  token:async () => (csrf ??= (await request('/auth/csrf')).csrfToken),
  authError:err => {
    if (err.status === 401) { csrf = null; setUser(null); showLogin(); }
    else if (err.code === 'CSRF_INVALID') csrf = null;
  },
  createTask:(body,token) => request('/media/upload-tasks', postOptions(body,token)),
  multipart:{
    parts:id => request('/media/upload-tasks/' + encodeURIComponent(id) + '/parts'),
    sign:(id,partNumbers,token) => request('/media/upload-tasks/' + encodeURIComponent(id) + '/parts/urls',
      postOptions({partNumbers},token)),
    complete:(id,parts,token) => request('/media/upload-tasks/' + encodeURIComponent(id) + '/multipart/complete',
      postOptions({parts},token))
  },
  submitTask:(id,caption,token) => request('/media/upload-tasks/' + encodeURIComponent(id) + '/submit',
    postOptions({caption},token), 202),
  accepted:() => {
    $('submitted-note').hidden = false;
    location.hash = 'feed';
  }
});
const videoLikes = setupVideoLikes({
  active, signedIn:() => !!user, login:showLogin, request,
  token:async () => (csrf ??= (await request('/auth/csrf')).csrfToken),
  authError:err => {
    if (err.code === 'CSRF_INVALID') csrf = null;
    if (err.status === 401) { csrf = null; setUser(null); showLogin(); }
  },
  seedFollow:follows.seed,
  accepted:(video,liked) => profiles.recordLike(video,liked),
  favoriteChanged:(video,favorited) => profiles.recordFavorite(video,favorited)
});
function syncVideoLikes() {
  follows.show('video',active()?.author.id);
  videoLikes.show(screen === 'feed' ? videos.slice(index,index+5) : [active()].filter(Boolean));
}
const initialAuth = authRevision;
request('/me').then(me => { if (authRevision === initialAuth) setUser(me); }).catch(err => {
  if (err.status === 401 && authRevision === initialAuth) setUser(null);
});
async function route(event) {
  const hash = location.hash, match = /^#user\/([1-9]\d*)(?:\/work\/([1-9]\d*))?$/.exec(hash);
  const rankingMatch = /^#ranking(?:\/(day|week))?$/.exec(hash);
  if (submission.busy() && screen === 'post' && hash !== '#post') { location.hash = 'post'; return; }
  const nextScreen = match ? (match[2] ? 'work' : 'profile') : rankingMatch ? 'ranking' : hash === '#post' ? 'post' : 'feed';
  if (screen === nextScreen && (screen === 'feed' || screen === 'post')) return;
  if (screen === 'feed' && active()) feedResume = {id:active().id,time:player.currentTime,playing:!player.paused};
  const version = ++routeVersion;
  ++playRevision;
  playReporting.stop();
  follows.show('video',null); follows.show('profile',null);
  relationLists.reset();
  profiles.leave();
  rankings.leave();
  if (!$('panel').hidden) openPanel(false);
  player.pause(); screen = nextScreen; workVideo = null; videoLikes.render();
  $('feed-screen').hidden = screen !== 'feed' && screen !== 'work';
  $('profile-screen').hidden = screen !== 'profile';
  $('ranking-screen').hidden = screen !== 'ranking';
  submission.show(screen === 'post');
  $('nav-feed').setAttribute('aria-pressed',String(screen === 'feed'));
  $('nav-ranking').setAttribute('aria-pressed',String(screen === 'ranking' || !!history.state?.fromRanking && screen === 'work'));
  $('nav-me').setAttribute('aria-pressed',String(match?.[1] === user?.id && !!user));
  $('nav-post').setAttribute('aria-pressed',String(screen === 'post'));
  $('back-profile').hidden = screen !== 'work';
  $('player-heading').textContent = screen === 'work' ? '正在播放作品' : '为你推荐';
  if (screen === 'profile') { profiles.open(match[1]); return; }
  if (screen === 'ranking') { rankings.open(rankingMatch[1] || 'day'); return; }
  if (screen === 'post') return;
  if (screen === 'feed') {
    if (active()) showVideo(active(),feedResume?.id === active().id ? feedResume : null); else move(1);
    return;
  }
  const [,uid,id] = match;
  const previousHash = event?.oldURL && new URL(event.oldURL).hash;
  const source = previousHash && /^#user\/([1-9]\d*)$/.exec(previousHash);
  if (source) history.replaceState({fromProfile:source[1]},'');
  if (previousHash && /^#ranking(?:\/(day|week))?$/.test(previousHash)) history.replaceState({fromRanking:previousHash},'');
  $('back-profile').href = history.state?.fromRanking || '#user/' + (history.state?.fromProfile || uid);
  $('back-profile').textContent = history.state?.fromRanking ? '返回热榜' : '返回主页';
  $('nav-ranking').setAttribute('aria-pressed',String(!!history.state?.fromRanking));
  if (history.state?.fromRanking) $('nav-me').setAttribute('aria-pressed','false');
  player.removeAttribute('src'); player.load();
  $('author').hidden = true; $('author-name').textContent = ''; $('caption').textContent = ''; nav(); counts(); message('正在加载作品…');
  try {
    const data = await request('/videos/' + id + '/playback');
    if (version !== routeVersion) return;
    if (deletedVideos.has(id)) throw new Error('作品已删除');
    if (data.author.id !== uid) throw new Error('作品不属于此主页');
    workVideo = Object.assign(videos.find(v => v.id === id) || {}, {
      id,caption:data.caption,author:data.author,commentCount:data.commentCount,likeCount:data.likeCount,publishedAt:data.publishedAt,
      playbackUrl:data.url,playbackExpiresAt:data.expiresAt,economy:data.economy,original:false
    });
    showVideo(workVideo);
  } catch (err) { if (version === routeVersion) message(err.message,() => route()); }
}
$('back-profile').onclick = event => {
  if ((history.state?.fromProfile && $('back-profile').hash === '#user/' + history.state.fromProfile)
      || (history.state?.fromRanking && $('back-profile').hash === history.state.fromRanking)) {
    event.preventDefault(); history.back();
  }
};
$('nav-feed').onclick = () => { location.hash = 'feed'; };
$('nav-ranking').onclick = () => { location.hash = 'ranking/day'; };
$('nav-post').onclick = () => { location.hash = 'post'; };
window.addEventListener('hashchange',route);
route();
