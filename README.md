# VibeStream

一个用 Java 21 + Spring Boot 3 实现的短视频平台：分片上传发布、Feed 流浏览、点赞收藏、两级评论、关注、播放量统计与热度榜、SSE 实时通知。

> 这个项目的主线不是"功能多"，而是**高并发下的一致性与可用性**：点赞、热评、上传、播放统计四条链路都做了针对性设计，并用压测数据验证。

![Java](https://img.shields.io/badge/Java-21-007396?logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.5-6DB33F?logo=springboot&logoColor=white)
![MySQL](https://img.shields.io/badge/MySQL-8-4479A1?logo=mysql&logoColor=white)
![Redis](https://img.shields.io/badge/Redis-7-DC382D?logo=redis&logoColor=white)
![Kafka](https://img.shields.io/badge/Kafka-KRaft-231F20?logo=apachekafka&logoColor=white)
![License](https://img.shields.io/badge/license-MIT-blue)

## 实测数据

本地单机环境（20 核 / 14 GB，全部组件容器化），k6 施压：

| 链路 | 目标压力 | 结果 | 关键设计 |
|---|---|---|---|
| 点赞 | 8,000 RPS | **7,763/s，0 错误，P99 87 ms** | Redis 记状态 + Kafka 异步落库，增量桶聚合 |
| 热评 | 10,000 RPS | **P99 3.4 ms**（30,000 RPS 仍稳定） | Caffeine + Redis 两级缓存，单飞重建 |
| 播放统计 | 25,000 RPS | **24,696/s，0 错误，P99 23 ms** | Lua 合并 PV / UV / 榜单，异步回写 |
| 上传签名 | 200 并发 | **P99 17 ms，1,723/s** | 预签名直传，DB 租约保证任务不丢 |

## 架构

```mermaid
graph LR
    Browser["浏览器"] --> Nginx["Nginx<br/>静态页面与反向代理"]
    Nginx --> App["Spring Boot<br/>应用服务"]
    Nginx --> RustFS["RustFS<br/>视频对象存储"]
    App --> MySQL["MySQL<br/>业务数据"]
    App --> Redis["Redis<br/>状态与缓存"]
    App --> Kafka["Kafka<br/>点赞事件"]
```

视频经 Nginx 直传 RustFS，不经过应用服务中转；Spring Boot 负责签发预签名 URL。

前端、接口、视频三者同源，因此不需要 CORS 预检，Cookie 与 CSRF 校验也更简单。

## 核心设计

**1. 点赞计数：最终一致而不是强一致**
写路径只做「Redis 状态 + 全局递增版本号 + 投递 Kafka」，立刻返回 `202`；读路径直接读缓存。版本号绑定操作 ID，解决重复投递与乱序；落库用「增量桶 + 定时对账」，把行锁竞争摊到时间片里。

**2. 热评接口：防击穿比提性能更重要**
原实现每请求都 `Redis GET + 反序列化`，缓存重建时把 Tomcat 线程池占满。改成 Caffeine 堆内缓存（存不可变对象引用，零序列化）+ Redis + 单飞重建锁 `tryLock(0)`，抢不到直接 503 而不是阻塞 300 ms。

**3. 上传：服务端不做数据中转**
浏览器拿预签名 URL 直传对象存储，服务端只负责签名、规格校验（H.264/AAC/≤8 Mbps/≤60 s）和任务编排。任务用 DB 租约（60 s 租约 / 20 s 续约）保证 worker 崩溃后 2 秒内被重新领取。

**4. 播放统计：合并 PV、UV，榜单单独更新**
播放上报用一个 Lua 脚本累加 PV、估算 HyperLogLog UV，并标记待回写数据，再异步同步到 MySQL。日榜独立累加，周榜从最近 7 天的日榜重建。

**5. 通知：SSE 的背压与重连**
事件在事务提交后推送（`@TransactionalEventListener`），每条连接一个虚拟线程 + 32 长度有界队列，队列满即断开重连；重连按 seq 从上次位置恢复红点，15 秒心跳注释帧防中间代理断连。

## 技术栈

| 层 | 选型 |
|---|---|
| 语言与框架 | Java 21、Spring Boot 3.5、MyBatis-Plus、Sa-Token |
| 存储 | MySQL 8、Redis 7、RustFS（S3 兼容） |
| 消息 | Kafka（KRaft，8 分区，幂等生产者 + `acks=all`） |
| 媒体 | ffmpeg（规格探测与转封装） |
| 观测 | Micrometer + Prometheus + Grafana、k6 |
| 部署 | Docker Compose、Nginx、Let's Encrypt |

## 快速开始

需要 Docker Compose 2.23.1 或以上。前端是 Nginx 服务，后端是独立的 Spring Boot API，不需要 npm。

```bash
cp infra/.env.example infra/.env   # 编辑后填入自己的本地凭据
docker compose --env-file infra/.env -f infra/compose.yaml --profile app up -d --build --wait
```

浏览器打开 <http://localhost:8080>。前端服务直接提供页面和静态文件；`/api/`（包括 SSE）转发给后端，`/vibestream-media/` 转发给 RustFS。请从这个地址进入页面，保持登录、直传和播放同源。仅调试 API 时可直连 <http://localhost:8081/actuator/health>。

也可以分别启动和重建：

```bash
# 只启动前端。后端停着时页面依然能加载，API 暂不可用。
docker compose --env-file infra/.env -f infra/compose.yaml up -d --build frontend

# 只启动后端及所需中间件，不启动前端。
docker compose --env-file infra/.env -f infra/compose.yaml up -d --build backend

# 仅启动中间件（不启用 app profile）
docker compose --env-file infra/.env -f infra/compose.yaml up -d
```

改前端后只需重建 `frontend`，不用重打后端 JAR。前端单测：`node --test frontend/tests/*.test.mjs`。

后端常规测试：`mvn -f backend/pom.xml verify`，不需要运行中间件。要验证已初始化的本地 MySQL 表结构，导出 `MYSQL_PASSWORD` 后执行 `mvn -f backend/pom.xml -Dtest=DatabaseSchemaIT test`；这项检查只读，默认不在镜像构建时运行。

Kafka 保留三个节点，只有三个 Kafka 数据卷都为空时才会初始化。如果已有数据卷不齐，先恢复缺失的卷。MySQL 只在空数据卷首次启动时自动执行 [`database/schema.sql`](database/schema.sql)。不要为了重新初始化而删除已有的数据卷。

**可选：导入演示视频。** 先把 `subscribe.mp4` 上传到 RustFS 的 `vibestream-media` 桶根目录，再在本地演示库中执行：

```bash
docker compose --env-file infra/.env -f infra/compose.yaml exec -T mysql \
  sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql -u"$MYSQL_USER" "$MYSQL_DATABASE"' \
  < database/seed.sql
```

## 目录结构

```
frontend/          原生 HTML/CSS/JS、Nginx 与前端单测
backend/           Spring Boot API（Java 21）
database/          schema.sql（当前建表）和 seed.sql（可选演示数据）
infra/             本地 Compose 和环境变量模板
```

## 说明

- 所有压测数据来自**本地单机**环境，不是线上集群；数字用于验证设计取舍，不代表生产容量。
- 未实现：秒传（前端已算 SHA-256，服务端未去重）、内容审核、CDN、DRM。
- 仓库中的 IP、域名、凭据均为占位值，通过环境变量注入。

## License

[MIT](LICENSE)
