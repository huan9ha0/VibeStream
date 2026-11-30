#!/usr/bin/env python3
"""Run after a measured likes run; fail on un-drained Kafka, DLT, or inconsistent data.

状态表 video_like_relation_version 取代了原先的操作日志，因此对账改为校验
「状态表终态 == 点赞关系」「计数三方一致」，而不再统计每轮落库的操作行数。
"""
import argparse
import json
import re
import subprocess
import time
import urllib.parse
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
p = argparse.ArgumentParser()
p.add_argument('summary', type=Path)
p.add_argument('--timeout', type=int, default=180)
a = p.parse_args()
summary = json.loads(a.summary.read_text())
assert summary['run']['mode'] == 'likes', 'Use a likes summary'
prefix = summary['run']['prefix']
assert re.fullmatch(r'[0-9a-f-]{24}', prefix)
accepted = int(summary['metrics'].get('business_success', {}).get('values', {}).get('count', 0))
compose = ['bash', str(ROOT / 'loadtest/compose.sh')]
opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def prom(query):
    url = 'http://localhost:9091/api/v1/query?' + urllib.parse.urlencode({'query': query})
    with opener.open(url, timeout=10) as r:
        data = json.load(r)
    if data['status'] != 'success':
        raise RuntimeError(data)
    return [float(x['value'][1]) for x in data['data']['result']]


def sql(query):
    # Password stays in the container environment, never interpolated into the host command.
    out = subprocess.check_output(compose + ['exec', '-T', 'mysql', 'sh', '-c',
        'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql -uvibestream -N -B vibestream'], input=query, text=True)
    return out.strip()


# Uncommitted partitions use the topic end offset, rather than negative sentinel lag.
LAG_QUERY = ('sum((kafka_consumergroup_lag{consumergroup="vibestream-video-like-writer-v1",'
             'topic="vibestream-video-like-commands-v1"} >= 0) or '
             '((kafka_consumergroup_lag{consumergroup="vibestream-video-like-writer-v1",'
             'topic="vibestream-video-like-commands-v1"} < bool 0) * on(topic, partition) group_left '
             'kafka_topic_partition_current_offset))')

start = time.monotonic()
while True:
    up = prom('up{job="kafka"}')
    lag = prom(LAG_QUERY)
    dirty = int(sql('SELECT COUNT(*) FROM video_like_count_bucket WHERE dirty=1;'))
    if up == [1.0] and lag == [0.0] and dirty == 0:
        # Require a second scrape before declaring drained.
        time.sleep(11)
        if prom(LAG_QUERY) == [0.0]:
            break
    if time.monotonic() - start > a.timeout:
        raise SystemExit(f'FAILED: drain timeout; lag={lag}, dirty={dirty}, accepted={accepted}')
    time.sleep(5)

# 1) 状态表终态必须与点赞关系一致：liked=1 有关系、liked=0 无关系。
relation_mismatches = int(sql('''
 SELECT COUNT(*) FROM video_like_relation_version v
 LEFT JOIN video_like l ON l.user_id = v.user_id AND l.video_id = v.video_id
 WHERE v.liked <> (l.user_id IS NOT NULL);'''))

# 2) 有点赞关系却没有版本状态：说明漏写了状态，旧消息可能被误判为新操作。
state_missing = int(sql('''
 SELECT COUNT(*) FROM video_like l
 LEFT JOIN video_like_relation_version v
   ON v.user_id = l.user_id AND v.video_id = l.video_id
 WHERE v.user_id IS NULL;'''))

# 3) 展示计数必须等于点赞关系行数（增量汇总完成后应完全一致）。
#    注意：桶里现在是「未汇总增量」，排空后全为 0，不再能用它求绝对和。
count_mismatches = int(sql('''
 SELECT COUNT(*) FROM video v
 LEFT JOIN (SELECT video_id,COUNT(*) AS n FROM video_like GROUP BY video_id) r ON r.video_id=v.id
 WHERE v.like_count <> COALESCE(r.n,0);'''))

dlt = prom('sum(kafka_topic_partition_current_offset{topic="vibestream-video-like-commands-v1.DLT"})')
report = {'run': prefix, 'httpAccepted': accepted,
          'drainCheckSeconds': round(time.monotonic() - start, 2),
          'relationMismatches': relation_mismatches, 'stateMissing': state_missing,
          'countMismatches': count_mismatches, 'dltOffsets': dlt,
          'note': '状态表取代操作日志；per-run 落库行数不再可数，改校验终态与计数不变量。'}
report['passed'] = (accepted > 0 and relation_mismatches == 0 and state_missing == 0
                    and count_mismatches == 0 and dlt == [0.0])
path = a.summary.with_suffix('.verification.json')
path.write_text(json.dumps(report, indent=2))
print(json.dumps(report, indent=2))
raise SystemExit(0 if report['passed'] else 1)
