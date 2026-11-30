#!/usr/bin/env python3
"""Integration tests against a disposable Redis process; uses the production Lua resource.
Run: REDIS_SERVER=/path/to/redis-server python3 loadtest/test_version_binding.py
"""
from concurrent.futures import ThreadPoolExecutor
import os
from pathlib import Path
import socket
import subprocess
import tempfile
import time
import unittest

SCRIPT = (Path(__file__).resolve().parents[1] /
          'backend/src/main/resources/redis/bind-like-version.lua').read_text()

class BindingTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='vibestream-redis-')
        cls.socket_path = cls.temp.name + '/redis.sock'
        cls.server = subprocess.Popen([os.environ.get('REDIS_SERVER', 'redis-server'),
            '--port', '0', '--unixsocket', cls.socket_path, '--save', '',
            '--appendonly', 'no', '--dir', cls.temp.name], stdout=subprocess.DEVNULL)
        for _ in range(100):
            if Path(cls.socket_path).exists(): break
            if cls.server.poll() is not None: raise RuntimeError('Redis failed to start')
            time.sleep(0.05)

    @classmethod
    def tearDownClass(cls):
        cls.server.terminate()
        cls.server.wait(timeout=5)
        cls.temp.cleanup()

    def command(self, *args):
        with socket.socket(socket.AF_UNIX) as sock:
            sock.settimeout(5)
            sock.connect(self.socket_path)
            encoded = [str(x).encode() for x in args]
            sock.sendall(b'*%d\r\n' % len(encoded) + b''.join(
                b'$%d\r\n' % len(x) + x + b'\r\n' for x in encoded))
            with sock.makefile('rb') as f:
                line = f.readline()
                if line[:1] == b'-': raise RuntimeError(line.decode())
                if line[:1] == b'$':
                    length = int(line[1:])
                    return f.read(length).decode() if length >= 0 else None
                return line[1:].strip().decode()

    def setUp(self):
        self.command('FLUSHDB') # Only our disposable UNIX-socket process.

    def bind(self, op, seed=2000000000000000000, binding='1:1:true:'):
        return self.command('EVAL', SCRIPT, 2, 'op:' + str(op), 'seq', binding, seed)

    def test_two_instances_with_identical_seed_get_distinct_exact_versions(self):
        with ThreadPoolExecutor(max_workers=16) as pool:
            values = list(pool.map(self.bind, range(1000)))
        versions = sorted(int(v.split(':')[-1]) for v in values)
        self.assertEqual(list(range(2000000000000000001, 2000000000000001001)), versions)

    def test_duplicate_operation_retains_original_binding_and_version(self):
        with ThreadPoolExecutor(max_workers=16) as pool:
            values = list(pool.map(lambda n: self.bind('same', 2000000000000000000+n), range(100)))
        self.assertEqual(1, len(set(values)))
        original = values[0]
        self.assertEqual(original, self.bind('same', binding='9:8:false:'))
        # Service validates returned binding and rejects the conflicting request.

    def test_clock_regression_does_not_reverse_order(self):
        a = int(self.bind('a').split(':')[-1])
        b = int(self.bind('b', 1000000000000000000).split(':')[-1])
        self.assertEqual(a + 1, b)

    def test_legacy_binding_is_returned_unchanged(self):
        self.command('SET', 'op:legacy', '1:1:false:1999999999999999999')
        self.assertEqual('1:1:false:1999999999999999999', self.bind('legacy'))

if __name__ == '__main__': unittest.main()
