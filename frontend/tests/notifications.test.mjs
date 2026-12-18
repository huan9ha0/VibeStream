import test, {beforeEach} from 'node:test';
import assert from 'node:assert/strict';
import {setupNotifications} from '../public/notifications.js';

beforeEach(t => t.mock.timers.enable({apis:['setTimeout']}));

class Element {
  children = [];
  hidden = false;
  disabled = false;
  textContent = '';
  listeners = {};
  append(...nodes) { this.children.push(...nodes); }
  replaceChildren(...nodes) { this.children = nodes; }
  addEventListener(name, listener) { this.listeners[name] = listener; }
  hidePopover() { this.popoverHidden = true; }
  querySelector() { return this.children.find(node => node.hidden) ?? null; }
  querySelectorAll(selector) { return selector === '[hidden]' ? this.children.filter(node => node.hidden) : []; }
}

function page(request = async () => ({items:[], hasMore:false})) {
  const nodes = new Map();
  const $ = id => { if (!nodes.has(id)) nodes.set(id, new Element()); return nodes.get(id); };
  const sources = [];
  globalThis.document = {getElementById:$, createElement:() => new Element()};
  globalThis.window = {listeners:{}, addEventListener(name, listener) { this.listeners[name] = listener; }};
  globalThis.EventSource = class {
    listeners = {};
    closed = false;
    constructor(url) { this.url = url; sources.push(this); }
    addEventListener(name, listener) { this.listeners[name] = listener; }
    close() { this.closed = true; }
    emit(name, data) { this.listeners[name]?.(data === undefined ? {} : {data:JSON.stringify(data)}); }
  };
  const notifications = setupNotifications(request, async () => 'csrf', () => {});
  return {$, sources, notifications};
}

test('打开既有 SSE 地址并消费 badge 与 notification 事件契约', () => {
  const p = page();
  p.notifications.setUser('u1');
  const stream = p.sources[0];
  assert.equal(stream.url, '/api/v1/notifications/events');
  stream.emit('badge', {hasUnread:true});
  assert.equal(p.$('notification-dot').hidden, false);
  stream.emit('notification', {seq:'12', message:'收到一条通知'});
  assert.equal(p.$('notification-toast').textContent, '收到一条通知');
  assert.equal(p.$('notification-toast').hidden, false);
});

test('按字符串 seq 去重并允许更新 seq', () => {
  const p = page();
  p.notifications.setUser('u1');
  const stream = p.sources[0];
  stream.emit('notification', {seq:'12', message:'第一次'});
  stream.emit('notification', {seq:'12', message:'重复'});
  assert.equal(p.$('notification-toast').textContent, '第一次');
  stream.emit('notification', {seq:'13', message:'下一条'});
  assert.equal(p.$('notification-toast').textContent, '下一条');
});

test('隔离旧流事件并在登录切换时重置状态', () => {
  const p = page();
  p.notifications.setUser('u1');
  const old = p.sources[0];
  old.emit('notification', {seq:'1', message:'旧用户'});
  p.notifications.setUser('u2');
  const current = p.sources[1];
  assert.equal(old.closed, true);
  old.emit('badge', {hasUnread:true});
  old.emit('notification', {seq:'2', message:'迟到的旧流事件'});
  assert.equal(p.$('notification-dot').hidden, true);
  assert.equal(p.$('notification-toast').hidden, true);
  current.emit('notification', {seq:'1', message:'新用户的相同序号'});
  assert.equal(p.$('notification-toast').textContent, '新用户的相同序号');
  p.notifications.setUser(null);
  assert.equal(current.closed, true);
  assert.equal(p.$('notifications-button').hidden, true);
});

test('pagehide 关闭流且 pageshow 恢复连接', () => {
  const p = page();
  p.notifications.setUser('u1');
  const first = p.sources[0];
  window.listeners.pagehide();
  assert.equal(first.closed, true);
  window.listeners.pageshow();
  assert.equal(p.sources.length, 2);
  assert.equal(p.sources[1].url, '/api/v1/notifications/events');
});

test('error 后随机退避重连，先校验当前用户并逐步增加延迟', async t => {
  t.mock.method(Math, 'random', () => 0);
  const requests = [];
  const p = page(async path => {
    requests.push(path);
    return path === '/me' ? {id:'u1'} : {items:[], hasMore:false};
  });
  p.notifications.setUser('u1');
  const first = p.sources[0];
  first.emit('error');
  assert.equal(first.closed, true);
  assert.deepEqual(requests, []);
  await t.mock.timers.tick(499);
  assert.deepEqual(requests, []);
  await t.mock.timers.tick(1);
  assert.deepEqual(requests, ['/me']);
  assert.equal(p.sources.length, 2);

  p.sources[1].emit('error');
  await t.mock.timers.tick(999);
  assert.deepEqual(requests, ['/me']);
  await t.mock.timers.tick(1);
  assert.deepEqual(requests, ['/me', '/me']);
  assert.equal(p.sources.length, 3);
});

test('退出或 pagehide 时取消待重连', async t => {
  t.mock.method(Math, 'random', () => 0);
  const requests = [];
  const p = page(async path => { requests.push(path); return {id:'u1'}; });
  p.notifications.setUser('u1');
  p.sources[0].emit('error');
  assert.equal(p.sources[0].closed, true);
  p.notifications.setUser(null);
  await t.mock.timers.tick(2000);
  assert.deepEqual(requests, []);

  p.notifications.setUser('u1');
  p.sources[1].emit('error');
  assert.equal(p.sources[1].closed, true);
  window.listeners.pagehide();
  await t.mock.timers.tick(2000);
  assert.deepEqual(requests, []);
  assert.equal(p.sources.length, 2);
});
