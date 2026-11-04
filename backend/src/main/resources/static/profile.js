const $ = id => document.getElementById(id);

// 仅在当前页面记住最近访问的主页，返回作品网格时不用重新请求前几页。
export function setupProfiles(request, ownId) {
  const cache = new Map(), scroller = $('works-scroll');
  let selected, shownAvatar;
  function avatar(profile) {
    if (shownAvatar === profile) return;
    shownAvatar = profile;
    const badge = $('profile-avatar');
    badge.replaceChildren(profile.nickname.slice(0,1) || '·');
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
