import test from 'node:test';
import assert from 'node:assert/strict';
import {setupPlayReporting} from '../../main/resources/static/play-reporting.js';

function page({request, token} = {}) {
  const player = Object.assign(new EventTarget(), {
    currentTime:0, paused:false, seeking:false, ended:false, readyState:4, playbackRate:1
  });
  globalThis.document = Object.assign(new EventTarget(), {hidden:false});
  globalThis.window = new EventTarget();
  let clock = 0, version = 0;
  const calls = [];
  const view = setupPlayReporting({
    player, now:() => clock, authVersion:() => version,
    token:token || (async () => 'csrf'), invalidateToken:() => calls.push('invalidate'),
    request:async (...args) => { calls.push(args); return request?.(...args); }
  });
  function emit(name) { player.dispatchEvent(new Event(name)); }
  function tick(seconds) {
    for (let i = 0; i < seconds * 4; i++) {
      clock += 250;
      if (!player.paused && !player.seeking) player.currentTime += .25 * player.playbackRate;
      emit('timeupdate');
    }
  }
  view.start('7');
  emit('playing');
  return {view, player, emit, tick, calls, changeUser:() => version++};
}

const settled = () => new Promise(resolve => setImmediate(resolve));

test('reports once after three seconds, keeps quality-switch time and starts again on a new visit', async () => {
  const p = page();
  p.tick(1);
  p.emit('emptied');
  p.player.currentTime = 1;
  p.emit('playing');
  p.tick(2);
  await settled();
  assert.equal(p.calls.length, 1);
  assert.equal(p.calls[0][0], '/videos/7/plays');
  assert.equal(p.calls[0][1].headers['X-CSRF-Token'], 'csrf');
  assert.equal(p.calls[0][2], 204);
  p.player.currentTime = 0; // 循环回起点不会开始新的观看。
  p.tick(10);
  await settled();
  assert.equal(p.calls.length, 1);
  p.view.stop();
  p.view.start('8');
  p.emit('playing');
  p.tick(3.25);
  await settled();
  assert.equal(p.calls[1][0], '/videos/8/plays');
});

test('pause, seek, buffering and hidden tabs do not count as viewing time', async () => {
  const p = page();
  p.tick(1);
  p.player.paused = true;
  p.emit('pause');
  p.tick(20);
  p.player.paused = false;
  p.emit('seeking');
  p.player.currentTime = 40;
  p.emit('seeked');
  p.emit('playing');
  p.tick(.5);
  document.hidden = true;
  document.dispatchEvent(new Event('visibilitychange'));
  p.tick(20);
  document.hidden = false;
  document.dispatchEvent(new Event('visibilitychange'));
  p.player.readyState = 2;
  p.emit('waiting');
  p.tick(20);
  p.player.readyState = 4;
  p.emit('playing');
  p.tick(1);
  await settled();
  assert.equal(p.calls.length, 0);
  p.tick(.75);
  await settled();
  assert.equal(p.calls.length, 1);
});

test('double speed counts elapsed viewing time and leaving early discards the unfinished visit', async () => {
  const p = page();
  p.player.playbackRate = 2;
  p.tick(2);
  await settled();
  assert.equal(p.calls.length, 0);
  p.view.stop();
  p.tick(10);
  p.view.start('7');
  p.emit('playing');
  p.tick(2);
  await settled();
  assert.equal(p.calls.length, 0);
  p.tick(1);
  await settled();
  assert.equal(p.calls.length, 1);
});

test('retries an explicit CSRF rejection once and never retries an uncertain network result', async () => {
  let attempts = 0;
  const p = page({request:async () => {
    if (++attempts === 1) throw Object.assign(new Error('expired'), {code:'CSRF_INVALID'});
  }});
  p.tick(3);
  await settled();
  assert.equal(attempts, 2);
  assert.equal(p.calls.filter(call => call === 'invalidate').length, 1);
  const q = page({request:async () => { throw new TypeError('network error'); }});
  q.tick(3);
  await settled();
  q.tick(10);
  await settled();
  assert.equal(q.calls.length, 1);
});

test('an account change while obtaining credentials cancels the unsent report', async () => {
  let finish;
  const p = page({token:() => new Promise(resolve => { finish = resolve; })});
  p.tick(3);
  p.changeUser();
  finish('old-token');
  await settled();
  assert.equal(p.calls.length, 0);
});
