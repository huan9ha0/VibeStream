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
  let file, url, attempt, sha256, ready = false, busy = false, generation = 0, worker;
  let currentOwner = ownerId() ? String(ownerId()) : null;
  const preview = $('post-preview'), form = $('post-form'), status = $('post-status');
  const resume = $('post-resume'), captionInput = $('post-caption');
  const account = () => ownerId() ? String(ownerId()) : null;
  const storageKey = owner => 'vibestream:submission:v1:' + owner;

  function loadDraft(owner) {
    if (!owner) return null;
    try {
      const value = JSON.parse(sessionStorage.getItem(storageKey(owner)) || 'null');
      if (!value) return null;
      if (value.owner !== owner || !/^[a-f0-9-]{36}$/i.test(value.requestId)
          || typeof value.fileName !== 'string' || value.fileName.length > 255
          || !Number.isSafeInteger(value.sizeBytes) || value.sizeBytes < 1 || value.sizeBytes > maxBytes
          || !/^[a-f0-9]{64}$/.test(value.sha256) || typeof value.caption !== 'string'
          || typeof value.uploaded !== 'boolean'
          || (value.taskId !== null && !/^[1-9][0-9]*$/.test(value.taskId))
          || (value.submittedCaption !== null && typeof value.submittedCaption !== 'string')
          || (value.uploaded && !value.taskId)) {
        sessionStorage.removeItem(storageKey(owner));
        return null;
      }
      return value;
    } catch {
      resume.textContent = '浏览器暂时无法保存投稿进度，刷新后可能需要重新上传';
      return null;
    }
  }

  function saveDraft() {
    if (!attempt || attempt.owner !== account()) return;
    attempt.caption = captionInput.value;
    try { sessionStorage.setItem(storageKey(attempt.owner), JSON.stringify(attempt)); }
    catch { resume.textContent = '浏览器暂时无法保存投稿进度，刷新后可能需要重新上传'; }
  }

  function forgetDraft() {
    if (attempt) {
      try { sessionStorage.removeItem(storageKey(attempt.owner)); }
      catch { /* 本次操作仍可继续。 */ }
    }
    attempt = null;
    resume.textContent = '';
  }

  function buttons() {
    $('post-send').disabled = busy || !ready || !captionInput.value.trim();
    $('post-send').textContent = busy ? '提交中…' : attempt ? '继续投稿' : '提交投稿';
    for (const id of ['post-file','post-clear','nav-feed','nav-me']) $(id).disabled = busy;
    captionInput.disabled = busy || Boolean(attempt?.submittedCaption);
  }

  function clearPreview() {
    generation++;
    worker?.terminate(); worker = null;
    preview.onloadedmetadata = preview.onerror = null;
    preview.pause(); preview.removeAttribute('src'); preview.load(); preview.hidden = true;
    if (url) URL.revokeObjectURL(url);
    url = file = sha256 = null; ready = false;
    $('post-progress').hidden = true;
    status.textContent = '';
    buttons();
  }

  function restoreHint() {
    if (!attempt) return;
    captionInput.value = attempt.submittedCaption ?? attempt.caption;
    resume.textContent = '有未完成的投稿：' + attempt.fileName + '。请重新选择原文件继续，或点“清空”开始新投稿。';
    buttons();
  }

  function authChanged() {
    const nextOwner = account();
    if (nextOwner === currentOwner) return;
    const guestFile = !currentOwner && file && !busy;
    currentOwner = nextOwner;
    const draft = loadDraft(nextOwner);
    if (!guestFile || draft) {
      clearPreview();
      captionInput.value = '';
      $('post-file').value = '';
    }
    busy = false;
    attempt = draft;
    if (!draft) resume.textContent = '';
    restoreHint();
    buttons();
  }

  function showPost(show) {
    authChanged();
    $('submission').hidden = !show;
    if (show) {
      $('submitted-note').hidden = true;
      if (!file) restoreHint();
    } else preview.pause();
  }

  $('post-file').onchange = event => {
    const selected = event.target.files[0];
    clearPreview();
    if (!selected) { restoreHint(); return; }
    if (!/\.mp4$/i.test(selected.name) || !selected.size || selected.size > maxBytes) {
      status.textContent = '请选择不超过 100 MiB 的非空 MP4 文件'; return;
    }
    if (attempt && (selected.name !== attempt.fileName || selected.size !== attempt.sizeBytes)) {
      status.textContent = '文件与原投稿不一致，请选择原文件；开始新投稿请先点“清空”'; return;
    }
    const version = generation;
    file = selected;
    url = URL.createObjectURL(file);
    preview.hidden = false;
    let metadataReady = false;
    function updateReady() {
      if (version !== generation || file !== selected) return;
      ready = metadataReady && Boolean(sha256);
      if (ready) status.textContent = attempt ? '文件校验一致，可以继续投稿' : '已选择视频，可以预览后投稿';
      buttons();
    }
    status.textContent = '正在校验文件并读取预览…';
    preview.onloadedmetadata = () => {
      if (version !== generation) return;
      metadataReady = Number.isFinite(preview.duration) && preview.duration > 0 && preview.duration <= 60;
      if (!metadataReady) status.textContent = '视频时长须在 60 秒以内';
      updateReady();
    };
    preview.onerror = () => {
      if (version !== generation) return;
      metadataReady = ready = false;
      status.textContent = '浏览器无法播放这个文件，请换一个 MP4 视频';
      buttons();
    };
    preview.src = url;
    try {
      worker = new Worker(new URL('./file-hash-worker.js', import.meta.url));
      worker.onmessage = event => {
        if (version !== generation) return;
        worker.terminate(); worker = null;
        const result = event.data;
        if (result.error || !/^[a-f0-9]{64}$/.test(result.sha256)) {
          status.textContent = result.error || '文件校验失败，请重新选择'; return;
        }
        if (attempt && attempt.sha256 !== result.sha256) {
          status.textContent = '文件内容与原投稿不一致，请重新选择原文件'; return;
        }
        sha256 = result.sha256;
        updateReady();
      };
      worker.onerror = () => {
        if (version !== generation) return;
        worker.terminate(); worker = null;
        status.textContent = '文件校验失败，请重新选择';
      };
      worker.postMessage(selected);
    } catch {
      status.textContent = '无法校验文件，请使用支持文件校验的浏览器重试';
    }
  };

  captionInput.oninput = () => { saveDraft(); buttons(); };
  $('post-clear').onclick = () => {
    forgetDraft(); form.reset(); clearPreview();
  };
  form.onsubmit = async event => {
    event.preventDefault();
    if (busy || !ready) return;
    const caption = captionInput.value.trim();
    if (!caption || [...caption].length > 300) { status.textContent = '文案须为 1 至 300 个字符'; return; }
    const owner = account();
    if (!owner) { login(); status.textContent = '登录后可继续投稿'; return; }
    if (currentOwner !== owner) { authChanged(); return; }
    attempt ??= {
      owner, requestId:crypto.randomUUID(), taskId:null, uploaded:false, submittedCaption:null,
      fileName:file.name, sizeBytes:file.size, sha256, caption
    };
    const current = attempt;
    const version = generation;
    const checkOwner = () => {
      if (account() !== owner || version !== generation) throw new Error('登录账号或文件已变化，请重新提交');
    };
    busy = true; buttons(); preview.pause();
    saveDraft();
    try {
      const csrf = await token();
      checkOwner();
      if (!current.uploaded) {
        status.textContent = '正在获取上传地址…';
        const task = await createTask({requestId:current.requestId, fileName:file.name, sizeBytes:file.size}, csrf);
        checkOwner();
        current.taskId = task.taskId;
        saveDraft();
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
        checkOwner();
        current.uploaded = true;
        saveDraft();
      }
      checkOwner();
      current.submittedCaption ??= caption;
      saveDraft();
      status.textContent = '正在提交投稿…';
      await submitTask(current.taskId, current.submittedCaption, csrf);
      checkOwner();
      busy = false;
      forgetDraft(); form.reset(); clearPreview();
      accepted();
    } catch (err) {
      if (account() !== owner || version !== generation) return;
      if (err.status >= 400 && err.status < 500) current.submittedCaption = null;
      if (['UPLOAD_TASK_EXPIRED','UPLOAD_TASK_CANCELLED','UPLOAD_TASK_NOT_FOUND','SUBMISSION_NOT_SUPPORTED','MULTIPART_UPLOAD_GONE'].includes(err.code)) {
        forgetDraft();
      } else {
        if (err.code === 'UPLOAD_NOT_COMPLETE' || err.code === 'MEDIA_INVALID') current.uploaded = false;
        saveDraft();
      }
      status.textContent = current.submittedCaption ? '提交结果未确认，请用原文案重试' : (err.message || '投稿失败，请重试');
      authError(err);
    } finally {
      if (account() === owner && version === generation) { busy = false; buttons(); }
    }
  };

  attempt = loadDraft(currentOwner);
  restoreHint();
  return {show:showPost, busy:() => busy, authChanged};
}
