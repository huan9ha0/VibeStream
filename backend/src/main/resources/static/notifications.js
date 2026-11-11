const $ = id => document.getElementById(id);

export function setupNotifications(request, token, authError) {
  const dialog = $('notifications-dialog'), button = $('notifications-button');
  const dot = $('notification-dot'), toast = $('notification-toast'), items = $('notification-items');
  let owner, stream, cursor, generation = 0, loading = false, toastTimer;
  const seen = new Set();

  function disconnect() {
    stream?.close();
    stream = null;
  }
  function connect() {
    if (!owner || stream) return;
    const source = new EventSource('/api/v1/notifications/events');
    stream = source;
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
    owner = id;
    loading = false;
    cursor = null;
    seen.clear();
    dot.hidden = toast.hidden = true;
    button.hidden = !id;
    items.replaceChildren();
    if (dialog.open) dialog.close();
    connect();
  }
  async function load(first) {
    if (!owner || loading || (!first && !cursor)) return;
    const version = generation;
    loading = true;
    $('notifications-refresh').disabled = $('notifications-more').disabled = true;
    $('notification-status').textContent = '加载中…';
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
      if (first) items.replaceChildren();
      for (const item of data.items) {
        const li = document.createElement('li'), time = document.createElement('time');
        if (item.videoId) {
          const link = document.createElement('a');
          link.href = '#user/' + encodeURIComponent(owner) + '/work/' + encodeURIComponent(item.videoId);
          link.textContent = item.message;
          link.onclick = () => dialog.close();
          li.append(link);
        } else li.textContent = item.message;
        time.dateTime = item.createdAt;
        time.textContent = new Date(item.createdAt).toLocaleString();
        li.append(time);
        items.append(li);
      }
      cursor = data.nextCursor;
      $('notifications-more').hidden = !data.hasMore;
      $('notification-status').textContent = items.children.length ? '' : '暂无通知';
    } catch (err) {
      if (version === generation) {
        $('notification-status').textContent = err.message;
        authError(err);
      }
    } finally {
      if (version === generation) {
        loading = false;
        $('notifications-refresh').disabled = $('notifications-more').disabled = false;
      }
    }
  }
  button.onclick = () => { dialog.showModal(); load(true); };
  $('notifications-close').onclick = () => dialog.close();
  $('notifications-refresh').onclick = () => load(true);
  $('notifications-more').onclick = () => load(false);
  dialog.onclose = () => { generation++; loading = false; };
  window.addEventListener('pagehide', disconnect);
  window.addEventListener('pageshow', connect);
  return {setUser};
}
