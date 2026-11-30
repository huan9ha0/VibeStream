#!/usr/bin/env bash
# 发布前端静态资源到阿里云 nginx（/var/www/site）。
#
#   bash scripts/publish-frontend.sh           # 发布到阿里云
#   bash scripts/publish-frontend.sh --local   # 同时重建本机 app 镜像（localhost:8080 也生效）
#
# 发版时给 index.html 里的 js/css 引用打上内容版本号（?v=xxxx），
# 这样浏览器不可能命中旧缓存；js/css 本身仍配 no-cache，保证子模块也会回源校验。
set -euo pipefail
cd "$(dirname "$0")/.."

HOST=${WEB_HOST:?请先设置 WEB_HOST，例如 WEB_HOST=user@your-server}
DIR=${WEB_DIR:-/var/www/site}
BASE=${WEB_BASE:-https://media.example.com}
SRC=backend/src/main/resources/static

# 版本号 = 全部静态资源内容的哈希前 8 位：内容变了版本才变，避免无意义刷新。
STAMP=$(find "$SRC" -maxdepth 1 -type f -printf '%f\0' | sort -z | xargs -0 -I{} sh -c 'cat "'"$SRC"'/{}"' | md5sum | cut -c1-8)
echo "== 版本号 $STAMP =="

STAGE=$(mktemp -d)
trap 'rm -rf "$STAGE"' EXIT
cp "$SRC"/* "$STAGE"/

# 只给 index.html 里的 /xxx.js /xxx.css 加版本号
python3 - "$STAGE/index.html" "$STAMP" <<'PY'
import re, sys, pathlib
path, stamp = sys.argv[1], sys.argv[2]
p = pathlib.Path(path)
html = p.read_text()
def add(m):
    attr, name = m.group(1), m.group(2)
    return f'{attr}="/{name}?v={stamp}"'
new, n = re.subn(r'(href|src)="/([\w.-]+\.(?:js|css))"', add, html)
p.write_text(new)
print(f"== 已给 {n} 个引用打上版本号 ==")
PY

echo "== 发布 → $HOST:$DIR/ =="
scp -q -o BatchMode=yes "$STAGE"/* "$HOST:$DIR/"

echo "== 校验（逐个比对 md5）=="
fail=0; count=0
for f in "$STAGE"/*; do
  name=$(basename "$f"); count=$((count + 1))
  local_sum=$(md5sum "$f" | cut -d' ' -f1)
  remote_sum=$(ssh -o BatchMode=yes "$HOST" "md5sum '$DIR/$name' 2>/dev/null | cut -d' ' -f1")
  [ "$local_sum" = "$remote_sum" ] || { echo "  ✗ $name"; fail=1; }
done
[ "$fail" = 0 ] && echo "  ✓ 全部一致（$count 个文件）"

echo "== 线上验证 =="
code=$(curl -s --noproxy '*' -o /dev/null -w '%{http_code}' -m 10 "$BASE/")
echo "  index.html        → $code"
served=$(curl -s --noproxy '*' -m 10 "$BASE/" | grep -oE '(src|href)="/[a-z-]+\.(js|css)\?v=[a-f0-9]{8}"' | head -3 | tr '\n' ' ')
[ -n "$served" ] && echo "  版本化引用         → $served" || { echo "  ✗ index.html 里没找到版本化引用"; fail=1; }
for f in watch.js watch.css player-controls.js; do
  printf "  %-17s → " "$f"
  curl -s --noproxy '*' -o /dev/null -w '%{http_code}\n' -m 10 "$BASE/$f?v=$STAMP"
done

if [ "${1:-}" = "--local" ]; then
  echo "== 重建本机 app 镜像（jar 内也带一份静态资源）=="
  if [ -z "${LOCAL_SUDO_PASS:-}" ]; then
    read -r -s -p "本机 sudo 密码（回车跳过，仅重建镜像需要）: " LOCAL_SUDO_PASS
    echo
  fi
  if [ -n "${LOCAL_SUDO_PASS:-}" ]; then
    printf '%s\n' "$LOCAL_SUDO_PASS" | sudo -S env BUILD_NETWORK=host bash loadtest/compose.sh build app-1
    printf '%s\n' "$LOCAL_SUDO_PASS" | sudo -S bash loadtest/compose.sh up -d --no-build --force-recreate app-1 app-2
  else
    echo "  跳过镜像重建（未提供密码）"
  fi
fi

echo "完成（版本 $STAMP）。浏览器普通刷新即可拿到新版；若之前缓存过旧文件，第一次需 Ctrl+Shift+R。"
