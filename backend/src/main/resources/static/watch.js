const $ = id => document.getElementById(id);
const api = '/api/v1';
async function request(path, options = {}) {
  const res = await fetch(api + path, {credentials: 'same-origin', signal: AbortSignal.timeout(20000), ...options});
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

// 每次开面板、切视频或切排序都创建新的 view；迟到的响应只能修改自己所属的 view。
function openPanel(open) {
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
$('refresh').onclick = () => resetComments();
function resetComments() {
  const v = active();
  if (!v) return;
  view = {id:v.id, sort, rows:new Map(), cursor:null, busy:false, pinned:null};
  for (const b of document.querySelectorAll('[data-sort]')) b.setAttribute('aria-pressed', String(sort === b.dataset.sort));
  $('content').value = drafts.get(v.id) || '';
  $('panel').querySelector('.scroll').scrollTop = 0;
  $('list-status').textContent = '';
  renderRows(); composer(); readPage(view);
}
$('more').onclick = () => { if (view) readPage(view); };
async function readPage(target) {
  if (target.busy) return;
  target.busy = true;
  $('more').hidden = true; $('list-status').textContent = '加载中…';
  const q = new URLSearchParams({sort:target.sort});
  if (target.cursor) q.set('cursor', target.cursor);
  try {
    const data = await request(pathFor(target.id) + '?' + q);
    if (view !== target) return;
    data.items.forEach(row => target.rows.set(row.id, row));
    if (target.pinned && target.rows.has(target.pinned.id)) target.pinned = null;
    target.cursor = data.nextCursor;
    $('more').textContent = '加载更多'; $('more').hidden = !data.hasMore;
    $('list-status').textContent = target.rows.size ? '' : '还没有评论，来说第一句吧。';
    renderRows();
  } catch (err) {
    if (view !== target) return;
    $('list-status').textContent = err.message;
    if (err.code === 'INVALID_CURSOR') {
      $('list-status').textContent = '列表已变化，请点刷新重新加载';
    } else if (err.status !== 404) {
      $('more').textContent = '重试'; $('more').hidden = false;
    }
  } finally { target.busy = false; }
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
  detail.textContent = new Date(c.createdAt).toLocaleString('zh-CN') + ' · ' + c.likeCount + ' 赞' + (c.replyCount ? ' · ' + c.replyCount + ' 条回复' : '');
  body.append(name, text, detail); li.append(avatar, body); return li;
}
function renderRows() {
  $('comments').replaceChildren(...Array.from(view.rows.values(), commentNode));
  $('just-posted').hidden = !view.pinned;
  $('just-posted').textContent = view.pinned ? '刚刚发布 · ' + view.pinned.content : '';
}
function composer() {
  const id = active()?.id;
  $('send').disabled = sending.has(id) || !$('content').value.trim();
  $('send-status').textContent = notices.get(id) || '';
  $('send').textContent = sending.has(id) ? '发送中…' : '发送';
}
$('content').oninput = () => { if (active()) drafts.set(active().id, $('content').value); composer(); };
$('composer').onsubmit = async event => {
  event.preventDefault();
  const v = active(), draft = $('content').value, text = draft.trim();
  if (!v || !text || sending.has(v.id)) return;
  if ([...text].length > 300) { notices.set(v.id,'最多可以输入 300 个字符'); composer(); return; }
  if (user === null) { showLogin(); return; }
  sending.add(v.id); notices.delete(v.id); composer();
  let posted = false;
  try {
    csrf ??= (await request('/auth/csrf')).csrfToken;
    posted = true;
    const data = await request(pathFor(v.id), postOptions({content:text}, csrf));
    v.commentCount = data.commentCount;
    if (drafts.get(v.id) === draft) drafts.delete(v.id);
    if (active() !== v) return;
    counts();
    if (!view || view.id !== v.id) return;
    $('content').value = drafts.get(v.id) || '';
    if (view.sort === 'latest') {
      view.rows = new Map([[data.comment.id,data.comment], ...view.rows]);
    } else if (!view.rows.has(data.comment.id)) view.pinned = data.comment;
    $('list-status').textContent = '';
    renderRows();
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
  user = value;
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
