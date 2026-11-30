#!/usr/bin/env python3
"""把存量视频对象重新转封装成 faststart MP4。

为什么需要：
  转封装是后来才加进入库流程的（SubmittedVideoProcessor#normalize）。
  更早上传的分片 MP4（delay_moov）里 mvhd 时长是 0，浏览器必须先下够数据才知道
  总时长，表现为「切到原画就卡住」「进度条只有 1 秒」；另一种情况是 moov 在文件尾部，
  拖进度条要先拉完整个文件。

用法：
  python3 scripts/renormalize-videos.py                     # 只检查
  python3 scripts/renormalize-videos.py --apply             # 修复所有需要修的
  python3 scripts/renormalize-videos.py --apply --video 1059

依赖：宿主机能访问 rustfs 的映射端口（默认 127.0.0.1:9000，可用 RUSTFS_HOST/PORT 覆盖），ffmpeg 在 app 容器里。
"""
import argparse
import hashlib
import hmac
import http.client
import os
import struct
import subprocess
import sys
import tempfile
from datetime import datetime, timezone

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
ENV_FILE = os.path.join(ROOT, "infra", "loadtest", ".env")
HOST = os.environ.get("RUSTFS_HOST", "127.0.0.1")
PORT = int(os.environ.get("RUSTFS_PORT", "9000"))
HOST_HEADER = f"{HOST}:{PORT}"
REGION = "us-east-1"
MYSQL = "vibestream-loadtest-mysql-1"
APP = "vibestream-loadtest-app-1-1"


def load_env():
    env = {}
    with open(ENV_FILE) as fh:
        for line in fh:
            line = line.strip()
            if line and not line.startswith("#") and "=" in line:
                key, value = line.split("=", 1)
                env[key] = value
    return env


def _sign(key, msg):
    return hmac.new(key, msg.encode(), hashlib.sha256).digest()


def request(method, path, access, secret, body=b""):
    payload_hash = hashlib.sha256(body).hexdigest()
    now = datetime.now(timezone.utc)
    amzdate, datestamp = now.strftime("%Y%m%dT%H%M%SZ"), now.strftime("%Y%m%d")
    signed_headers = "host;x-amz-content-sha256;x-amz-date"
    canonical = "\n".join([method, path, "", f"host:{HOST_HEADER}",
                           f"x-amz-content-sha256:{payload_hash}", f"x-amz-date:{amzdate}",
                           "", signed_headers, payload_hash])
    scope = f"{datestamp}/{REGION}/s3/aws4_request"
    to_sign = "\n".join(["AWS4-HMAC-SHA256", amzdate, scope,
                         hashlib.sha256(canonical.encode()).hexdigest()])
    key = _sign(("AWS4" + secret).encode(), datestamp)
    for part in (REGION, "s3", "aws4_request"):
        key = _sign(key, part)
    signature = hmac.new(key, to_sign.encode(), hashlib.sha256).hexdigest()
    headers = {
        "Host": HOST_HEADER,
        "x-amz-date": amzdate,
        "x-amz-content-sha256": payload_hash,
        "Authorization": f"AWS4-HMAC-SHA256 Credential={access}/{scope}, "
                         f"SignedHeaders={signed_headers}, Signature={signature}",
    }
    if body:
        headers["Content-Type"] = "video/mp4"
        headers["Content-Length"] = str(len(body))
    conn = http.client.HTTPConnection(HOST, PORT, timeout=180)
    conn.request(method, path, body=body or None, headers=headers)
    response = conn.getresponse()
    data = response.read()
    conn.close()
    return response.status, data


def sql(query):
    out = subprocess.run(
        ["docker", "exec", MYSQL, "sh", "-c",
         f'MYSQL_PWD=$MYSQL_PASSWORD mysql -uvibestream -N -e "{query}" vibestream'],
        capture_output=True, text=True)
    return [line.split("\t") for line in out.stdout.strip().splitlines() if line]


