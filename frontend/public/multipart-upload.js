export async function uploadMultipart(file, task, csrf, api, put, checkOwner, onProgress, onMerge) {
  const partSize = task.upload.partSizeBytes;
  const count = Math.ceil(file.size / partSize);
  if (!Number.isSafeInteger(partSize) || partSize <= 0 || count > 1000) throw new Error('分片参数无效');
  checkOwner();
  const progress = await api.parts(task.taskId);
  const manifest = new Map();
  const loaded = new Map();
  const length = number => Math.min(partSize, file.size - (number - 1) * partSize);
  const update = () => onProgress(Math.floor([...loaded.values()].reduce((sum, bytes) => sum + bytes, 0) * 100 / file.size));
  for (const part of progress.parts) {
    if (part.partNumber >= 1 && part.partNumber <= count && part.sizeBytes === length(part.partNumber)) {
      manifest.set(part.partNumber, part.etag);
      loaded.set(part.partNumber, part.sizeBytes);
    }
  }
  update();
  if (!progress.completed) {
    const missing = Array.from({length:count}, (_, i) => i + 1).filter(number => !manifest.has(number));
    for (let start = 0; start < missing.length; start += 3) {
      checkOwner();
      const numbers = missing.slice(start, start + 3);
      const signed = await api.sign(task.taskId, numbers, csrf);
      if (signed.items.length !== numbers.length || numbers.some(number => !signed.items.some(item => item.partNumber === number))) {
        throw new Error('分片地址不完整，请重试');
      }
      // 等本批所有请求结束后再允许重试，避免旧请求覆盖新一轮上传。
      const results = await Promise.allSettled(signed.items.map(async item => {
        checkOwner();
        const from = (item.partNumber - 1) * partSize;
        const blob = file.slice(from, Math.min(from + partSize, file.size));
        const etag = await put(blob, item, percent => {
          loaded.set(item.partNumber, Math.floor(blob.size * percent / 100));
          update();
        });
        if (!etag) throw new Error('无法读取分片结果，请重试确认已上传分片');
        manifest.set(item.partNumber, etag);
        loaded.set(item.partNumber, blob.size);
        update();
      }));
      const failed = results.find(result => result.status === 'rejected');
      if (failed) throw failed.reason;
    }
  }
  checkOwner();
  onMerge();
  const parts = progress.completed ? [] : [...manifest].sort((a,b) => a[0] - b[0])
    .map(([partNumber, etag]) => ({partNumber, etag}));
  await api.complete(task.taskId, parts, csrf);
}
