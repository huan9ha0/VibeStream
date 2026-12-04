self.onmessage = async event => {
  try {
    const bytes = await event.data.arrayBuffer();
    const digest = await crypto.subtle.digest('SHA-256', bytes);
    const sha256 = Array.from(new Uint8Array(digest), value => value.toString(16).padStart(2, '0')).join('');
    self.postMessage({sha256});
  } catch {
    self.postMessage({error:'无法校验文件，请重新选择'});
  }
};
