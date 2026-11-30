import http from 'k6/http';
import { check } from 'k6';
import { Counter, Rate, Trend } from 'k6/metrics';
import { SharedArray } from 'k6/data';
import exec from 'k6/execution';

const mode = __ENV.MODE || 'comments';
if (!['comments', 'likes'].includes(mode)) throw new Error('MODE must be comments or likes');
const base = __ENV.BASE_URL || 'http://localhost:8080';
const origin = __ENV.ORIGIN || 'http://localhost:8080';
const rate = Number(__ENV.RATE || 100);
const maxVUs = Number(__ENV.MAX_VUS || 200);
const videos = Number(__ENV.VIDEOS || 100);
// DIST=zipf 按真实热度长尾采样；DIST=hot 保留旧的“80% 打视频 1”模型用于对比。
const dist = (__ENV.DIST || 'zipf').toLowerCase();
if (!['hot', 'zipf'].includes(dist)) throw new Error('DIST must be hot or zipf');
const zipfS = Number(__ENV.ZIPF_S || 0.8);
if (!(zipfS > 0)) throw new Error('ZIPF_S must be positive');
const prefix = __ENV.RUN_PREFIX;
if (!/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-$/.test(prefix || ''))
  throw new Error('RUN_PREFIX must be first 24 characters of a UUID v4');
const sessions = mode === 'likes' ? new SharedArray('sessions', () => JSON.parse(open('./fixtures/sessions.json'))) : [];
if (mode === 'likes' && sessions.length < maxVUs) throw new Error('Prepare at least MAX_VUS distinct sessions');
// Zipf 累积分布：CDF[k-1] = P(排名 <= k)。
// 注意：不用 SharedArray——k6 里每次访问都要跨运行时序列化，
// 二分查找每请求访问多次，会直接把压测器 CPU 打爆。
// 改为在 init 上下文为每个 VU 构建独立 Float64Array（1000 个 double 仅 8KB）。
const zipfCdf = (() => {
  if (dist !== 'zipf') return null;
  const cdf = new Float64Array(videos);
  let sum = 0;
  for (let k = 1; k <= videos; k++) { sum += 1 / Math.pow(k, zipfS); cdf[k - 1] = sum; }
  for (let i = 0; i < videos; i++) cdf[i] /= sum;
  return cdf;
})();
function pickVideo() {
  if (!zipfCdf) return Math.random() < Number(__ENV.HOT_RATIO || 0.8) ? 1 : 1 + Math.floor(Math.random() * videos);
  // 二分查找反解 CDF：O(log n)，纳秒级。
  const u = Math.random();
  let lo = 0, hi = zipfCdf.length - 1;
  while (lo < hi) {
    const mid = (lo + hi) >> 1;
    if (zipfCdf[mid] < u) lo = mid + 1; else hi = mid;
  }
  return lo + 1;
}
const good = new Counter('business_success');
const bad = new Rate('business_errors');
const rejected = new Counter('rate_limited');
const successLatency = new Trend('success_latency', true);
const requests = new Counter('business_requests');
const upstreams = new Counter('upstream_requests');
export const options = {
  scenarios: { measured: { executor: 'constant-arrival-rate', rate, timeUnit: '1s',
    duration: __ENV.DURATION || '2m',
    // 默认 50 在高 RPS 下会在运行中动态创建几千个 VU，创建成本把 k6 自己拖垮；
    // 用 PREALLOC_VUS 预留足够 VU，避免测试中途扩容。
    preAllocatedVUs: Math.min(Number(__ENV.PREALLOC_VUS || 50), maxVUs), maxVUs,
    gracefulStop: '30s' } },
  thresholds: {
    business_errors: ['rate<0.01'],
    dropped_iterations: ['count==0'],
    success_latency: [`p(99)<${__ENV.P99_MS || 500}`],
  },
  summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
};
const states = {};
export default function () {
  const video = pickVideo();
  let response;
  if (mode === 'comments') {
    response = http.get(`${base}/api/v1/videos/${video}/comments?sort=hot`,
      { tags: { name: 'GET /videos/:id/comments' }, timeout: '20s' });
  } else {
    // 轮换登录用户：k6 的 VU 数由并发需求决定（延迟低时只有几十个），
    // 若固定「一个 VU 一个用户」，高 RPS 会让每用户速率远超限流阈值，
    // 测到的是限流器而不是链路能力。按迭代轮换后，每用户速率 ≈ RPS / 用户数。
    const session = sessions[(exec.vu.idInTest - 1
      + exec.scenario.iterationInTest) % sessions.length];
    const liked = !states[video];
    states[video] = liked;
    const id = prefix + exec.scenario.iterationInTest.toString(16).padStart(12, '0');
    response = http.request(liked ? 'PUT' : 'DELETE', `${base}/api/v1/videos/${video}/like`, null, {
      headers: { Origin: origin, 'X-CSRF-Token': session.csrf, 'X-Operation-Id': id,
        Cookie: `vibestream_session=${session.cookie}` },
      tags: { name: `${liked ? 'PUT' : 'DELETE'} /videos/:id/like` }, timeout: '20s',
    });
  }
  let valid = false;
  try {
    const body = response.json();
    valid = mode === 'comments'
      ? response.status === 200 && body.code === 'OK' && body.data.items.length > 0
      : response.status === 202 && body.data.status === 'ACCEPTED';
  } catch (_) { /* Invalid JSON is a business failure too. */ }
  requests.add(1);
  bad.add(!valid);
  if (response.status === 429) rejected.add(1);
  if (valid) { good.add(1); successLatency.add(response.timings.duration); }
  upstreams.add(1, { upstream: response.headers['X-Upstream'] || 'unknown' });
  check(response, { 'business response valid': () => valid });
}
export function handleSummary(data) {
  data.run = { prefix, mode, rate, duration: __ENV.DURATION || '2m', maxVUs, videos,
    dist, zipfS, hotRatio: Number(__ENV.HOT_RATIO || 0.8), generatedAt: new Date().toISOString() };
  const m = data.metrics;
  const summary = { run: data.run, successfulRequests: m.business_success?.values,
    errors: m.business_errors?.values, latency: m.success_latency?.values,
    dropped: m.dropped_iterations?.values, thresholds: Object.fromEntries(
      Object.entries(m).filter(([,v]) => v.thresholds).map(([k,v]) => [k,v.thresholds])) };
  return { [`results/${prefix}${mode}.json`]: JSON.stringify(data, null, 2),
    stdout: JSON.stringify(summary, null, 2) + '\n' };
}
