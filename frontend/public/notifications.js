const $ = id => document.getElementById(id);
const PREVIEW_COUNT = 5;
const dateFormat = new Intl.DateTimeFormat('zh-CN', {
  month:'numeric', day:'numeric', hour:'2-digit', minute:'2-digit'
});

export function setupNotifications(request, token, authError) {
  const panel = $('notifications-panel'), button = $('notifications-button');
  const dot = $('notification-dot'), toast = $('notification-toast'), items = $('notification-items');
  const retry = $('notifications-refresh'), more = $('notifications-more'), status = $('notification-status');
  let owner, stream, cursor, generation = 0, loading = false, toastTimer;
  const seen = new Set();
  let connectionVersion = 0, retryTimer, stableTimer, backoff = 1000;

  function disconnect() {
    connectionVersion++;
    clearTimeout(retryTimer);
    clearTimeout(stableTimer);
    stream?.close();
    stream = null;
  }
  function reconnect() {
    const version = connectionVersion;
    const delay = backoff * (0.5 + Math.random() / 2);
    backoff = Math.min(backoff * 2, 30000);
    retryTimer = setTimeout(async () => {
      try {
        const me = await request('/me');
        if (version !== connectionVersion) return;
        if (me.id !== owner) return authError({status:401});
        connect();
      } catch (err) {
        if (version !== connectionVersion) return;
        if (err.status === 401) authError(err);
        else reconnect();
      }
    }, delay);
  }
  function connect() {
    if (!owner || stream) return;
    const source = new EventSource('/api/v1/notifications/events');
    stream = source;
    source.addEventListener('error', () => {
      if (source !== stream) return;
      // 关闭浏览器自动重试，避免和应用退避定时器并行建连。
      disconnect();
      reconnect();
    });
    source.addEventListener('open', () => {
      if (source !== stream) return;
      stableTimer = setTimeout(() => { backoff = 1000; }, 30000);
    });
    source.addEventListener('badge', event => {
      if (source === stream) dot.hidden = !JSON.parse(event.data).hasUnread;
    });
    source.addEventListener('notification', event => {
      if (source !== stream) return;
      const notice = JSON.parse(event.data);
      if (seen.has(notice.seq)) return;
      seen.add(notice.seq);
      if (seen.size > 100) seen.delete(seen.values().next().value);
      toast.textContent = notice.message;
      toast.hidden = false;
      clearTimeout(toastTimer);
      toastTimer = setTimeout(() => { toast.hidden = true; }, 4000);
    });
  }
  function setUser(id) {
    if (owner === id) return;
    generation++;
    disconnect();
    backoff = 1000;
    owner = id;
    loading = false;
    cursor = null;
    seen.clear();
    dot.hidden = toast.hidden = true;
    button.hidden = !id;
    items.replaceChildren();
    panel.hidePopover();
    connect();
  }
  function row(item) {
    const li = document.createElement('li');
    if (item.videoId) {
      const link = document.createElement('a');
      link.href = '#user/' + encodeURIComponent(owner) + '/work/' + encodeURIComponent(item.videoId);
      link.textContent = item.message;
      link.onclick = () => panel.hidePopover();
      li.append(link);
    } else li.textContent = item.message;
    const time = document.createElement('time');
    time.dateTime = item.createdAt;
    time.textContent = dateFormat.format(new Date(item.createdAt));
    li.append(time);
    return li;
  }

  async function load(first) {
    if (!owner || loading || (!first && !cursor)) return;
    const version = generation;
    loading = true;
    retry.hidden = true;
    more.disabled = true;
    status.textContent = '加载中…';
    if (first) {
      items.replaceChildren();
      cursor = null;
      more.hidden = true;
    }
    try {
      let data;
      if (first) {
        const csrf = await token();
        if (version !== generation) return;
        data = await request('/notifications/open', {method:'POST', headers:{'X-CSRF-Token':csrf}});
      } else {
        data = await request('/notifications?cursor=' + encodeURIComponent(cursor));
      }
      if (version !== generation) return;
      const rows = data.items.map(row);
      if (first) rows.slice(PREVIEW_COUNT).forEach(li => { li.hidden = true; });
      items.append(...rows);
      cursor = data.hasMore ? data.nextCursor : null;
      more.hidden = !cursor && !items.querySelector('[hidden]');
      status.textContent = items.children.length ? '' : '暂无通知';
    } catch (err) {
      if (version === generation) {
        status.textContent = err.message;
        retry.hidden = false;
        retry.onclick = () => load(first);
        authError(err);
      }
    } finally {
      if (version === generation) {
        loading = false;
        more.disabled = false;
      }
    }
  }

  panel.addEventListener('toggle', event => {
    generation++;
    loading = false;
    if (event.newState === 'open') void load(true);
  });
  more.onclick = () => {
    const next = Array.from(items.querySelectorAll('[hidden]')).slice(0, PREVIEW_COUNT);
    if (next.length) {
      next.forEach(li => { li.hidden = false; });
      more.hidden = !cursor && !items.querySelector('[hidden]');
    } else void load(false);
  };
  window.addEventListener('pagehide', disconnect);
  window.addEventListener('pageshow', connect);
  return {setUser};
}
