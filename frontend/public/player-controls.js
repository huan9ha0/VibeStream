// 播放器自定义控制条：进度条 / 播放暂停 / 时间 / 全屏
const $ = s => document.getElementById(s);
const video = $('video');
const fill = $('fill');
const timeEl = $('time');
const playBtn = $('play');
const progress = $('progress');

const fmt = s => { s = Math.floor(s) || 0; return String(Math.floor(s / 60)).padStart(2, '0') + ':' + String(s % 60).padStart(2, '0'); };
const playIcon = '<svg viewBox="0 0 24 24" fill="currentColor"><path d="M8 5v14l11-7z"/></svg>';
const pauseIcon = '<svg viewBox="0 0 24 24" fill="currentColor"><path d="M6 5h4v14H6zM14 5h4v14h-4z"/></svg>';

video.addEventListener('loadedmetadata', () => { timeEl.textContent = '00:00 / ' + fmt(video.duration); });
video.addEventListener('timeupdate', () => {
  if (video.duration) {
    fill.style.width = (video.currentTime / video.duration * 100) + '%';
    progress.setAttribute('aria-valuenow', String(Math.round(video.currentTime / video.duration * 100)));
    timeEl.textContent = fmt(video.currentTime) + ' / ' + fmt(video.duration);
  }
});
video.addEventListener('play', () => { playBtn.innerHTML = pauseIcon; });
video.addEventListener('pause', () => { playBtn.innerHTML = playIcon; });

playBtn.addEventListener('click', () => { video.paused ? video.play().catch(() => {}) : video.pause(); });
// 点画面本身也能播放/暂停（控制条、右侧互动栏都在视频上层，不会触发）。
video.addEventListener('click', () => { video.paused ? video.play().catch(() => {}) : video.pause(); });
progress.addEventListener('click', e => {
  const r = progress.getBoundingClientRect();
  if (video.duration) video.currentTime = (e.clientX - r.left) / r.width * video.duration;
});
// ---------- 音量 ----------
const volumeBtn = $('volume'), volumeRange = $('volume-range');
const volMuted = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M11 5 6.5 9H3v6h3.5L11 19V5Z"/><path d="m16 9 5 6M21 9l-5 6"/></svg>';
const volLow = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M11 5 6.5 9H3v6h3.5L11 19V5Z"/><path d="M15.5 9.5a3.5 3.5 0 0 1 0 5"/></svg>';
const volHigh = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M11 5 6.5 9H3v6h3.5L11 19V5Z"/><path d="M15.5 9.5a3.5 3.5 0 0 1 0 5"/><path d="M18.5 6.5a7 7 0 0 1 0 11"/></svg>';

function syncVolume() {
  const muted = video.muted || video.volume === 0;
  const level = muted ? 0 : video.volume;
  volumeBtn.innerHTML = muted ? volMuted : level < 0.5 ? volLow : volHigh;
  volumeBtn.classList.toggle('muted', muted);
  volumeBtn.setAttribute('aria-label', muted ? '取消静音' : '静音');
  volumeRange.value = muted ? 0 : Math.round(video.volume * 100);
}
video.addEventListener('volumechange', syncVolume);
volumeBtn.addEventListener('click', () => {
  // 从静音恢复时，若音量被拖到 0 也要给一个可听的值。
  if (video.muted || video.volume === 0) { video.muted = false; if (video.volume === 0) video.volume = 1; }
  else video.muted = true;
  syncVolume();
});
volumeRange.addEventListener('input', () => {
  const value = Number(volumeRange.value) / 100;
  video.volume = value;
  video.muted = value === 0;
  syncVolume();
});
syncVolume();

$('fullscreen').addEventListener('click', () => {
  if (document.fullscreenElement) document.exitFullscreen();
  else if (video.closest('.stage').requestFullscreen) video.closest('.stage').requestFullscreen().catch(() => {});
});

progress.addEventListener('keydown', e => {
  if (!['ArrowLeft','ArrowRight','Home','End'].includes(e.key) || !Number.isFinite(video.duration)) return;
  e.preventDefault(); e.stopPropagation();
  video.currentTime = e.key === 'Home' ? 0 : e.key === 'End' ? video.duration : Math.max(0, Math.min(video.duration, video.currentTime + (e.key === 'ArrowRight' ? 5 : -5)));
});
video.addEventListener('emptied', () => { fill.style.width = '0%'; progress.setAttribute('aria-valuenow','0'); timeEl.textContent = '00:00 / 00:00'; });
