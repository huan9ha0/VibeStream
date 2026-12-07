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
| 点赞 | 8,000 RPS | **7,763/s，0 错误，P99 57 ms** | Redis 记状态 + Kafka 异步落库，增量桶聚合 |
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

**1. 点赞：异步写入，按版本防重和防乱序**  
Redis 为点赞或取消操作绑定版本号；Kafka 确认接收后，接口返回 `202 Accepted`。消费端按「用户 + 视频」比对版本，忽略重复或落后的事件；计数增量分桶累积，再批量汇总到 MySQL。

**2. 热评：两级缓存，单次重建**  
热评第一页先读 Caffeine 本地缓存，再读 Redis；都未命中时，同一个视频只允许一个请求查库重建。其他请求再读一次缓存，仍未命中就返回「评论加载繁忙」。Redis 不可用时，应用合并同一视频的并发查询，并限制每个实例的回源并发，保护 MySQL。

**3. 上传：视频直传，后台任务可接续**  
浏览器用预签名 URL 将视频直传 RustFS，后端负责校验和发布。后台任务通过 MySQL 租约领取，处理期间续租；Worker 退出后，符合重试条件的任务在租约到期后可被重新领取。

**4. 播放统计：Redis 计数，异步落库**  
Redis Lua 原子累加播放次数（PV）、记录用于估算独立观众数（UV）的 HyperLogLog 数据，并标记待落库记录，后台再批量同步到 MySQL。日榜单独累加，周榜基于最近 7 天的日榜生成。

**5. 通知：事务提交后推送，慢连接有界**  
通知在数据库事务提交后通过 SSE 推送。每条连接有独立写入线程和有界队列，队列满时断开慢连接；客户端重连时，服务端从数据库恢复未读红点。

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

## License

[MIT](LICENSE)
