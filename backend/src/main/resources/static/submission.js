const $ = id => document.getElementById(id);
const maxBytes = 100 * 1024 * 1024;

function upload(file,token,onProgress) {
  return new Promise((resolve,reject) => {
    const xhr = new XMLHttpRequest(), form = new FormData();
    form.append('purpose','VIDEO'); form.append('file',file);
    xhr.open('POST','/api/v1/media/uploads');
    xhr.setRequestHeader('X-CSRF-Token',token);
    xhr.timeout = 300000;
    xhr.upload.onprogress = e => { if (e.lengthComputable) onProgress(Math.floor(100*e.loaded/e.total)); };
    xhr.upload.onload = () => onProgress(100);
    xhr.onload = () => {
      let body;
      try { body = JSON.parse(xhr.responseText); } catch { /* 服务端或代理可能返回非 JSON */ }
      if (xhr.status === 201 && body?.data?.fileId) resolve(body.data.fileId);
      else reject(Object.assign(new Error(body?.message || (xhr.status === 413 ? '视频不能超过 100 MiB' : '视频上传失败')),
        {status:xhr.status,code:body?.code}));
    };
    xhr.onerror = xhr.ontimeout = () => reject(new Error('上传结果未确认，请手动重试'));
    xhr.send(form);
  });
}

export function setupSubmission({signedIn,login,token,authError,publish}) {
  let file, url, fileId, ready = false, busy = false, resumePlayer = false;
  const preview = $('post-preview'), form = $('post-form'), status = $('post-status');
  function buttons() {
    $('post-send').disabled = busy || !ready || !$('post-caption').value.trim();
    $('post-send').textContent = busy ? '发布中…' : fileId ? '重试发布' : '发布作品';
    for (const id of ['post-file','post-caption','post-clear','nav-feed']) $(id).disabled = busy;
  }
  function clear() {
    preview.onloadedmetadata = preview.onerror = null;
    preview.pause(); preview.removeAttribute('src'); preview.load(); preview.hidden = true;
    if (url) URL.revokeObjectURL(url);
    url = fileId = file = null; ready = false;
    $('post-progress').hidden = true; status.textContent = '';
    buttons();
  }
  function showPost(show) {
    if (busy) return;
    $('submission').hidden = !show;
    $('feed-screen').hidden = show;
    $('nav-feed').setAttribute('aria-pressed',String(!show));
    $('nav-post').setAttribute('aria-pressed',String(show));
    if (show) {
      resumePlayer = !$('video').paused;
      $('video').pause();
    } else {
      preview.pause();
      if (resumePlayer) $('video').play().catch(()=>{});
    }
  }
  $('nav-post').onclick = () => { if ($('submission').hidden) showPost(true); };
  $('nav-feed').onclick = () => { if (!$('submission').hidden) showPost(false); };
  $('post-file').onchange = event => {
    const selected = event.target.files[0]; clear();
    if (!selected) return;
    if (!/\.mp4$/i.test(selected.name) || !selected.size || selected.size > maxBytes) {
      status.textContent = '请选择不超过 100 MiB 的非空 MP4 文件'; return;
    }
    file = selected; url = URL.createObjectURL(file); preview.hidden = false;
    status.textContent = '正在读取预览…';
    preview.onloadedmetadata = () => {
      if (file !== selected) return;
      ready = Number.isFinite(preview.duration) && preview.duration > 0 && preview.duration <= 60;
      status.textContent = ready ? '已选择视频，可以预览后发布。' : '视频时长须在 60 秒以内';
      buttons();
    };
    preview.onerror = () => {
      if (file !== selected) return;
      ready = false; status.textContent = '浏览器无法播放这个文件，请换一个 MP4 视频'; buttons();
    };
    preview.src = url;
  };
  $('post-caption').oninput = buttons;
  $('post-clear').onclick = () => { form.reset(); clear(); };
  form.onsubmit = async event => {
    event.preventDefault();
    if (busy || !ready) return;
    const caption = $('post-caption').value.trim();
    if (!caption || [...caption].length > 300) { status.textContent = '文案须为 1 至 300 个字符'; return; }
    if (!signedIn()) { login(); status.textContent = '登录后再点发布，视频和文案会保留。'; return; }
    busy = true; buttons(); preview.pause();
    try {
      const csrf = await token();
      if (!fileId) {
        const progress = $('post-progress');
        progress.hidden = false; progress.value = 0; status.textContent = '上传中 0%';
        fileId = await upload(file,csrf,percent => {
          progress.value = percent;
          status.textContent = percent < 100 ? '上传中 '+percent+'%' : '文件已发送，正在校验和保存…';
        });
      }
      status.textContent = '正在发布作品…';
      await publish(fileId,caption,csrf);
      status.textContent = '发布成功，正在返回推荐页';
      window.location.replace('/index.html?published=1');
    } catch (err) {
      if (err.code === 'MEDIA_EXPIRED' || err.code === 'MEDIA_NOT_FOUND') fileId = null;
      authError(err);
      status.textContent = err.code === 'MEDIA_ALREADY_PUBLISHED' ? '这个文件已经发布，请返回推荐页查看，或选择其他视频。'
        : (fileId ? '文件已保留，可重试发布。' : '') + (err.message || '发布失败，请重试');
    } finally { busy = false; buttons(); }
  };
}
