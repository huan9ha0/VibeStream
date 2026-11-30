#!/usr/bin/env bash
# 按序执行 database/migrations/*.sql，并记录已应用版本。
#
# 用法：
#   bash database/migrate.sh                      # 应用到默认 compose 的 mysql
#   bash database/migrate.sh --baseline           # 已有库：只登记版本，不执行
#   COMPOSE_FILE=infra/loadtest/compose.yaml bash database/migrate.sh
#
# 说明：
# - MySQL 的 DDL 会隐式提交，失败无法整体回滚；因此记录「成功执行后」再写版本。
# - 迁移文件内部使用 CREATE TABLE IF NOT EXISTS，重复执行是安全的。
# - --baseline 用于「表已经手工建好、但没有版本记录」的旧环境。
set -euo pipefail
cd "$(dirname "$0")/.."

COMPOSE_FILE="${COMPOSE_FILE:-infra/compose.yaml}"
SERVICE="${MYSQL_SERVICE:-mysql}"
DB="${MYSQL_DATABASE:-vibestream}"
USER="${MYSQL_USER:-vibestream}"
BASELINE=0
[[ "${1:-}" == "--baseline" ]] && BASELINE=1

compose() { docker compose -f "$COMPOSE_FILE" "$@"; }

sql() {
  compose exec -T "$SERVICE" sh -c "MYSQL_PWD=\"\${MYSQL_PASSWORD}\" exec mysql -u'$USER' -N -B '$DB'" 
}

echo "→ 目标：$COMPOSE_FILE / 服务 $SERVICE / 数据库 $DB"

sql <<'SQL'
CREATE TABLE IF NOT EXISTS schema_version (
    version VARCHAR(64) NOT NULL,
    applied_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
SQL

applied="$(sql <<<'SELECT version FROM schema_version;' | tr -d '\r')"
echo "→ 已应用：$(echo "$applied" | grep -c . || true) 个版本"

for file in database/migrations/*.sql; do
  version="$(basename "$file" .sql)"
  if grep -qx "$version" <<<"$applied"; then
    echo "  ✓ $version（已应用）"
    continue
  fi
  if [[ "$BASELINE" == "1" ]]; then
    sql <<<"INSERT IGNORE INTO schema_version(version) VALUES ('$version');"
    echo "  ↷ $version（baseline 登记，未执行）"
    continue
  fi
  echo "  → 应用 $version"
  compose exec -T "$SERVICE" sh -c "MYSQL_PWD=\"\${MYSQL_PASSWORD}\" exec mysql -u'$USER' '$DB'" < "$file"
  sql <<<"INSERT IGNORE INTO schema_version(version) VALUES ('$version');"
done

echo "→ 迁移完成"
