#!/usr/bin/env python3
"""Register/login real accounts outside the measured workload, including CSRF."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import http.cookiejar
import json
from pathlib import Path
import urllib.error
import urllib.request

parser = argparse.ArgumentParser()
parser.add_argument('--users', type=int, default=200)
parser.add_argument('--url', default='http://localhost:8080')
args = parser.parse_args()
root = Path(__file__).resolve().parent
password = json.loads((root / 'fixtures/config.json').read_text())['password']

def login(index):
    jar = http.cookiejar.CookieJar()
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), urllib.request.HTTPCookieProcessor(jar))
    def request(path, body=None, token=None):
        headers = {'Origin': args.url, 'Content-Type': 'application/json'}
        if token: headers['X-CSRF-Token'] = token
        req = urllib.request.Request(args.url + '/api/v1' + path,
                data=None if body is None else json.dumps(body).encode(), headers=headers)
        with opener.open(req, timeout=30) as response:
            return json.load(response)['data']
    csrf = request('/auth/csrf')['csrfToken']
    user = f'lt_{index:05}'
    try:
        request('/auth/register', {'username': user, 'password': password, 'nickname': user}, csrf)
    except urllib.error.HTTPError as error:
        body = json.load(error)
        if body.get('code') != 'USERNAME_TAKEN': raise RuntimeError(body) from error
    session = request('/auth/login', {'username': user, 'password': password}, csrf)
    cookie = next(c.value for c in jar if c.name == 'vibestream_session')
    return {'userId': session['user']['id'], 'cookie': cookie, 'csrf': session['csrfToken']}

with ThreadPoolExecutor(max_workers=8) as pool:
    sessions = list(pool.map(login, range(args.users)))
path = root / 'fixtures/sessions.json'
path.write_text(json.dumps(sessions))
path.chmod(0o600)
print(f'Prepared {len(sessions)} real authenticated sessions; measurements can now start.')
