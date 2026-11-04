const $ = id => document.getElementById(id);

// 仅在当前页面记住最近访问的主页，返回作品网格时不用重新请求前几页。
export function setupProfiles(request, ownId, {token, onUpdate, authError, showFollow, openRelations} = {}) {
  const cache = new Map(), scroller = $('works-scroll');
  let selected, shownAvatar, previewUrl, editing, profileSaving = false;
  let myLikes = newList(), myFavorites = newList();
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
    link.href = '#user/' + (item.authorId || selected.id) + '/work/' + item.id;
    const cover = document.createElement('div'); cover.className = 'work-cover'; cover.textContent = '▶';
    if (item.coverUrl) {
      const image = new Image(); image.alt = ''; image.loading = 'lazy';
      image.onerror = () => image.remove(); image.src = item.coverUrl; cover.append(image);
    }
    const caption = document.createElement('strong'), date = document.createElement('small');
    caption.textContent = item.caption;
    const publishedAt = item.publishedAt ? new Date(item.publishedAt) : null;
    if (publishedAt && !Number.isNaN(publishedAt.getTime())) {
      date.textContent = publishedAt.toLocaleDateString('zh-CN');
      link.append(cover,caption,date);
    } else link.append(cover,caption);
    return link;
  }
  function render() {
    if (!selected) return;
    const s = selected, profile = s.profile, mine = ownId() === s.id;
    showFollow(profile ? s.id : null);
    $('profile-tabs').hidden = !mine;
    for (const tab of ['works','liked','favorites']) {
      $('tab-' + tab).setAttribute('aria-pressed',String(s.tab === tab));
    }
    $('profile-heading').textContent = mine ? '我的主页' : '个人主页';
    $('profile-edit-open').hidden = !mine || !profile || !!editing;
    $('profile-info').hidden = !profile;
    if (profile) {
      avatar(profile);
      $('following-count').textContent = '关注 ' + profile.followingCount;
      $('follower-count').textContent = '粉丝 ' + profile.followerCount;
      $('following-count').disabled = $('follower-count').disabled = !mine;
      $('profile-name').textContent = profile.nickname;
      $('profile-bio').textContent = profile.bio || '还没有填写个人简介';
    }
    $('profile-status').textContent = s.infoError || (profile ? '' : '正在读取主页…');
    $('info-retry').hidden = !s.infoError;
    const liked = s.tab === 'liked', favorite = s.tab === 'favorites', list = s[s.tab], label = liked ? '喜欢' : favorite ? '收藏' : '作品';
    $('works-label').textContent = label;
    $('works-count').textContent = !liked && !favorite && profile ? String(profile.workCount) : '';
    const empty = list.loaded && !list.items.size;
    const emptyText = liked ? '还没有喜欢的视频' : favorite ? '还没有收藏的视频' : mine ? '你还没有发布作品' : '还没有作品';
    $('works-status').textContent = list.error || (list.busy ? '正在加载…' : empty ? emptyText : '');
    $('own-post').hidden = liked || favorite || !mine || !empty || !!list.error;
    $('works-more').hidden = list.busy || (!list.next && !list.error);
    $('works-more').textContent = list.error ? '重试加载' : '加载更多';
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
      s.profile = {...s.profile, nickname:result.nickname, bio:result.bio, avatarUrl:result.avatarUrl};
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
  function relationsChanged(otherId) {
    for (const id of [ownId(),otherId]) {
      const s = cache.get(id);
      if (!s) continue;
      s.countsDirty = true;
      if (selected === s) info(s);
    }
  }
  async function info(s) {
    if (s.infoBusy) return;
    s.infoBusy = true; s.countsDirty = false; s.infoError = ''; if (selected === s) render();
    try { s.profile = await request('/users/' + s.id); }
    catch (err) { s.infoError = err.message; }
    finally {
      s.infoBusy = false;
      if (selected === s) {
        render();
        if (s.countsDirty) info(s);
      }
    }
  }
  function newList() {
    return {items:new Map(),scroll:0,loaded:false,busy:false,next:null,error:'',hidden:new Set()};
  }
  async function page(s) {
    const tab = s.tab, list = s[tab], liked = tab === 'liked', favorite = tab === 'favorites';
    if (((liked || favorite) && ownId() !== s.id) || list.busy || (list.loaded && !list.next)) return;
    list.busy = true; list.error = ''; render();
    try {
      const params = new URLSearchParams(list.next || {});
      const path = liked ? '/me/liked-videos' : favorite ? '/me/favorite-videos' : '/users/' + s.id + '/videos';
      const data = await request(path + (params.size ? '?' + params : ''));
      if (s[tab] !== list) return; // 切换账号后，丢弃旧会话的响应。
      for (const item of data.items) {
        if ((liked || favorite) && list.hidden.has(item.id)) continue;
        if (list.items.has(item.id)) continue;
        list.items.set(item.id,item);
        if (selected === s && s.tab === tab) $('works-grid').append(card(item));
      }
      list.loaded = true; list.next = data.next;
    } catch (err) {
      if (s[tab] !== list) return;
      list.error = err.message;
      if ((liked || favorite) && ownId() === s.id) authError?.(err);
    } finally {
      list.busy = false;
      if (selected === s && s.tab === tab) render();
    }
  }
  function showList(s) {
    const list = s[s.tab];
    $('works-grid').replaceChildren(...Array.from(list.items.values(),card));
    render(); scroller.scrollTop = list.scroll;
    if (!list.loaded && !list.error) page(s);
  }
  function switchTab(tab) {
    if (!selected || selected.tab === tab || ((tab === 'liked' || tab === 'favorites') && ownId() !== selected.id)) return;
    selected[selected.tab].scroll = scroller.scrollTop;
    selected.tab = tab;
    showList(selected);
  }
  function authChanged() {
    myLikes = newList(); myFavorites = newList();
    for (const s of cache.values()) {
      s.liked = s.id === ownId() ? myLikes : null;
      s.favorites = s.id === ownId() ? myFavorites : null;
      if (s.tab === 'liked' || s.tab === 'favorites') {
        s.tab = 'works';
        if (selected === s) showList(s);
      }
    }
    render();
  }
  function updatePrivateList(list, tab, video, active) {
    if (!ownId()) return;
    const id = video.id;
    const previous = list.items.get(id);
    list.items.delete(id);
    if (active) {
      list.hidden.delete(id);
      const item = {id,authorId:video.author.id,caption:video.caption,
        publishedAt:video.publishedAt,coverUrl:video.coverUrl ?? previous?.coverUrl};
      list.items = new Map([[id,item],...list.items]);
    } else list.hidden.add(id);
    if (selected?.tab === tab && selected[tab] === list) {
      list.scroll = scroller.scrollTop;
      showList(selected);
    }
  }
  function recordLike(video, liked) {
    updatePrivateList(myLikes, 'liked', video, liked);
  }
  function recordFavorite(video, favorited) {
    updatePrivateList(myFavorites, 'favorites', video, favorited);
  }
  function leave() {
    if (selected) selected[selected.tab].scroll = scroller.scrollTop;
    if (editing) closeEditor();
    selected = null;
  }
  function open(id) {
    leave();
    const s = cache.get(id) || {id,tab:'works',works:newList(),liked:id === ownId() ? myLikes : null,favorites:id === ownId() ? myFavorites : null};
    cache.delete(id); cache.set(id,s); if (cache.size > 4) cache.delete(cache.keys().next().value);
    selected = s;
    showList(s);
    if (s.countsDirty || (!s.profile && !s.infoError)) info(s);
  }
  $('following-count').onclick = () => { if (selected?.id === ownId()) openRelations('following'); };
  $('follower-count').onclick = () => { if (selected?.id === ownId()) openRelations('followers'); };
  $('info-retry').onclick = () => { if (selected) info(selected); };
  $('works-more').onclick = () => { if (selected) page(selected); };
  $('tab-works').onclick = () => switchTab('works');
  $('tab-liked').onclick = () => switchTab('liked');
  $('tab-favorites').onclick = () => switchTab('favorites');
  $('own-post').onclick = () => { location.hash = 'post'; };
  return {open,leave,render,authChanged,recordLike,recordFavorite,relationsChanged};
}
