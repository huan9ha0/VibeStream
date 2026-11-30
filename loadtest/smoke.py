#!/usr/bin/env python3
"""Cross-instance authentication, like idempotency, and conflict checks through Nginx."""
import json
from pathlib import Path
import urllib.error
import urllib.request
import uuid

root = Path(__file__).resolve().parent
session = json.loads((root / 'fixtures/sessions.json').read_text())[0]
opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
upstreams = set()
def call(method, operation):
    req = urllib.request.Request('http://localhost:8080/api/v1/videos/1/like', method=method,
        headers={'Origin': 'http://localhost:8080', 'X-CSRF-Token': session['csrf'],
                 'Cookie': 'vibestream_session=' + session['cookie'], 'X-Operation-Id': operation})
    try: response = opener.open(req, timeout=20)
    except urllib.error.HTTPError as error: response = error
    with response:
        upstreams.add(response.headers.get('X-Upstream'))
        return response.status, json.load(response)
operation = str(uuid.uuid4())
for _ in range(4):
    status, body = call('PUT', operation)
    assert status == 202 and body['data']['status'] == 'ACCEPTED', (status, body)
status, body = call('DELETE', operation)
assert status == 400 and body['code'] == 'INVALID_ARGUMENT', (status, body)
cancel = str(uuid.uuid4())
status, body = call('DELETE', cancel)
assert status == 202, (status, body)
assert None not in upstreams and len(upstreams) == 2, f'Two app backends not observed: {upstreams}'
print(json.dumps({'userId': session['userId'], 'videoId': 1, 'likeOperation': operation,
                  'cancelOperation': cancel, 'upstreams': sorted(upstreams),
                  'expectedFinalLiked': False}, indent=2))
print('HTTP checks passed. Wait for Kafka to drain and verify DB correctness before load testing.')
