import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import vm from 'node:vm';
import {setupRankings} from '../../main/resources/static/ranking.js';

class Element {
  children = [];
  attributes = {};
  hidden = false;
  textContent = '';
  append(...nodes) { this.children.push(...nodes); }
  replaceChildren(...nodes) { this.children = nodes; }
  setAttribute(name, value) { this.attributes[name] = value; }
  get hash() { return this.href; }
}
function page(request) {
  const nodes = new Map();
  const $ = id => { if (!nodes.has(id)) nodes.set(id, new Element()); return nodes.get(id); };
  globalThis.document = {getElementById:$, createElement:() => new Element()};
  globalThis.location = {hash:''};
  globalThis.window = {scrollY:0, scrollTo(_, y) { this.scrollY = y; }};
  const deleted = new Set();
  const rankings = setupRankings(request, id => deleted.has(id));
  return {$, rankings, deleted};
}
const video = (id, caption = '文案') => ({id, caption, author:{id:'3', nickname:'作者'}, rank:1, pv:1234, coverUrl:null});
const board = id => ({date:'2026-01-02', items:[video(id)]});
const settled = () => new Promise(resolve => setImmediate(resolve));

test('weekly cards link to the player and author, and returning preserves cached rows and scroll', async () => {
  let calls = 0;
  const p = page(async () => { calls++; return {...board('7'), items:[video('7', '<script>原样文案</script>')]}; });
  p.rankings.open('week');
  await settled();
  const row = p.$('ranking-items').children[0];
  assert.equal(row.children[1].href, '#user/3/work/7');
  assert.equal(row.children[2].children[0].textContent, '<script>原样文案</script>');
  assert.equal(row.children[2].children[1].href, '#user/3');
  assert.equal(p.$('ranking-range').textContent, '2025-12-27 — 2026-01-02 · 北京时间');
  window.scrollY = 240;
  p.rankings.leave();
  p.rankings.open('week');
  assert.equal(window.scrollY, 240);
  assert.equal(calls, 1);
  p.deleted.add('7');
  p.rankings.leave();
  p.rankings.open('week');
  assert.equal(p.$('ranking-items').children.length, 0);
  assert.equal(p.$('ranking-status').textContent, '暂无上榜视频');
});

test('late daily response cannot overwrite weekly view and failed refresh retains displayed cards', async () => {
  const pending = [];
  const p = page(path => new Promise((resolve, reject) => pending.push({path, resolve, reject})));
  p.rankings.open('day');
  p.rankings.leave();
  p.rankings.open('week');
  pending[1].resolve(board('8'));
  await settled();
  pending[0].resolve(board('7'));
  await settled();
  assert.equal(p.$('ranking-week').attributes['aria-pressed'], 'true');
  assert.equal(p.$('ranking-items').children[0].children[1].href, '#user/3/work/8');
  p.$('ranking-refresh').onclick();
  assert.equal(p.$('ranking-refresh').disabled, true);
  pending[2].reject(new Error('服务暂时不可用'));
  await settled();
  assert.equal(p.$('ranking-items').children.length, 1);
  assert.match(p.$('ranking-status').textContent, /请点击刷新/);
  assert.equal(p.$('ranking-refresh').disabled, false);
});

test('ranking video navigation uses the existing playback route and returns to the original weekly tab', async () => {
  const p = page(async () => board('7'));
  const state = {state:null, replaceState(value) { this.state = value; }, back() { this.returned = true; }};
  const context = vm.createContext({
    $:p.$, URL, location:{hash:'#user/3/work/7'}, history:state,
    screen:'ranking', routeVersion:0, playRevision:0, user:{id:'3'}, workVideo:null,
    videos:[], deletedVideos:new Set(), active:() => null,
    submission:{busy:() => false, show(){}}, playReporting:{stop(){}}, follows:{show(){}},
    relationLists:{reset(){}}, profiles:{leave(){}}, rankings:p.rankings, videoLikes:{render(){}},
    player:{pause(){}, load(){}, removeAttribute(){}}, openPanel(){}, nav(){}, counts(){}, message(){},
    showVideo(video) { this.shown = video; },
    request:async path => {
      assert.equal(path, '/videos/7/playback');
      return {author:{id:'3'}, caption:'作品', url:'original.mp4', expiresAt:'2099-01-01', economy:null};
    }
  });
  p.$('panel').hidden = true;
  const source = readFileSync(new URL('../../main/resources/static/watch.js', import.meta.url), 'utf8');
  vm.runInContext(source.slice(source.indexOf('async function route(event)'), source.indexOf("$('nav-feed').onclick")), context);
  await context.route({oldURL:'http://localhost/index.html#ranking/week'});
  assert.equal(state.state.fromRanking, '#ranking/week');
  assert.equal(p.$('back-profile').href, '#ranking/week');
  assert.equal(p.$('back-profile').textContent, '返回热榜');
  assert.equal(p.$('nav-ranking').attributes['aria-pressed'], 'true');
  assert.equal(p.$('nav-me').attributes['aria-pressed'], 'false');
  p.$('back-profile').onclick({preventDefault(){}});
  assert.equal(state.returned, true);
});
