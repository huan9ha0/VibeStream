const $ = id => document.getElementById(id);
const api = '/api/v1';
async function request(path, options = {}) {
  const res = await fetch(api + path, {credentials: 'same-origin', signal: AbortSignal.timeout(20000), ...options});
  if (res.status === 204) return;
  const body = await res.json().catch(() => ({}));
  if (!res.ok) throw Object.assign(new Error(body.message || '请求失败，请稍后重试'), {status: res.status, code: body.code});
  return body.data;
}
const postOptions = (value, token) => ({
  method: 'POST', headers: {'Content-Type':'application/json', 'X-CSRF-Token':token}, body: JSON.stringify(value)
});
const videos = [], drafts = new Map(), sending = new Set(), notices = new Map();
let index = -1, feedNext = null, loadingFeed = false, sort = 'hot', view, user, csrf, authRevision = 0;
const active = () => videos[index];
const player = $('video');
const pathFor = id => '/videos/' + encodeURIComponent(id) + '/comments';
let retryAction;
function message(text, retry = null) {
  $('feed-status').textContent = text;
  retryAction = retry;
  $('media-retry').hidden = !retry;
}
function nav() {
  $('prev').disabled = index <= 0 || loadingFeed;
  $('next').disabled = loadingFeed || (index + 1 >= videos.length && !feedNext);
  $('toggle').disabled = !active();
  $('position').textContent = active() ? '第 ' + (index + 1) + ' 条' : '';
}
function counts() {
  $('count').textContent = $('panel-count').textContent = active()?.commentCount ?? '';
}
async function move(direction) {
  if (loadingFeed) return;
  let target = index + direction;
  if (target < 0) return;
  if (target >= videos.length) {
    if (videos.length && !feedNext) return;
    loadingFeed = true; nav();
    const start = feedNext;
    try {
      const data = await feedPage(start);
      for (const item of data.items) {
        if (!videos.some(v => v.id === item.id)) videos.push({...item, start});
      }
      feedNext = data.hasMore ? data.next : null;
      if (!videos.length) { message('还没有可播放的视频', () => move(1)); return; }
      if (target >= videos.length) { message(feedNext ? '请继续切换以加载下一页' : '已经是最后一条'); return; }
    } catch (err) { message(err.message, () => move(direction)); return; }
    finally { loadingFeed = false; nav(); }
  }
  index = target;
  const v = active();
  $('author').textContent = '@' + v.author.nickname;
  $('caption').textContent = v.caption;
  nav(); counts(); message('');
  playVideo(v);
  if (!$('panel').hidden) resetComments();
}
function feedPage(start) {
  const q = new URLSearchParams(start || {});
  return request('/videos/feed' + (q.size ? '?' + q : ''));
}
let playRevision = 0;
async function playVideo(v, refresh = false) {
  const rev = ++playRevision;
  try {
    if (refresh || Date.parse(v.playbackExpiresAt) <= Date.now()) {
      if (player.hasAttribute('src')) { player.removeAttribute('src'); player.load(); }
      const page = await feedPage(v.start);
      if (rev !== playRevision) return;
      const fresh = page.items.find(item => item.id === v.id);
      if (!fresh) throw new Error('这个视频已不在当前推荐页，请切换视频');
      v.playbackUrl = fresh.playbackUrl; v.playbackExpiresAt = fresh.playbackExpiresAt;
    }
    player.src = v.playbackUrl;
    player.play().catch(() => {}); // 浏览器限制自动播放时，仍可用原生控件播放。
  } catch (err) { if (rev === playRevision) message(err.message, () => playVideo(v, true)); }
}
player.addEventListener('error', () => message('视频暂时无法播放', () => active() && playVideo(active(), true)));
player.addEventListener('loadeddata', () => message(''));
$('media-retry').onclick = () => { const retry = retryAction; message(''); retry?.(); };
let wheelAt = 0;
document.querySelector('.stage').addEventListener('wheel', event => {
  if (Math.abs(event.deltaY) < 24) return;
  event.preventDefault();
  if (Date.now() - wheelAt < 650) return;
  wheelAt = Date.now(); move(event.deltaY > 0 ? 1 : -1);
}, {passive:false});
$('prev').onclick = () => move(-1);
$('next').onclick = () => move(1);
document.addEventListener('keydown', event => {
  if ($('login').open || event.target.closest('#panel,input,textarea,button,video')) return;
  if (['ArrowUp','ArrowDown'].includes(event.key)) { event.preventDefault(); move(event.key === 'ArrowDown' ? 1 : -1); }
});

