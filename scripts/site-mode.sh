#!/usr/bin/env bash
# 切换阿里云站点的上线 / 下线状态。
#
#   ALIYUN_SUDO_PASS='...' bash scripts/site-mode.sh offline   # 下线：只留维护页
#   ALIYUN_SUDO_PASS='...' bash scripts/site-mode.sh online    # 恢复：静态资源 + API 转发
#   bash scripts/site-mode.sh status                           # 只看当前状态
#
# 下线时：
#   1. /var/www/site 整个目录改名成 site.offline-<日期>，静态资源不再对外可访问
#   2. nginx 只返回维护页（503），不再转发任何请求到本机后端
#   3. 保留 /.well-known/acme-challenge/ ，否则证书没法自动续期
set -euo pipefail
cd "$(dirname "$0")/.."

HOST=${WEB_HOST:?请先设置 WEB_HOST，例如 WEB_HOST=user@your-server}
BASE=${WEB_BASE:-https://media.example.com}
CONF_DIR=infra/aliyun
MODE=${1:-status}

remote() { ssh -o BatchMode=yes "$HOST" "$@"; }
sudo_remote() {
  if [ -z "${ALIYUN_SUDO_PASS:-}" ]; then
    echo "需要 sudo 密码：ALIYUN_SUDO_PASS='...' bash scripts/site-mode.sh $MODE" >&2
    exit 1
  fi
  printf '%s\n' "$ALIYUN_SUDO_PASS" | ssh -o BatchMode=yes "$HOST" "sudo -S bash -c '$1'" 2>&1 \
    | grep -vE '^\[sudo\]|^密码'
}

case "$MODE" in
  offline)
    scp -q -o BatchMode=yes "$CONF_DIR/site.offline.conf" "$CONF_DIR/maintenance.html" "$HOST:/tmp/"
    sudo_remote "mkdir -p /var/www/maintenance \
      && cp /tmp/maintenance.html /var/www/maintenance/index.html \
      && chmod -R 755 /var/www/maintenance \
      && if [ -d /var/www/site ]; then mv /var/www/site /var/www/site.offline-\$(date +%Y%m%d); fi \
      && cp /etc/nginx/sites-available/site /etc/nginx/sites-available/site.online.bak \
      && cp /tmp/site.offline.conf /etc/nginx/sites-available/site \
      && nginx -t && systemctl reload nginx && echo '已下线：只返回维护页'"
    ;;

  online)
    scp -q -o BatchMode=yes "$CONF_DIR/site.online.conf" "$HOST:/tmp/"
    sudo_remote "if [ ! -d /var/www/site ]; then \
        latest=\$(ls -d /var/www/site.offline-* 2>/dev/null | tail -1); \
        [ -n \"\$latest\" ] && mv \"\$latest\" /var/www/site; fi \
      && cp /tmp/site.online.conf /etc/nginx/sites-available/site \
      && nginx -t && systemctl reload nginx && echo '已恢复上线'"
    ;;

  status)
    echo "远程配置：$(remote 'grep -c proxy_pass /etc/nginx/sites-available/site || true') 处 proxy_pass（0 = 已下线）"
    remote 'ls -d /var/www/site* 2>/dev/null || true'
    ;;
  *)
    echo "用法: bash scripts/site-mode.sh offline|online|status" >&2
    exit 1
    ;;
esac

if [ "$MODE" != "status" ]; then
  echo "== 线上验证 =="
  for path in / /watch.js /api/v1/videos/feed; do
    printf '  %-22s → ' "$path"
    curl -s --noproxy '*' -o /dev/null -w '%{http_code}\n' -m 10 "$BASE$path" || echo '连接失败'
  done
fi
