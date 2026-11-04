export function setupVideoLikes({active,signedIn,login,request,token,authError,accepted}) {
  const button = document.getElementById('video-like');
  const status = document.getElementById('video-like-status');
  const states = new Map();

  function render() {
    const video = active(), state = states.get(video?.id);
    button.disabled = !video || (signedIn() && (!state || state.loading || state.saving || state.missing));
    if (typeof state?.liked === 'boolean') button.setAttribute('aria-pressed',String(state.liked));
    else button.removeAttribute('aria-pressed');
    button.setAttribute('aria-label',state?.readError ? '重试读取点赞状态' : state?.liked ? '取消视频点赞' : '点赞视频');
    button.textContent = (state?.liked ? '♥ ' : '♡ ') + (state?.count ?? video?.likeCount ?? '');
    status.textContent = state?.message || '';
  }

  async function show(videos) {
    const batch = [];
    if (signedIn()) {
      for (const video of videos) {
        if (states.has(video.id)) continue;
        const state = {loading:true};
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
        if (item) state.liked = item.liked;
        else { state.missing = true; state.message = '视频已不可用'; }
      }
    } catch (err) {
      for (const [,state] of batch) {
        state.readError = true; state.message = '点赞状态读取失败，点爱心重试';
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
  return {show,render,reset:() => states.clear()};
}