// 只在当前页面记住最近 6 个视频。点赞状态由同一视频的两种排序共用。
const panels = new Map();
const refreshingCounts = new Set();
function panelFor(id) {
  const panel = panels.get(id) || {id, sorts:new Map(), states:new Map()};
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
  if (refresh && (sending.has(v.id) || refreshingCounts.has(v.id))) return;
  const panel = panelFor(v.id);
  if (refresh) {
    for (const [id, state] of panel.states) if (!state.writing) panel.states.delete(id);
  }
  if (refresh || !panel.sorts.has(sort)) {
    panel.sorts.set(sort, {id:v.id, panel, sort, rows:new Map(), cursor:null, busy:false, loaded:false,
      error:null, retry:false, pinned:null, scroll:0, needsCount:refresh});
  }
  view = panel.sorts.get(sort);
  for (const b of document.querySelectorAll('[data-sort]')) b.setAttribute('aria-pressed', String(sort === b.dataset.sort));
  $('content').value = drafts.get(v.id) || '';
  renderPanel(view); composer(); scrollBox.scrollTop = view.scroll;
  if (!view.loaded && !view.error) readPage(view);
  else syncLikes(view);
}
function renderPanel(target) {
  if (target !== view) return;
  renderRows();
  $('list-status').textContent = target.busy ? '加载中…' : target.error || (target.rows.size ? '' : '还没有评论，来说第一句吧。');
  $('more').textContent = target.retry ? '重试' : '加载更多';
  $('more').hidden = target.busy || !(target.retry || target.cursor);
}
$('more').onclick = () => { if (view) readPage(view); };
async function readPage(target) {
  if (target.busy || (target.needsCount && (sending.has(target.id) || refreshingCounts.has(target.id)))) return;
  target.busy = true; target.error = null; target.retry = false; renderPanel(target);
  const q = new URLSearchParams({sort:target.sort});
  if (target.cursor) q.set('cursor', target.cursor);
  const withCount = target.needsCount && !target.cursor;
  if (withCount) {
    q.set('includeCommentCount', 'true'); refreshingCounts.add(target.id); composer();
  }
  try {
    const data = await request(pathFor(target.id) + '?' + q);
    if (target.panel.sorts.get(target.sort) !== target) return;
    if (withCount) {
      const video = videos.find(item => item.id === target.id);
      video.commentCount = data.commentCount;
      if (active() === video) counts();
      target.needsCount = false;
    }
    data.items.forEach(row => target.rows.set(row.id, row));
    if (target.pinned && target.rows.has(target.pinned.id)) target.pinned = null;
    target.cursor = data.nextCursor; target.loaded = true;
    if (view === target) syncLikes(target);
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
  const ids = [...target.rows.keys()].filter(id => !states.has(id));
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
function commentNode(c) {
  const li = document.createElement('li'); li.className = 'comment'; li.dataset.id = c.id;
  const avatar = document.createElement('span'); avatar.className = 'avatar';
  avatar.textContent = Array.from(c.author.nickname)[0] || '·';
  if (c.author.avatarUrl && c.author.avatarUrl !== '/images/default-avatar.png') {
    const img = new Image(); img.alt = ''; img.className = 'avatar';
    img.onload = () => avatar.replaceWith(img); img.src = c.author.avatarUrl;
  }
  const body = document.createElement('div'), name = document.createElement('strong');
  const text = document.createElement('p'), detail = document.createElement('small');
  name.textContent = c.author.nickname; text.textContent = c.content;
  detail.textContent = new Date(c.createdAt).toLocaleString('zh-CN') + (c.replyCount ? ' · ' + c.replyCount + ' 条回复' : '');
  body.append(name, text, detail, likeButton(c)); li.append(avatar, body); return li;
}
function renderRows() {
  $('comments').replaceChildren(...Array.from(view.rows.values(), commentNode));
  $('just-posted').hidden = !view.pinned;
  $('just-posted').textContent = view.pinned ? '刚刚发布 · ' + view.pinned.content : '';
}
function composer() {
  const id = active()?.id;
  $('refresh').disabled = sending.has(id) || refreshingCounts.has(id);
  $('send').disabled = $('refresh').disabled || !$('content').value.trim();
  $('send-status').textContent = notices.get(id) || '';
  $('send').textContent = sending.has(id) ? '发送中…' : '发送';
}
$('content').oninput = () => { if (active()) drafts.set(active().id, $('content').value); composer(); };
$('composer').onsubmit = async event => {
  event.preventDefault();
  const v = active(), draft = $('content').value, text = draft.trim();
  if (!v || !text || sending.has(v.id) || refreshingCounts.has(v.id)) return;
  if ([...text].length > 300) { notices.set(v.id,'最多可以输入 300 个字符'); composer(); return; }
  if (user === null) { showLogin(); return; }
  sending.add(v.id); notices.delete(v.id); composer();
  let posted = false;
  try {
    csrf ??= (await request('/auth/csrf')).csrfToken;
    posted = true;
    const comment = await request(pathFor(v.id), postOptions({content:text}, csrf));
    v.commentCount += 1;
    if (drafts.get(v.id) === draft) drafts.delete(v.id);
    const panel = panels.get(v.id);
    if (panel) {
      for (const cached of panel.sorts.values()) {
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
      ? '发送结果未确认，请刷新评论后决定是否重发。' : err.message);
  } finally {
    sending.delete(v.id);
    if (active() === v) composer();
  }
};
function setUser(value) {
  authRevision++;
  for (const panel of panels.values()) panel.states.clear();
  user = value;
  if (view) { renderRows(); syncLikes(view); }
  $('account').textContent = value?.nickname || '登录';
  $('account').disabled = Boolean(value);
}
function showLogin() {
  $('login-status').textContent = '';
  if (!$('login').open) $('login').showModal();
  $('login-form').elements.username.focus();
}
$('account').onclick = showLogin;
$('dismiss').onclick = () => $('login').close();
$('login').onclose = () => { $('login-form').elements.password.value = ''; };
$('login-form').onsubmit = async event => {
  event.preventDefault();
  if ($('submit-login').disabled) return;
  $('submit-login').disabled = true;
  const {username,password} = event.currentTarget.elements;
  const credentials = {username:username.value, password:password.value};
  try {
    const token = (await request('/auth/csrf')).csrfToken;
    const result = await request('/auth/login', postOptions(credentials, token));
    csrf = result.csrfToken; setUser(result.user); $('login').close();
    if (active()) { notices.set(active().id, '已登录'); composer(); }
  } catch (err) { $('login-status').textContent = err.message; }
  finally { $('submit-login').disabled = false; }
};
const initialAuth = authRevision;
request('/me').then(me => { if (authRevision === initialAuth) setUser(me); }).catch(err => {
  if (err.status === 401 && authRevision === initialAuth) setUser(null);
});
move(1);
