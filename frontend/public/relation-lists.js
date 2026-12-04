export function setupRelationLists({request,ownId,token,authError,followChanged,removed}) {
  const dialog = document.createElement('dialog');
  dialog.className = 'relation-dialog';
  dialog.setAttribute('aria-labelledby','relation-title');
  dialog.innerHTML = `
    <section class="relation-box">
      <header class="relation-head">
        <h2 id="relation-title"></h2>
        <button type="button" class="relation-close" aria-label="关闭">关闭</button>
      </header>
      <p class="relation-status" role="status" aria-live="polite"></p>
      <ul class="relation-items"></ul>
      <button type="button" class="relation-more">加载更多</button>
    </section>`;
  document.body.append(dialog);
  const title = dialog.querySelector('#relation-title');
  const status = dialog.querySelector('.relation-status');
  const list = dialog.querySelector('.relation-items');
  const more = dialog.querySelector('.relation-more');
  const labels = {following:'关注',followers:'粉丝'};
  let state = null, generation = 0;

  const currentAccount = () => String(ownId() ?? '');
  function clear() {
    generation++;
    state = null;
    list.replaceChildren(); status.textContent = '';
    more.hidden = true; more.disabled = false;
  }
  function close() { if (dialog.open) dialog.close(); }
  dialog.querySelector('.relation-close').addEventListener('click',close);
  dialog.addEventListener('click',event => { if (event.target === dialog) close(); });
  dialog.addEventListener('cancel',event => { event.preventDefault(); close(); });

  function avatar(item) {
    const link = document.createElement('a');
    link.className = 'relation-avatar'; link.href = '#user/' + encodeURIComponent(item.id);
    link.setAttribute('aria-label',item.nickname || '查看用户主页');
    link.textContent = Array.from(item.nickname || '·')[0] || '·';
    if (item.avatarUrl) {
      const img = document.createElement('img'); img.src = item.avatarUrl; img.alt = '';
      img.loading = 'lazy'; img.onerror = () => link.replaceChildren(Array.from(item.nickname || '·')[0]);
      link.replaceChildren(img);
    }
    link.addEventListener('click',close);
    return link;
  }
  function row(item) {
    const li = document.createElement('li'); li.className = 'relation-row';
    li.dataset.id = String(item.id);
    const name = document.createElement('a'); name.className = 'relation-name';
    name.href = '#user/' + encodeURIComponent(item.id); name.textContent = item.nickname || '未命名用户';
    name.addEventListener('click',close);
    li.append(avatar(item),name);
    if (state.kind === 'following') {
      const unfollow = document.createElement('button'); unfollow.type = 'button';
      unfollow.className = 'relation-action'; unfollow.textContent = '取消关注';
      unfollow.addEventListener('click',() => mutate(item,unfollow,'following'));
      li.append(unfollow);
    } else {
      if (!item.following) {
        const follow = document.createElement('button'); follow.type = 'button';
        follow.className = 'relation-action relation-primary'; follow.textContent = '回关';
        follow.addEventListener('click',() => mutate(item,follow,'followback'));
        li.append(follow);
      } else {
        const mutual = document.createElement('span'); mutual.className = 'relation-mutual'; mutual.textContent = '互相关注';
        li.append(mutual);
      }
      const remove = document.createElement('button'); remove.type = 'button';
      remove.className = 'relation-remove'; remove.textContent = '移除';
      remove.addEventListener('click',() => {
        if (window.confirm(`确定移除 ${item.nickname || '该用户'} 吗？`)) mutate(item,remove,'follower');
      });
      li.append(remove);
    }
    return li;
  }
  function render() {
    if (!state) return;
    title.textContent = state.kind === 'following' ? '我的关注' : '我的粉丝';
    status.textContent = state.error || (state.loading ? '正在加载…' :
      state.loaded && state.items.size === 0 ? (state.kind === 'following' ? '你还没有关注任何人' : '还没有粉丝') : '');
    more.hidden = !state.next && !state.error;
    more.disabled = state.loading;
    more.textContent = state.error ? '重试' : '加载更多';
  }
  async function load(s) {
    if (s.loading || !s.next && s.loaded) return;
    const requestGeneration = generation, accountAtStart = currentAccount();
    s.loading = true; s.error = ''; render();
    try {
      const params = new URLSearchParams();
      if (s.next) {
        params.set('lastRelatedAt',s.next.lastRelatedAt);
        params.set('lastId',s.next.lastId);
      }
      const data = await request(`/me/${s.kind}${params.size ? `?${params}` : ''}`);
      if (requestGeneration !== generation || s !== state || accountAtStart !== currentAccount()) return;
      for (const item of data.items || []) {
        const key = String(item.id);
        if (s.items.has(key)) continue;
        s.items.set(key,item); list.append(row(item));
      }
      s.next = data.next; s.loaded = true;
    } catch (err) {
      if (requestGeneration !== generation || s !== state || accountAtStart !== currentAccount()) return;
      s.error = '名单加载失败，请重试';
      authError?.(err);
    } finally {
      if (requestGeneration === generation && s === state && accountAtStart === currentAccount()) {
        s.loading = false; render();
      }
    }
  }
  async function mutate(item,button,action) {
    const s = state, accountAtStart = currentAccount(), requestGeneration = generation;
    const key = String(item.id);
    if (!s || !accountAtStart || accountAtStart === key || s.busy.has(key)) return;
    s.busy.add(key); button.disabled = true;
    try {
      const csrf = await token();
      if (requestGeneration !== generation || s !== state || accountAtStart !== currentAccount()) return;
      const method = action === 'followback' ? 'PUT' : 'DELETE';
      const path = action === 'follower' ? `/me/followers/${encodeURIComponent(item.id)}` : `/me/following/${encodeURIComponent(item.id)}`;
      await request(path,{method,headers:{'X-CSRF-Token':csrf}});
      if (accountAtStart !== currentAccount()) return;
      // 已落库的关系变化始终同步主页；只有原名单仍打开时才改它的 DOM。
      if (action === 'followback') {
        item.following = true;
        followChanged?.(item.id,true);
      } else {
        if (action === 'following') followChanged?.(item.id,false);
        else removed?.(item.id);
      }
      if (dialog.open && state && s !== state) {
        open(state.kind);
      } else if (requestGeneration === generation && s === state) {
        if (action === 'followback') {
          const oldRow = [...list.children].find(node => node.dataset.id === key);
          if (oldRow) { const nextRow = row(item); oldRow.replaceWith(nextRow); }
        } else {
          s.items.delete(key);
          [...list.children].find(node => node.dataset.id === key)?.remove();
        }
        render();
      }
    } catch (err) {
      if (requestGeneration === generation && s === state && accountAtStart === currentAccount()) {
        authError?.(err);
        status.textContent = err?.message || '操作失败，请重试';
      }
    } finally {
      s.busy.delete(key);
      if (requestGeneration === generation && s === state) {
        const li = [...list.children].find(node => node.dataset.id === key);
        li?.querySelectorAll('button').forEach(button => { button.disabled = false; });
      }
    }
  }
  more.addEventListener('click',() => { if (state) load(state); });

  function open(kind) {
    if (!Object.hasOwn(labels,kind) || !currentAccount()) return;
    clear();
    state = {kind,items:new Map(),busy:new Set(),next:null,loading:false,loaded:false,error:''};
    if (!dialog.open) dialog.showModal();
    render(); load(state);
  }
  return {
    open,
    reset() {
      clear();
      if (dialog.open) dialog.close();
    }
  };
}
