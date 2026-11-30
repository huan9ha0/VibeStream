// 播放上报压测：POST /api/v1/videos/{id}/plays（纯 Redis 写入）。
// 用 k6 的恒定到达率执行器，避免自制脚本的客户端排队污染延迟数据。
import http from 'k6/http';
import { check } from 'k6';
import exec from 'k6/execution';

const base = __ENV.BASE_URL || 'http://nginx:8080';
const origin = __ENV.ORIGIN || 'http://localhost:8080';
const rate = Number(__ENV.RATE || 1000);
const duration = __ENV.DURATION || '30s';
const maxVUs = Number(__ENV.MAX_VUS || 600);
const firstVideo = Number(__ENV.FIRST_VIDEO || 950);
const videoCount = Number(__ENV.VIDEO_COUNT || 5);

export const options = {
  scenarios: {
    plays: {
      executor: 'constant-arrival-rate',
      rate,
      timeUnit: '1s',
      duration,
      preAllocatedVUs: Math.min(200, maxVUs),
      maxVUs,
      gracefulStop: '30s',
    },
  },
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(99)<500'],
  },
  summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
};

/** setup 只跑一次：拿一个匿名 CSRF 上下文，所有请求共用（只测 PV 写入路径）。 */
export function setup() {
  const res = http.get(`${base}/api/v1/auth/csrf`, { headers: { Origin: origin } });
  const cookie = res.cookies['vibestream_csrf_context'];
  const contextId = cookie && cookie.length ? cookie[0].value : '';
  const token = res.json('data.csrfToken');
  if (!contextId || !token) throw new Error('无法获取 CSRF 上下文：' + res.status);
  return { contextId, token };
}

export default function (data) {
  const video = firstVideo + (exec.scenario.iterationInTest % videoCount);
  const res = http.post(`${base}/api/v1/videos/${video}/plays`, null, {
    headers: {
      Origin: origin,
      'X-CSRF-Token': data.token,
      Cookie: `vibestream_csrf_context=${data.contextId}`,
    },
    tags: { name: 'POST /plays' },
    timeout: '20s',
  });
  check(res, { 'reported 204': (r) => r.status === 204 });
}
