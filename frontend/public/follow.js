// 两个按钮按作者共享状态，同一作者只允许一次在途写入。
export function setupFollows({ownId,login,request,token,authError,changed}) {
  const states = new Map();
  const controls = {};
  for (const place of ['video','profile']) {
    const button = document.getElementById(place + '-follow');
    controls[place] = {button,status:document.getElementById(place + '-follow-status'),id:null};
    button.onclick = () => change(controls[place].id);
  }
  const path = id => '/me/following/' + encodeURIComponent(id);
  function render() {
    for (const [place, {id,button,status}] of Object.entries(controls)) {
      const state = states.get(id);
      button.hidden = !id || id === ownId() || (place === 'video' && state?.following === true);
      button.disabled = !!ownId() && (!state || state.busy);
      button.textContent = place === 'video'
        ? (state?.error && state.following == null ? '重试' : '关注')
        : (state?.error && state.following == null ? '重试读取关注状态' : state?.following ? '已关注' : '关注');
      if (typeof state?.following === 'boolean') button.setAttribute('aria-pressed',String(state.following));
      else button.removeAttribute('aria-pressed');
      status.textContent = button.hidden ? '' : state?.error || '';
    }
  }
  async function read(id) {
    const state = {busy:true};
    states.set(id,state); render();
    try {
      const data = await request(path(id));
      state.following = data.following;
    } catch (err) {
      state.error = '关注状态读取失败';
      if (states.get(id) === state) authError(err);
    } finally { state.busy = false; render(); }
  }
  async function change(id) {
    if (!id || id === ownId()) return;
    if (!ownId()) { login(); return; }
    const state = states.get(id);
    if (state?.busy) return;
    if (state?.following == null) { await read(id); return; }
    const before = state.following;
    state.busy = true; state.error = ''; state.following = !before; render();
    try {
      const csrf = await token();
      if (states.get(id) !== state) return;
      await request(path(id),{method:before ? 'DELETE' : 'PUT',headers:{'X-CSRF-Token':csrf}});
      if (states.get(id) === state) changed(id,state.following);
    } catch (err) {
      state.following = before; state.error = err.message || '关注操作失败，请重试';
      if (states.get(id) === state) authError(err);
    } finally { state.busy = false; render(); }
  }
  function show(place,id) {
    controls[place].id = id;
    if (place === 'profile' && id && ownId() && id !== ownId() && !states.has(id)) read(id);
    else render();
  }
  function seed(id,following) {
    if (!id || !ownId() || id === ownId() || states.get(id)?.following != null || states.get(id)?.busy) return;
    states.set(id,typeof following === 'boolean' ? {following} : {error:'关注状态读取失败'});
    render();
  }
  function updated(id,following) {
    states.set(id,{following}); render();
  }
  return {show,seed,updated,reset() { states.clear(); render(); }};
}
