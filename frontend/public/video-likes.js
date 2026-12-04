const formatCount = n => n >= 10000 ? (n / 10000).toFixed(1).replace(/\.0$/, '') + '万' : String(n ?? '');
export function setupVideoLikes({active,signedIn,login,request,token,authError,accepted,favoriteChanged,seedFollow}) {
  const button = document.getElementById('video-like');
  const likeCount = document.getElementById('like-count');
  const status = document.getElementById('video-like-status');
  const star = document.getElementById('video-favorite');
  const favoriteCount = document.getElementById('favorite-count');
  const favoriteStatus = document.getElementById('video-favorite-status');
  const states = new Map();

  function render() {
    const video = active(), state = states.get(video?.id);
    button.disabled = !video || (signedIn() && (!state || state.loading || state.saving || state.missing));
    if (typeof state?.liked === 'boolean') button.setAttribute('aria-pressed',String(state.liked));
    else button.removeAttribute('aria-pressed');
    button.setAttribute('aria-label',state?.readError ? '重试读取点赞状态' : state?.liked ? '取消视频点赞' : '点赞视频');
    likeCount.textContent = formatCount(state?.count ?? video?.likeCount ?? '');
    status.textContent = state?.message || '';
    star.disabled = !video || (signedIn() && (!state || state.loading || state.favoriteSaving || state.missing));
    if (typeof state?.favorited === 'boolean') star.setAttribute('aria-pressed',String(state.favorited));
    else star.removeAttribute('aria-pressed');
    star.setAttribute('aria-label',state?.readError ? '重试读取收藏状态' : state?.favorited ? '取消视频收藏' : '收藏视频');
    favoriteCount.textContent = formatCount(state?.favoriteCount ?? video?.favoriteCount ?? '');
    favoriteStatus.textContent = state?.favoriteError || '';
  }

  async function show(videos) {
    const batch = [];
    if (signedIn()) {
      for (const video of videos) {
        if (states.has(video.id)) continue;
        const state = {loading:true,authorId:video.author.id};
        states.set(video.id,state);
        batch.push([video.id,state]);
      }
    }
    render();
    if (!batch.length) return;
    try {
      const ids = batch.map(([id]) => id).join(',');
      const data = await request('/videos/viewer-states?' + new URLSearchParams({videoIds:ids}));
      for (const [id,state] of batch) {
        const item = data.items.find(item => item.videoId === id);
        if (states.get(id) === state) seedFollow(state.authorId,item?.followingAuthor);
        if (item) { state.liked = item.liked; state.favorited = item.favorited; }
        else { state.missing = true; state.message = '视频已不可用'; }
      }
    } catch (err) {
      for (const [id,state] of batch) {
        if (states.get(id) === state) seedFollow(state.authorId,null);
        state.readError = true; state.message = '互动状态读取失败，点击爱心或星标重试';
      }
      if (states.get(batch[0][0]) === batch[0][1]) authError(err);
    } finally {
      for (const [,state] of batch) state.loading = false;
      render();
    }
  }

  button.onclick = async () => {
    const video = active();
    if (!video) return;
    if (!signedIn()) { login(); return; }
    const state = states.get(video.id);
    if (!state || state.loading || state.saving || state.missing) return;
    if (state.readError) {
      states.delete(video.id);
      await show([video]);
      return;
    }
    const before = state.count ?? video.likeCount, liked = !state.liked;
    state.saving = true; state.liked = liked; state.message = '';
    state.count = Math.max(0,before + (liked ? 1 : -1));
    render();
    try {
      const csrf = await token();
      if (states.get(video.id) !== state) return;
      state.operationId ??= crypto.randomUUID();
      await request('/videos/' + video.id + '/like',{
        method:liked ? 'PUT' : 'DELETE',
        headers:{'X-CSRF-Token':csrf,'X-Operation-Id':state.operationId}
      });
    } catch (err) {
      if (states.get(video.id) !== state) return;
      state.liked = !liked; state.count = before;
      state.message = (liked ? '点赞失败' : '取消点赞失败') + '，点爱心重试';
      authError(err);
      return;
    } finally {
      state.saving = false; render();
    }
    if (states.get(video.id) === state) {
      delete state.operationId;
      accepted(video,liked);
    }
  };
  star.onclick = async () => {
    const video = active();
    if (!video) return;
    if (!signedIn()) { login(); return; }
    const state = states.get(video.id);
    if (!state || state.loading || state.favoriteSaving || state.missing) return;
    if (state.readError) {
      states.delete(video.id);
      await show([video]);
      return;
    }
    const favorited = !state.favorited;
    // 收藏数就地增减，避免点完还是旧数字。
    const beforeFavorite = state.favoriteCount ?? video.favoriteCount ?? 0;
    state.favorited = favorited;
    state.favoriteCount = Math.max(0, beforeFavorite + (favorited ? 1 : -1));
    video.favoriteCount = state.favoriteCount;
    state.favoriteSaving = true; state.favoriteError = '';
    render();
    try {
      const csrf = await token();
      if (states.get(video.id) !== state) return;
      await request('/videos/' + video.id + '/favorite',{
        method:favorited ? 'PUT' : 'DELETE', headers:{'X-CSRF-Token':csrf}
      });
    } catch (err) {
      if (states.get(video.id) !== state) return;
      state.favorited = !favorited;
      state.favoriteCount = beforeFavorite;
      video.favoriteCount = beforeFavorite;
      state.favoriteError = err.status === 404 ? '视频已不可用' : '收藏状态保存失败，点星标重试';
      if (err.status === 404) {
        state.missing = true;
        favoriteChanged(video,false);
      }
      authError(err);
      return;
    } finally {
      state.favoriteSaving = false;
      render();
    }
    if (states.get(video.id) === state) favoriteChanged(video,favorited);
  };
  return {show,render,reset:() => states.clear()};
}
