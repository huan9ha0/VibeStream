import {uploadMultipart} from './multipart-upload.js';
const $ = id => document.getElementById(id);
const maxBytes = 100 * 1024 * 1024;

function upload(file, credentials, onProgress) {
  return new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    xhr.open('PUT', credentials.url);
    xhr.withCredentials = false;
    for (const [name, value] of Object.entries(credentials.headers)) xhr.setRequestHeader(name, value);
    xhr.timeout = 300000;
    xhr.upload.onprogress = e => {
      if (e.lengthComputable) onProgress(Math.floor(100 * e.loaded / e.total));
    };
    xhr.onload = () => {
      if (xhr.status >= 200 && xhr.status < 300) resolve(xhr.getResponseHeader('ETag'));
      else reject(new Error('文件上传失败，请重试获取新的上传地址'));
    };
    xhr.onerror = xhr.ontimeout = xhr.onabort = () => reject(new Error('上传未确认，请重试'));
    xhr.send(file);
  });
}

export function setupSubmission({ownerId, login, token, authError, createTask, submitTask, multipart, accepted}) {
  let file, url, attempt, ready = false, busy = false;
  const preview = $('post-preview'), form = $('post-form'), status = $('post-status');
  function buttons() {
    $('post-send').disabled = busy || !ready || !$('post-caption').value.trim();
    $('post-send').textContent = busy ? '提交中…' : attempt ? '重试投稿' : '提交投稿';
    for (const id of ['post-file','post-clear','nav-feed','nav-me']) $(id).disabled = busy;
    $('post-caption').disabled = busy || Boolean(attempt?.submittedCaption);
  }
  function clear() {
    preview.onloadedmetadata = preview.onerror = null;
    preview.pause(); preview.removeAttribute('src'); preview.load(); preview.hidden = true;
    if (url) URL.revokeObjectURL(url);
    url = attempt = file = null; ready = false;
    $('post-progress').hidden = true; status.textContent = '';
    buttons();
  }
  function showPost(show) {
    $('submission').hidden = !show;

    if (show) $('submitted-note').hidden = true;
    else preview.pause();
  }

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
      status.textContent = ready ? '已选择视频，可以预览后投稿。' : '视频时长须在 60 秒以内';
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
    const owner = ownerId();
    if (!owner) { login(); status.textContent = '登录后可继续投稿'; return; }
    if (attempt?.owner !== owner) attempt = null;
    attempt ??= {owner, requestId:crypto.randomUUID(), taskId:null, uploaded:false, submittedCaption:null};
    const current = attempt;
    const checkOwner = () => {
      if (ownerId() !== owner) throw new Error('登录账号已变化，请重新提交');
    };
    busy = true; buttons(); preview.pause();
    try {
      const csrf = await token();
      checkOwner();
      if (!current.uploaded) {
        status.textContent = '正在获取上传地址…';
        const task = await createTask({requestId:current.requestId, fileName:file.name, sizeBytes:file.size}, csrf);
        checkOwner();
        current.taskId = task.taskId;
        if (task.status === 'UPLOADING') {
          const progress = $('post-progress');
          progress.hidden = false; progress.value = 0;
          status.textContent = '上传中 0%';
          const onProgress = percent => {
            progress.value = percent;
            status.textContent = percent < 100 ? '上传中 ' + percent + '%' : '正在确认文件上传…';
          };
          if (task.upload.mode === 'MULTIPART') {
            await uploadMultipart(file, task, csrf, multipart, upload, checkOwner, onProgress,
              () => { status.textContent = '分片已上传，正在合并…'; });
          } else {
            await upload(file, task.upload, onProgress);
          }
          progress.value = 100;
        }
        current.uploaded = true;
      }
      checkOwner();
      current.submittedCaption ??= caption;
      status.textContent = '正在提交投稿…';
      await submitTask(current.taskId, current.submittedCaption, csrf);
      form.reset(); clear();
      accepted();
    } catch (err) {
      if (err.status >= 400 && err.status < 500) current.submittedCaption = null;
      if (['UPLOAD_TASK_EXPIRED','UPLOAD_TASK_CANCELLED','UPLOAD_TASK_NOT_FOUND','SUBMISSION_NOT_SUPPORTED','MULTIPART_UPLOAD_GONE'].includes(err.code)) {
        attempt = null;
      } else if (err.code === 'UPLOAD_NOT_COMPLETE' || err.code === 'MEDIA_INVALID') {
        current.uploaded = false;
      }
      authError(err);
      status.textContent = current.submittedCaption
        ? '提交结果未确认，请用原文案重试。'
        : (err.message || '投稿失败，请重试');
    } finally { busy = false; buttons(); }
  };
  return {show:showPost, busy:() => busy};
}