def atoms(buf, names, limit=None):
    out, pos, end = [], 0, min(len(buf), limit or len(buf))
    while pos + 8 <= end:
        size = struct.unpack(">I", buf[pos:pos + 4])[0]
        kind = buf[pos + 4:pos + 8].decode("latin1", "ignore")
        if size < 8:
            break
        if kind in names:
            out.append((kind, pos, size))
        pos += size
    return out


def inspect(path):
    with open(path, "rb") as fh:
        head = fh.read(262144)
    top = [kind for kind, _, _ in atoms(head, {"ftyp", "moov", "mdat", "moof"})]
    duration = None
    moov = atoms(head, {"moov"})
    if moov:
        base = moov[0][1] + 16
        if head[base] == 0:
            timescale, dur = struct.unpack(">II", head[base + 12:base + 20])
        else:
            timescale = struct.unpack(">I", head[base + 20:base + 24])[0]
            dur = struct.unpack(">Q", head[base + 24:base + 32])[0]
        duration = round(dur / timescale, 2) if timescale else None
    broken = (not duration) or "moof" in top or top[:2] != ["ftyp", "moov"]
    return broken, top, duration


def remux(local_path):
    """用 app 镜像里的 ffmpeg 转封装（宿主没装 ffmpeg）。
    用容器跑而不是 docker cp，免去 uid/0600 权限问题。"""
    workdir = tempfile.mkdtemp()
    source = os.path.join(workdir, "in.mp4")
    with open(local_path, "rb") as src, open(source, "wb") as dst:
        dst.write(src.read())
    os.chmod(workdir, 0o777)
    os.chmod(source, 0o644)
    target = os.path.join(workdir, "out.mp4")
    subprocess.run(["docker", "run", "--rm", "-u", "0", "--entrypoint", "ffmpeg",
                    "-v", f"{workdir}:/w", "vibestream-loadtest-app:local", "-nostdin", "-y", "-v", "error",
                    "-i", "/w/in.mp4", "-map", "0:v:0", "-map", "0:a:0?",
                    "-c", "copy", "-movflags", "+faststart", "-f", "mp4", "/w/out.mp4"],
                   check=True, capture_output=True)
    with open(target, "rb") as fh:
        return fh.read()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--apply", action="store_true")
    parser.add_argument("--video", type=int, help="只处理某个 video id")
    options = parser.parse_args()
    env = load_env()
    access, secret = env["RUSTFS_ACCESS_KEY"], env["RUSTFS_SECRET_KEY"]

    where = f" and v.id={options.video}" if options.video else ""
    rows = sql("select v.id, m.bucket, m.object_key from video v join media_file m "
               f"on m.id=v.video_file_id where v.deleted_at is null{where} order by v.id desc")
    print(f"检查 {len(rows)} 个视频对象")
    fixed = 0
    for vid, bucket, key in rows:
        path = f"/{bucket}/{key}"
        status, data = request("GET", path, access, secret)
        if status != 200:
            print(f"  ✗ video {vid} 读取失败 status={status}")
            continue
        with tempfile.NamedTemporaryFile(suffix=".mp4", delete=False) as tmp:
            tmp.write(data)
            local = tmp.name
        broken, top, duration = inspect(local)
        print(f"  video {vid}: {'需要修复' if broken else '正常  '} atoms={top} mvhd={duration}")
        if broken and options.apply:
            out = remux(local)
            code, body = request("PUT", path, access, secret, out)
            if code in (200, 201, 204):
                fixed += 1
                print(f"    ✓ 已重写（{len(data)} → {len(out)} 字节）")
            else:
                print(f"    ✗ 回写失败 status={code} {body[:120]}")
        os.unlink(local)
    print(f"完成：修复 {fixed} 个" if options.apply else "检查模式，加 --apply 才会改写")


if __name__ == "__main__":
    sys.exit(main())
