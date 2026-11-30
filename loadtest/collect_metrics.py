#!/usr/bin/env python3
import argparse, ast, json, math, statistics, urllib.parse, urllib.request
from pathlib import Path
p=argparse.ArgumentParser();p.add_argument('start',type=float);p.add_argument('end',type=float);p.add_argument('output');a=p.parse_args()
op=urllib.request.build_opener(urllib.request.ProxyHandler({}))
sel='{container_label_com_docker_compose_project="vibestream-loadtest",image!=""}'
lag=next(ast.literal_eval(n.value) for n in ast.parse(Path(__file__).with_name('verify.py').read_text()).body if isinstance(n,ast.Assign) and any(isinstance(t,ast.Name) and t.id=='LAG_QUERY' for t in n.targets))
queries={
'container_cpu_cores':f'sum by(container_label_com_docker_compose_service)(rate(container_cpu_usage_seconds_total{sel}[30s]))',
'container_memory_bytes':f'max by(container_label_com_docker_compose_service)(container_memory_working_set_bytes{sel})',
'container_throttle_fraction':f'sum by(container_label_com_docker_compose_service)(rate(container_cpu_cfs_throttled_periods_total{sel}[30s])) / sum by(container_label_com_docker_compose_service)(rate(container_cpu_cfs_periods_total{sel}[30s]))',
'host_cpu_fraction':'1-avg(rate(node_cpu_seconds_total{mode="idle"}[30s]))',
'host_available_memory':'node_memory_MemAvailable_bytes',
'mysql_qps':'rate(mysql_global_status_queries[30s])',
'mysql_running':'mysql_global_status_threads_running',
'mysql_row_lock_waits_per_sec':'rate(mysql_global_status_innodb_row_lock_waits[30s])',
'mysql_row_lock_milliseconds_per_sec':'rate(mysql_global_status_innodb_row_lock_time[30s])',
'redis_ops':'rate(redis_commands_processed_total[30s])',
'redis_memory':'redis_memory_used_bytes',
'kafka_lag':lag,
'kafka_in_per_sec':'sum(rate(kafka_topic_partition_current_offset{topic="vibestream-video-like-commands-v1"}[30s]))',
'consumer_records_per_sec':'sum(rate(vibestream_likes_consumer_records_total[30s]))',
'consumer_failures_per_sec':'sum(rate(vibestream_likes_consumer_failures_total[30s]))',
'commit_p99_seconds':'histogram_quantile(0.99,sum by(le)(rate(vibestream_likes_commit_latency_seconds_bucket[30s])))',
'hikari_pending':'hikaricp_connections_pending',
'hikari_active':'hikaricp_connections_active',
'app_gc_pause_per_sec':'sum by(instance)(rate(jvm_gc_pause_seconds_sum[30s]))',
'comments_database_load_per_sec':'sum(rate(vibestream_comments_database_load_seconds_count[30s]))',
'comments_cache_hit_fraction':'sum(rate(vibestream_comments_cache_reads_total{result="hit"}[30s])) / sum(rate(vibestream_comments_cache_reads_total[30s]))',
'http_status_qps':'sum by(status)(rate(http_server_requests_seconds_count{uri=~"/api/v1/videos/.*"}[30s]))',
}
out={'start':a.start,'end':a.end,'summary':{},'raw':{}}
for name,q in queries.items():
 try:
  url='http://localhost:9091/api/v1/query_range?'+urllib.parse.urlencode(dict(query=q,start=a.start,end=a.end,step=5))
  with op.open(url,timeout=10) as r: data=json.load(r)
  rows=data['data']['result'];out['raw'][name]=rows; out['summary'][name]=[]
  for row in rows:
   v=[float(v) for _,v in row['values'] if math.isfinite(float(v))]
   if v: out['summary'][name].append(dict(labels=row['metric'],avg=statistics.mean(v),max=max(v),min=min(v),last=v[-1]))
 except Exception as e: out['summary'][name]={'error':str(e)}
Path(a.output).write_text(json.dumps(out,indent=2))
