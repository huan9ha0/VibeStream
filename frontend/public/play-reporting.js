export function setupPlayReporting({player, request, token, invalidateToken, authVersion, now = () => performance.now()}) {
  const requiredSeconds = 3;
  let viewing, previous;

  function reset() { previous = null; }

  async function submit(view) {
    const version = authVersion();
    try {
      for (let attempt = 0; attempt < 2; attempt++) {
        const csrf = await token();
        if (version !== authVersion()) return;
        try {
          await request('/videos/' + encodeURIComponent(view.id) + '/plays', {
            method:'POST', headers:{'X-CSRF-Token':csrf}, keepalive:true
          }, 204);
          return;
        } catch (error) {
          // 只有明确被 CSRF 拦截、尚未计数的请求可以补一次凭证后重发。
          if (error.code !== 'CSRF_INVALID' || attempt !== 0 || version !== authVersion()) throw error;
          invalidateToken();
        }
      }
    } catch (error) {
      console.debug('播放上报未确认', error.code || error.name);
    }
  }

  function sample() {
    if (!viewing || viewing.attempted || player.paused || player.seeking || player.ended
        || document.hidden || player.readyState < 3) {
      reset();
      return;
    }
    const current = {wall:now(), media:player.currentTime};
    if (previous) {
      const wallSeconds = Math.max(0, (current.wall - previous.wall) / 1000);
      const mediaSeconds = Math.max(0, (current.media - previous.media) / player.playbackRate);
      // 跳跃、循环回到起点和长时间未收到播放事件，都不能一次补算大量观看时间。
      viewing.seconds += Math.min(wallSeconds, mediaSeconds, 1);
    }
    previous = current;
    if (viewing.seconds >= requiredSeconds) {
      viewing.attempted = true;
      void submit(viewing);
    }
  }

  player.addEventListener('playing', sample);
  player.addEventListener('timeupdate', sample);
  for (const event of ['pause','waiting','stalled','seeking','seeked','emptied','error','ratechange']) {
    player.addEventListener(event, reset);
  }
  document.addEventListener('visibilitychange', reset);
  window.addEventListener('pagehide', reset);
  window.addEventListener('pageshow', reset);

  return {
    start(id) { viewing = {id,seconds:0,attempted:false}; reset(); },
    stop() { viewing = null; reset(); }
  };
}
