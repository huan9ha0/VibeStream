const $ = id => document.getElementById(id);

export function setupRankings(request, deleted = () => false) {
  const pages = new Map();
  let selected;

  function row(item) {
    const li = document.createElement('li'); li.className = 'ranking-row';
    const rank = document.createElement('span'); rank.className = 'ranking-position'; rank.textContent = item.rank;
    const href = '#user/' + item.author.id + '/work/' + item.id;
    const cover = document.createElement('a'); cover.href = href; cover.className = 'ranking-cover';
    cover.setAttribute('aria-label', '播放：' + item.caption);
    cover.textContent = '▶';
    if (item.coverUrl) {
      const image = document.createElement('img'); image.src = item.coverUrl; image.alt = ''; image.loading = 'lazy';
      image.onerror = () => image.remove();
      cover.append(image);
    }
    const info = document.createElement('div'); info.className = 'ranking-info';
    const caption = document.createElement('a'); caption.href = href; caption.className = 'ranking-caption';
    caption.textContent = item.caption;
    const author = document.createElement('a'); author.href = '#user/' + item.author.id; author.className = 'ranking-author';
    author.textContent = '@' + item.author.nickname;
    info.append(caption, author);
    const plays = document.createElement('small'); plays.className = 'ranking-plays';
    plays.textContent = new Intl.NumberFormat('zh-CN').format(item.pv) + ' 次播放';
    li.append(rank, cover, info, plays);
    return li;
  }

  function render() {
    if (!selected) return;
    const state = pages.get(selected);
    const items = (state.data?.items || []).filter(item => !deleted(item.id));
    $('ranking-items').replaceChildren(...items.map(row));
    $('ranking-refresh').disabled = state.busy;
    $('ranking-day').setAttribute('aria-pressed', String(selected === 'day'));
    $('ranking-week').setAttribute('aria-pressed', String(selected === 'week'));
    $('ranking-status').textContent = state.error || (state.busy ? '正在加载…' : items.length ? '' : '暂无上榜视频');
    let range = '';
    if (state.data) {
      const end = state.data.date;
      const start = new Date(end + 'T00:00:00Z');
      start.setUTCDate(start.getUTCDate() - 6);
      range = (selected === 'week' ? start.toISOString().slice(0,10) + ' — ' : '') + end + ' · 北京时间';
    }
    $('ranking-range').textContent = range;
  }

  async function load(period) {
    const state = pages.get(period);
    if (state.busy) return;
    state.busy = true; state.error = '';
    render();
    try {
      state.data = await request('/videos/ranking?period=' + period);
      state.loadedAt = Date.now();
    } catch (error) {
      state.error = (error.message || '榜单加载失败') + '，请点击刷新重试';
    } finally {
      state.busy = false;
      if (selected === period) render();
    }
  }

  $('ranking-refresh').onclick = () => selected && load(selected);
  $('ranking-day').onclick = () => { location.hash = 'ranking/day'; };
  $('ranking-week').onclick = () => { location.hash = 'ranking/week'; };
  return {
    open(period) {
      selected = period;
      if (!pages.has(period)) pages.set(period, {busy:false,scroll:0});
      const state = pages.get(period);
      render();
      window.scrollTo(0, state.scroll);
      if (!state.data || Date.now() - state.loadedAt >= 60000) void load(period);
    },
    leave() {
      if (selected) pages.get(selected).scroll = window.scrollY;
      selected = null;
    }
  };
}
