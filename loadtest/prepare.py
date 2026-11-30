#!/usr/bin/env python3
"""Generate isolated local credentials and deterministic SQL, without touching Docker."""
import json
import os
from pathlib import Path
import secrets

ROOT = Path(__file__).resolve().parents[1]
fixtures = ROOT / 'loadtest/fixtures'
fixtures.mkdir(exist_ok=True, mode=0o700)
(ROOT / 'loadtest/results').mkdir(exist_ok=True)
env = ROOT / 'infra/loadtest/.env'
if not env.exists():
    values = {k: secrets.token_hex(20) for k in ('MYSQL_ROOT_PASSWORD', 'MYSQL_PASSWORD',
              'REDIS_PASSWORD', 'RUSTFS_SECRET_KEY', 'GRAFANA_PASSWORD')}
    values.update(RUSTFS_ACCESS_KEY='loadtest', LOCAL_UID=str(os.getuid()), LOCAL_GID=str(os.getgid()))
    env.write_text(''.join(f'{k}={v}\n' for k, v in values.items()))
    env.chmod(0o600)
config = fixtures / 'config.json'
if not config.exists():
    config.write_text(json.dumps({'password': secrets.token_hex(16), 'videos': 100, 'commentsPerVideo': 100}))
    config.chmod(0o600)
cfg = json.loads(config.read_text())
seed = fixtures / 'seed.sql'
if not seed.exists():
    with seed.open('w') as f:
        f.write("INSERT INTO app_user(id,username,password_hash,nickname) VALUES(1,'lt_author','!','Loadtest author');\n")
        for video in range(1, cfg['videos'] + 1):
            f.write(f"INSERT INTO media_file(id,owner_id,purpose,bucket,object_key,original_name,status) VALUES({video},1,1,'loadtest','fixture/{video}.mp4','fixture.mp4',2);\n")
            f.write(f"INSERT INTO video(id,author_id,video_file_id,caption,comment_count) VALUES({video},1,{video},'Loadtest {video}',{cfg['commentsPerVideo']});\n")
            rows = ','.join(f"({video},1,'Fixture comment {i}',{i % 17})" for i in range(cfg['commentsPerVideo']))
            f.write(f'INSERT INTO comment(video_id,author_id,content,like_count) VALUES {rows};\n')
print('Prepared isolated credentials and seed SQL. Existing files were preserved.')
print('Grafana admin password is in infra/loadtest/.env (GRAFANA_PASSWORD).')
