const $ = id => document.getElementById(id);

// 仅在当前页面记住最近访问的主页，返回作品网格时不用重新请求前几页。
export function setupProfiles(request, ownId, {token, onUpdate, authError} = {}) {
  const cache = new Map(), scroller = $('works-scroll');
  let selected, shownAvatar, previewUrl, editing, profileSaving = false;
  function avatar(profile) {
    if (shownAvatar === profile) return;
    shownAvatar = profile;
    const badge = $('profile-avatar');
    badge.replaceChildren(Array.from(profile.nickname)[0] || '·');
    if (!profile.avatarUrl) return;
    const image = new Image(); image.alt = '';
    image.onload = () => { if (shownAvatar === profile) badge.replaceChildren(image); };
    image.src = profile.avatarUrl;
  }
  function card(item) {
    const link = document.createElement('a'); link.className = 'work-card';
    link.href = '#user/' + selected.id + '/work/' + item.id;
    const cover = document.createElement('div'); cover.className = 'work-cover'; cover.textContent = '▶';
    if (item.coverUrl) {
      const image = new Image(); image.alt = ''; image.loading = 'lazy';
      image.onerror = () => image.remove(); image.src = item.coverUrl; cover.append(image);
    }
    const caption = document.createElement('strong'), date = document.createElement('small');
    caption.textContent = item.caption;
    date.textContent = new Date(item.publishedAt).toLocaleDateString('zh-CN');
    link.append(cover,caption,date); return link;
  }
  function render() {
    if (!selected) return;
    const s = selected, profile = s.profile, mine = ownId() === s.id;
    $('profile-heading').textContent = mine ? '我的主页' : '个人主页';
    $('profile-edit-open').hidden = !mine || !profile || !!editing;
    $('profile-info').hidden = !profile;
    if (profile) {
      avatar(profile);
      $('profile-name').textContent = profile.nickname;
      $('profile-bio').textContent = profile.bio || '还没有填写个人简介';
      $('works-count').textContent = String(profile.workCount);
    } else $('works-count').textContent = '';
    $('profile-status').textContent = s.infoError || (profile ? '' : '正在读取主页…');
    $('info-retry').hidden = !s.infoError;
    const empty = s.loaded && !s.items.size;
    $('works-status').textContent = s.error || (s.busy ? '正在加载作品…' : empty ?
      (mine ? '你还没有发布作品' : '还没有作品') : '');
    $('own-post').hidden = !mine || !empty || !!s.error;
    $('works-more').hidden = s.busy || (!s.next && !s.error);
    $('works-more').textContent = s.error ? '重试加载作品' : '加载更多作品';
  }
  function preview(src, nickname) {
    const badge = $('edit-avatar-preview');
    badge.dataset.src = src || '';
    badge.replaceChildren(Array.from(nickname || '·')[0] || '·');
    if (!src) return;
    const image = new Image(); image.alt = '头像预览';
    image.onload = () => { if (badge.dataset.src === src) badge.replaceChildren(image); };
    image.src = src;
  }
  function closeEditor() {
    editing = null;
    $('profile-edit').hidden = true; $('profile-edit-open').hidden = false;
    $('profile-edit-status').textContent = '';
    if (previewUrl) URL.revokeObjectURL(previewUrl);
    previewUrl = null;
  }
  $('profile-edit-open').onclick = () => {
    if (profileSaving || !selected?.profile || ownId() !== selected.id) return;
    const profile = selected.profile;
    editing = {s:selected};
    $('edit-nickname').value = profile.nickname || '';
    $('edit-bio').value = profile.bio || '';
    $('edit-avatar').value = '';
    $('avatar-reset').dataset.reset = 'false';
    preview(profile.avatarUrl, profile.nickname);
    $('profile-edit-status').textContent = '';
    $('profile-edit').hidden = false; $('profile-edit-open').hidden = true;
  };
  $('profile-edit-cancel').onclick = closeEditor;
  $('edit-avatar').onchange = () => {
    const file = $('edit-avatar').files[0];
    $('avatar-reset').dataset.reset = 'false';
    if (file && (!['image/png','image/jpeg'].includes(file.type) || file.size > 5 * 1024 * 1024)) {
      $('edit-avatar').value = '';
      $('profile-edit-status').textContent = '请选择 PNG 或 JPEG 图片，且文件不超过 5 MiB';
      if (previewUrl) URL.revokeObjectURL(previewUrl);
      previewUrl = null;
      preview(selected?.profile?.avatarUrl, $('edit-nickname').value);
      return;
    }
    $('profile-edit-status').textContent = '';
    if (previewUrl) URL.revokeObjectURL(previewUrl);
    previewUrl = file ? URL.createObjectURL(file) : null;
    preview(previewUrl || selected?.profile?.avatarUrl, $('edit-nickname').value);
  };
  $('edit-nickname').oninput = () => {
    if (!$('edit-avatar').files.length && $('avatar-reset').dataset.reset !== 'true')
      preview(selected?.profile?.avatarUrl, $('edit-nickname').value);
  };
  $('avatar-reset').onclick = () => {
    $('edit-avatar').value = '';
    $('avatar-reset').dataset.reset = 'true';
    if (previewUrl) URL.revokeObjectURL(previewUrl);
    previewUrl = null; preview(null, $('edit-nickname').value);
  };
  $('profile-edit').onsubmit = async event => {
    event.preventDefault();
    const edit = editing, s = edit?.s, current = s?.profile;
    if (!edit || profileSaving || !current || ownId() !== s.id) return;
    const nickname = $('edit-nickname').value.trim(), bio = $('edit-bio').value.trim();
    const nicknameLength = Array.from(nickname).length, bioLength = Array.from(bio).length;
    if (nicknameLength < 1 || nicknameLength > 20 || bioLength > 100) {
      $('profile-edit-status').textContent = '昵称需为 1 至 20 字，简介最多 100 字'; return;
    }
    const form = new FormData();
    if (nickname !== current.nickname) form.append('nickname', nickname);
    if (bio !== (current.bio || '')) form.append('bio', bio);
    const file = $('edit-avatar').files[0];
    if (file) form.append('avatar', file);
    if ($('avatar-reset').dataset.reset === 'true') form.append('resetAvatar', 'true');
    if (![...form.keys()].length) { closeEditor(); return; }
    profileSaving = true;
    const save = $('profile-edit-save'); save.disabled = true;
    $('profile-edit-status').textContent = '正在保存…';
    try {
      const csrf = await token();
      const result = await request('/me', {method:'PATCH', headers:{'X-CSRF-Token':csrf}, body:form});
      s.profile = {...current, nickname:result.nickname, bio:result.bio, avatarUrl:result.avatarUrl};
      if (ownId() === s.id) onUpdate?.(result);
      if (selected === s) { shownAvatar = null; render(); }
      if (editing === edit) closeEditor();
    } catch (err) {
      if (editing === edit) $('profile-edit-status').textContent = err.message;
      authError?.(err);
    } finally {
      profileSaving = false;
      save.disabled = false;
    }
  };
  async function info(s) {
    if (s.infoBusy) return;
    s.infoBusy = true; s.infoError = ''; if (selected === s) render();
    try { s.profile = await request('/users/' + s.id); }
    catch (err) { s.infoError = err.message; }
    finally { s.infoBusy = false; if (selected === s) render(); }
  }
  async function page(s) {
    if (s.busy || (s.loaded && !s.next)) return;
    s.busy = true; s.error = ''; if (selected === s) render();
    try {
      const params = new URLSearchParams(s.next || {});
      const data = await request('/users/' + s.id + '/videos' + (params.size ? '?' + params : ''));
      for (const item of data.items) {
        if (s.items.has(item.id)) continue;
        s.items.set(item.id,item); if (selected === s) $('works-grid').append(card(item));
      }
      s.loaded = true; s.next = data.next;
    } catch (err) { s.error = err.message; }
    finally { s.busy = false; if (selected === s) render(); }
  }
  function leave() {
    if (selected) selected.scroll = scroller.scrollTop;
    if (editing) closeEditor();
    selected = null;
  }
  function open(id) {
    leave();
    const s = cache.get(id) || {id,items:new Map(),scroll:0};
    cache.delete(id); cache.set(id,s); if (cache.size > 4) cache.delete(cache.keys().next().value);
    selected = s; $('works-grid').replaceChildren(...Array.from(s.items.values(),card));
    render(); scroller.scrollTop = s.scroll;
    if (!s.profile && !s.infoError) info(s);
    if (!s.loaded && !s.error) page(s);
  }
  $('info-retry').onclick = () => { if (selected) info(selected); };
  $('works-more').onclick = () => { if (selected) page(selected); };
  $('own-post').onclick = () => { location.hash = 'post'; };
  return {open,leave,render};
}
