import {uploadMultipart} from './multipart-upload.js';
const $ = id => document.getElementById(id);
// 与后端一致：60 秒 × 8 Mbps ≈ 60 MiB，写 100 MiB 会让用户传了也被拒。
const maxBytes = 60 * 1024 * 1024;
// 与后端 storage.max-video-bitrate 默认值一致。留 5% 余量：
// 浏览器算的是整文件码率，后端优先用视频轨码率，两者会有小幅差异。
const maxBitrate = 8_000_000;
const bitrateTolerance = 1.05;
const maxCaptionLength = 300;
const formatSize = new Intl.NumberFormat('zh-CN', {maximumFractionDigits:2});

let currentXhr = null;

function upload(file, credentials, onProgress) {
  return new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    currentXhr = xhr;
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
    xhr.onloadend = () => { if (currentXhr === xhr) currentXhr = null; };
    xhr.send(file);
  });
}

export function setupSubmission({ownerId, login, token, authError, createTask, submitTask, multipart, accepted}) {
  let file, url, attempt, sha256, ready = false, busy = false, generation = 0, worker;
  // 选完文件就开始传：uploading 是"正在传"，uploadPromise 是这次传输的句柄。
  let uploading = false, uploadPromise = null;
  let currentOwner = ownerId() ? String(ownerId()) : null;
  const preview = $('post-preview'), form = $('post-form'), status = $('post-status');
  const resume = $('post-resume'), captionInput = $('post-caption');
  const progress = $('post-progress');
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
    const captionLength = [...captionInput.value.trim()].length;
    const count = $('post-caption-count');
    count.textContent = captionLength + ' / ' + maxCaptionLength;
    count.className = captionLength > maxCaptionLength ? 'over-limit' : '';
    $('post-send').disabled = busy || !ready || captionLength === 0 || captionLength > maxCaptionLength;
    $('post-send').textContent = busy ? '提交中…' : '提交投稿';
    $('post-file-name').textContent = file?.name ?? attempt?.fileName ?? '添加视频';
    $('post-picker-label').textContent = file ? '重选视频' : '选择视频';
    const size = file?.size ?? attempt?.sizeBytes;
    const meta = $('post-file-meta');
    meta.hidden = !size;
    meta.textContent = size ? formatSize.format(size / 1024 ** 2) + ' MiB' : '';
    for (const id of ['post-file', 'post-clear', 'nav-feed', 'nav-me']) $(id).disabled = busy;
    captionInput.disabled = busy || Boolean(attempt?.submittedCaption);
  }

  function clearPreview() {
    generation++;
    // 中断正在进行的上传，避免旧文件的请求继续占用带宽。
    currentXhr?.abort(); currentXhr = null;
    uploadPromise = null; uploading = false; busy = false;
    worker?.terminate(); worker = null;
    preview.onloadedmetadata = preview.onerror = null;
    preview.pause(); preview.removeAttribute('src'); preview.load(); preview.hidden = true;
    preview.className = '';
    if (url) URL.revokeObjectURL(url);
    url = file = sha256 = null; ready = false;
    progress.hidden = true; progress.value = 0;
    status.textContent = '';
    buttons();
  }

  function restoreHint() {
    if (!attempt) { buttons(); return; }
    captionInput.value = attempt.submittedCaption ?? attempt.caption;
    resume.textContent = '有未完成的投稿：' + attempt.fileName
      + (attempt.uploaded ? '（视频已上传）' : '') + '。请重新选择原文件继续，或点“清空”开始新投稿。';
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
    // 游客选完文件再登录：登录成功就补上这次自动上传。
    if (show && file && ready && !attempt?.uploaded) startUpload();
  }

  // 选完文件后自动开传：文案在传的同时写，点“提交投稿”才真正发布。
  function startUpload() {
    if (!file || !ready || !sha256 || uploading || attempt?.uploaded) return null;
    const owner = account();
    if (!owner) return null; // 未登录：等点提交时再引导登录
    const version = generation;
    attempt ??= {
      owner, requestId:crypto.randomUUID(), taskId:null, uploaded:false, submittedCaption:null,
      fileName:file.name, sizeBytes:file.size, sha256, caption:captionInput.value
    };
    const current = attempt;
    uploading = true;
    buttons();
    const checkOwner = () => {
      if (account() !== owner || version !== generation) throw new Error('登录账号或文件已变化，请重新提交');
    };
    uploadPromise = (async () => {
      try {
        const csrf = await token();
        checkOwner();
        const task = await createTask(
          {requestId:current.requestId, fileName:current.fileName, sizeBytes:current.sizeBytes}, csrf);
        checkOwner();
        current.taskId = task.taskId;
        saveDraft();
        if (task.status === 'UPLOADING') {
          progress.hidden = false; progress.value = 0;
          const onProgress = percent => {
            if (version !== generation) return;
            progress.value = percent;
            status.textContent = percent < 100
              ? '上传中 ' + percent + '%（可以先写文案）'
              : '正在确认文件上传…';
          };
          if (task.upload.mode === 'MULTIPART') {
            await uploadMultipart(file, task, csrf, multipart, upload, checkOwner, onProgress,
              () => { if (version === generation) status.textContent = '分片已上传，正在合并…'; });
          } else {
            await upload(file, task.upload, onProgress);
          }
          progress.value = 100;
        }
        checkOwner();
        current.uploaded = true;
        saveDraft();
        status.textContent = '视频已上传，可以提交投稿。';
      } catch (err) {
        if (version === generation) {
          if (err.code === 'UPLOAD_NOT_COMPLETE' || err.code === 'MEDIA_INVALID') current.uploaded = false;
          status.textContent = (err.message || '上传失败') + '（点“提交投稿”可重试）';
          authError(err);
        }
        throw err;
      } finally {
        if (version === generation) { uploading = false; buttons(); }
      }
    })();
    // 后台传输，不阻塞页面；提交时会 await 这个句柄。
    uploadPromise.catch(() => {});
    return uploadPromise;
  }

  $('post-file').onchange = event => {
    const selected = event.target.files[0];
    clearPreview();
    if (!selected) { restoreHint(); return; }
    if (!/\.mp4$/i.test(selected.name) || !selected.size || selected.size > maxBytes) {
      status.textContent = '请选择不超过 60 MiB 的非空 MP4 文件'; return;
    }
    if (attempt && (selected.name !== attempt.fileName || selected.size !== attempt.sizeBytes)) {
      status.textContent = '文件与原投稿不一致，请选择原文件；开始新投稿请先点“清空”'; return;
    }
    const version = generation;
    file = selected;
    buttons();
    url = URL.createObjectURL(file);
    preview.hidden = false;
    let metadataReady = false;
    function updateReady() {
      if (version !== generation || file !== selected) return;
      ready = metadataReady && Boolean(sha256);
      if (ready) {
        if (attempt) resume.textContent = '';
        if (attempt?.uploaded) {
          progress.hidden = false;
          progress.value = 100;
          status.textContent = '视频已上传，可以继续投稿。';
        } else {
          status.textContent = account() ? '正在开始上传…' : '视频已就绪，登录后可继续投稿';
          startUpload();
        }
      }
      buttons();
    }
    status.textContent = '正在校验文件并读取预览…';
    preview.onloadedmetadata = () => {
      if (version !== generation) return;
      const duration = preview.duration;
      if (preview.videoWidth >= preview.videoHeight) preview.className = 'post-landscape';
      if (!Number.isFinite(duration) || duration <= 0 || duration > 60) {
        status.textContent = '视频时长须在 60 秒以内';
        buttons();
        return;
      }
      // 码率预检：不用等传完 60MB 才被后端拒绝。
      const bitrate = selected.size * 8 / duration;
      if (bitrate > maxBitrate * bitrateTolerance) {
        status.textContent = '视频码率约 ' + (bitrate / 1e6).toFixed(1)
          + ' Mbps，超过 8 Mbps 上限，请压缩后再上传';
        buttons();
        return;
      }
      metadataReady = true;
      updateReady();
    };
    preview.onerror = () => {
      if (version !== generation) return;
      metadataReady = ready = false;
      preview.hidden = true;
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
    if (!caption || [...caption].length > maxCaptionLength) { status.textContent = '文案须为 1 至 300 个字符'; return; }
    const owner = account();
    if (!owner) { login(); status.textContent = '登录后可继续投稿'; return; }
    if (currentOwner !== owner) { authChanged(); return; }
    const version = generation;
    const checkOwner = () => {
      if (account() !== owner || version !== generation) throw new Error('登录账号或文件已变化，请重新提交');
    };
    busy = true; buttons(); preview.pause();
    try {
      // 若选完文件就自动开传了，这里只等它结束；失败则重试一次。
      if (!attempt?.uploaded) {
        if (uploadPromise) { try { await uploadPromise; } catch { /* 下面重试 */ } }
        if (!attempt?.uploaded) {
          status.textContent = '正在上传视频…';
          const pending = startUpload();
          if (pending) await pending;
        }
      }
      if (!attempt?.uploaded) throw new Error('视频尚未上传完成，请重试');
      checkOwner();
      const current = attempt;
      saveDraft();
      status.textContent = '正在提交投稿…';
      await submitTask(current.taskId, caption, await token());
      checkOwner();
      busy = false;
      forgetDraft(); form.reset(); clearPreview();
      accepted();
    } catch (err) {
      if (account() !== owner || version !== generation) return;
      if (attempt && err.status >= 400 && err.status < 500) attempt.submittedCaption = null;
      if (['UPLOAD_TASK_EXPIRED','UPLOAD_TASK_CANCELLED','UPLOAD_TASK_NOT_FOUND','SUBMISSION_NOT_SUPPORTED','MULTIPART_UPLOAD_GONE'].includes(err.code)) {
        forgetDraft();
      } else if (attempt) {
        if (err.code === 'UPLOAD_NOT_COMPLETE' || err.code === 'MEDIA_INVALID') attempt.uploaded = false;
        saveDraft();
      }
      status.textContent = err.message || '投稿失败，请重试';
      authError(err);
    } finally {
      if (account() === owner && version === generation) { busy = false; buttons(); }
    }
  };

  attempt = loadDraft(currentOwner);
  restoreHint();
  return {show:showPost, busy:() => busy, authChanged};
}
