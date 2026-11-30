# 点赞完整链路（含消费端）

> 范围：`PUT /api/v1/videos/{videoId}/like` 与 `DELETE` 从 HTTP 接入到 Kafka 消费落库、计数汇总，再到读端展示的全部代码路径。
> 依据：工作区当前代码（HEAD `8040c25` + 未提交改动），逐文件核对，未运行、未压测。
> 本文只覆盖视频点赞；评论点赞（`comment_like`）在代码中尚未实现，见[第 9 节](#9-已知缺口与文档偏差)。

## 1. 一页速览

| 段 | 位置 | 关键动作 | 失败时 |
|---|---|---|---|
| ① 接入 | `SecurityInterceptor` → `VideoLikeController` | 登录 + Origin + CSRF 校验，返回 `202 ACCEPTED` | 401 / 400 / 403 |
| ② 构造命令 | `VideoLikeService.submit` | Redis Lua 原子绑定 `operationId → version` | 400（opId 复用冲突）、500 |
| ③ 写 Kafka | `VideoLikeProducer` | 发 `vibestream-video-like-commands-v1`，key=`userId:videoId` | 503 `MESSAGE_SEND_UNCONFIRMED` |
| ④ 消费编排 | `VideoLikeConsumer` | 批量消费、异常三分类、重试与 DLT | 重投 / 逐条 / 死信 / 停容器 |
| ⑤ 落库 | `VideoLikeConsumeService`（单事务） | 去重、锁桶、增删关系、累加 delta | 整批回滚 + 按策略重试 |
| ⑥ 汇总 | `VideoLikeCountJob` → `VideoLikeCountService` | 每 2s 扫 `dirty=1`，汇总到 `video.like_count` | 保留 dirty 下轮重试 |
| ⑦ 读端 | `VideoFeedService` / `VideoViewerService` | feed 读总数，viewer-states 读关系 | 无缓存，直读 DB |

**一句话语义**：接口返回的 `ACCEPTED` 只表示"命令已被 Broker 接收"，不代表已落库；点赞关系与总数都是最终一致，客户端需本地乐观更新。

## 2. 组件与入口

| 组件 | 文件 | 职责 |
|---|---|---|
| 路由 | [`VideoLikeController.java:24`](../../backend/src/main/java/com/vibestream/video/controller/VideoLikeController.java#L24) | 同一 handler 处理 PUT/DELETE，`liked = "PUT".equals(method)` |
| 鉴权 | [`SecurityInterceptor.java:52`](../../backend/src/main/java/com/vibestream/common/interceptor/SecurityInterceptor.java#L52) | 非只读方法要求登录 + Origin + CSRF |
| 命令构造 | [`VideoLikeService.java:37`](../../backend/src/main/java/com/vibestream/video/service/VideoLikeService.java#L37) | 校验、版本绑定、提交 |
| 版本生成 | [`VersionGenerator.java:9`](../../backend/src/main/java/com/vibestream/common/id/VersionGenerator.java#L9) | MyBatis-Plus `Sequence(1,1)` 雪花 ID |
| 生产 | [`VideoLikeProducer.java:23`](../../backend/src/main/java/com/vibestream/video/mq/VideoLikeProducer.java#L23) | 固定主题、组合 key |
| 消费编排 | [`VideoLikeConsumer.java:68`](../../backend/src/main/java/com/vibestream/video/mq/VideoLikeConsumer.java#L68) | 批量 + 逐条两条路径、nack 重投、DLT |
| 消费落库 | [`VideoLikeConsumeService.java:32`](../../backend/src/main/java/com/vibestream/video/service/VideoLikeConsumeService.java#L32) | `READ_COMMITTED` 单事务 |
| 失败分类 | [`KafkaFailurePolicy.java:38`](../../backend/src/main/java/com/vibestream/common/kafka/KafkaFailurePolicy.java#L38) | 三分类：重试 / 逐条→DLT / 停止 |
| 容器工厂 | [`KafkaConsumerConfig.java:22`](../../backend/src/main/java/com/vibestream/common/config/KafkaConsumerConfig.java#L22) | 再均衡回调、DLT 发布器、停止型 error handler |
| 计数汇总 | [`VideoLikeCountJob.java:37`](../../backend/src/main/java/com/vibestream/video/job/VideoLikeCountJob.java#L37) | 2s 定时扫描 + 有界线程池 |
| 汇总事务 | [`VideoLikeCountService.java:17`](../../backend/src/main/java/com/vibestream/video/service/VideoLikeCountService.java#L17) | 行锁 + 求和 + 清 dirty |
| 配置 | [`application.yml:4`](../../backend/src/main/resources/application.yml#L4) | Kafka / 异步 MVC / 数据源 / Redis |

## 3. 全链路

```mermaid
flowchart TD
    Client(["客户端<br/>乐观更新"]) -->|"PUT / DELETE /videos/{id}/like<br/>X-Operation-Id"| Guard["SecurityInterceptor<br/>登录 + Origin + CSRF"]
    Guard --> Ctl["VideoLikeController<br/>202 ACCEPTED"]
    Ctl --> Svc["VideoLikeService.submit"]
    Svc -->|"Lua 原子绑定"| Redis[("Redis<br/>like:version:{opId}")]
    Svc --> Prod["VideoLikeProducer"]
    Prod -->|"key = userId:videoId"| Topic[["Kafka<br/>video-like-commands-v1"]]
    Topic --> Cons["VideoLikeConsumer<br/>批量 + 失败编排"]
    Cons -->|"整批单事务"| Write["VideoLikeConsumeService"]
    Write --> Ops[("video_like_operation")]
    Write --> Like[("video_like")]
    Write --> Bucket[("video_like_count_bucket<br/>dirty = 1")]
    Cons -.->|"重试耗尽"| DLT[["video-like-commands-v1.DLT"]]
    Bucket -.->|"每 2s 扫 dirty"| Job["VideoLikeCountJob"]
    Job --> Agg["VideoLikeCountService<br/>行锁 + 求和"]
    Agg --> Video[("video.like_count")]
    Video --> Feed["GET /videos/feed<br/>likeCount"]
    Like --> Viewer["GET /videos/viewer-states<br/>liked"]
    Feed --> Client
    Viewer --> Client
```

## 4. 阶段详解

### 4.1 HTTP 接入与鉴权

- 路径 `PUT|DELETE /api/v1/videos/{videoId}/like`，无请求体；必须带 `X-Operation-Id`（36 位 UUID）。
- `SecurityInterceptor`：该路径不是公开读、也不是匿名写，因此走 `StpUtil.checkLogin()`；非 `GET/HEAD/OPTIONS` 再校验 `RequestOriginVerifier` 与 `SessionCsrfService`（请求头 `X-CSRF-Token`）。CSRF 或 Origin 不通过由 `SecurityExceptionHandler` 返回 403。
- 请求编号 `requestId` 由拦截器写入请求属性，贯穿响应与日志。
- 控制器返回 `CompletableFuture`，Servlet 进入异步模式（`spring.mvc.async.request-timeout: 15s`）；响应状态固定 `202`，并显式设置 `Cache-Control: no-store`。
- 参数层面的两种失败：
  - `X-Operation-Id` 缺失 → `MissingRequestHeaderException` 属于 `ErrorResponse`，`GlobalExceptionHandler` 原样抛出，由框架返回 **400（非统一 JSON）**；
  - 长度或格式不是 UUID → `INVALID_ARGUMENT` 统一 400。
- `videoId` 必须先于 opId 校验：`videoId == null || <= 0` → 400 "视频ID必须大于0"。

响应体：

```json
{
  "code": "ACCEPTED",
  "message": "操作已接收",
  "data": { "operationId": "…36 位…", "status": "ACCEPTED" },
  "requestId": "…"
}
```

### 4.2 命令构造与版本绑定

[`VideoLikeService.submit`](../../backend/src/main/java/com/vibestream/video/service/VideoLikeService.java#L37) 做三件事：

1. `StpUtil.getLoginIdAsLong()` 取当前用户（不信任请求体里的 userId）。
2. 规范化 opId：长度必须 36 且能 `UUID.fromString().toString()` 回写相等，否则 400。
3. 在 Redis 上原子绑定版本：

```text
key   = vibestream:like:version:<operationId>
value = "<userId>:<videoId>:<liked>:<snowflake version>"
脚本  = GET 命中则原样返回；否则 SET 并返回候选值（Lua 保证原子）
```

- 同一 opId 重试（例如客户端收到 503 后用原编号重发）→ 拿到**同一个 version**，后续消费端可安全去重。
- 同一 opId 换用户/视频/方向 → 前缀不匹配，400 "同一个操作编号不能用于不同的操作"。
- version 由 `Sequence(1L, 1L)` 生成（单实例假设），在消费端用于"旧操作不覆盖新操作"。

### 4.3 写入 Kafka

```java
TOPIC = "vibestream-video-like-commands-v1";
key   = command.userId() + ":" + command.videoId();
```

- 消息体：`VideoLikeCommand(operationId, userId, videoId, liked, version)`，JSON 序列化，不写类型头。
- 生产者配置：`acks=all`、`enable.idempotence=true`、`linger.ms=5`、`max.block.ms=1000`、`request.timeout.ms=5000`、`delivery.timeout.ms=10000`。
- 组合 key 的作用：同一 `(user, video)` 永远进同一分区，因而**同一关系上的操作严格有序**；不同视频可并行。
- 只有 Broker 确认（`SendResult`）后才组装 202 响应；失败映射：
  - 可重试的 `RetriableException` → 503 `MESSAGE_SEND_UNCONFIRMED`，文案明确要求"使用原操作编号重试"；
  - 其他 Kafka 异常 → 500；
  - 异步等待超过 15s → 503 `REQUEST_TIMEOUT`。

### 4.4 消费端 A：`VideoLikeConsumer` 的失败编排

监听配置：`batch` 模式、`ack-mode: manual_immediate`、`concurrency: 4`、`max-poll-records: 100`、`max.poll.interval.ms: 300000`、消费组 `vibestream-video-like-writer-v1`。

正常路径：整批交给 `consumeService.consumeBatch(records)` → 一个事务提交 → `acknowledge()` 整批 → offset 提交。**ACK 在业务 catch 之外**，避免把"提交失败"误判成"业务失败"。

异常路径（每次失败都重新分类，`KafkaFailurePolicy`）：

| 分类 | 触发 | 动作 |
|---|---|---|
| `RETRY_FOREVER` | DB 连接失败/断开、连接池等待超时（1040/1203）、SQLState `08*` | `nack(0, 5s)`，整批重投，不降级逐条 |
| `RETRY_THEN_DLT` | 消息字段非法、死锁/锁等待（1213/1205）、语句或事务超时 | 转逐条模式，每条独立事务 |
| `STOP` | NPE/ClassCast/IllegalArgument/SSL/证书、未列入的 MySQL 错误码、权限或 SQL 配置错误、未知异常 | 抛出 → `CommonContainerStoppingErrorHandler` 停止容器，等人工排查 |

逐条模式（`consumeSequentially`）细节：

- 先把整批 offset 区间记入 `sequentialUntil`，后续重投只处理未确认的尾部；
- 同一 offset 最多重试 `MAX_RETRIES = 3` 次，每次 `nack(index, 5s)`；
- 第 4 次失败进入"待发死信"状态：`DeadLetterPublishingRecoverer` 发到 `…v1.DLT`，**保持原分区**，发送成功才 `acknowledge(index)`；
- DLT 发送本身失败：可重试 → `nack` 继续等；不可重试 → 停止容器；
- 单次监听调用有 30s 预算，到下一条前检查，超时 `nack(index, 0)` 交回容器；
- 状态按**消费线程 + 分区**隔离（`ThreadLocal`），再均衡 `onPartitionsAssigned/Revoked/Lost` 维护，`ConsumerStoppedEvent` 同步清理；
- 日志：首次失败 ERROR，持续故障每分区每阶段最多 60s 一条，恢复时 INFO。

### 4.5 消费端 B：`VideoLikeConsumeService` 的事务

`@Transactional(rollbackFor = Exception.class, isolation = READ_COMMITTED, timeout = 30)`，整批一个事务，顺序固定：

1. **校验**（在任何读之前）：userId/videoId > 0、`liked` 非空、version > 0、opId 是规范 UUID、**消息 key 必须等于 `userId:videoId`**。
2. **去重**：`selectProcessedIds` 查库中已处理的 opId，再与本批已见 opId 合并去重。
3. **可见性过滤**：一次 `selectPublishedIds` 拿到 `status = 0` 的视频集合，非发布态记 `VIDEO_NOT_FOUND`。
4. **锁桶**（仅针对已发布视频的操作，含最终状态不变的操作）：按 `(videoId, partitionId)` 升序 `ensureBuckets`，`ON DUPLICATE KEY UPDATE` 对已有行取排他锁并持有到事务结束 —— 固定顺序避免死锁。
5. **读最新版本**：`selectLatestVersions` 取每个 `(user, video)` 已 `APPLIED` 的 `MAX(version)`。
6. **判定每条**：`command.version() <= latest` → `IGNORED_STALE`；未发布 → `VIDEO_NOT_FOUND`；否则 `APPLIED`，并把批内最新版本推进到内存 map。
7. **写操作记录**：`insertBatch` 一次插入，主键 `operation_id` 唯一 —— 并发/重投的重复插入会直接报错回滚，阻止后面的计数修改。
8. **计算变化**（只算不写）：`selectLikesForUpdate` 锁住涉及的 `video_like` 行；按消息顺序在内存里推演每条关系的最终状态，并 `merge` 每个桶的 `+1/-1`。
9. **落关系**：最终仍点赞 → `upsertLikes`（重复点赞刷新 `created_at`）；最终取消且原先存在 → `deleteLikes`。
10. **累加计数**：`addDeltas` 执行 `like_count = like_count + delta, dirty = 1`；合并后 `delta = 0` 的桶被过滤。

关键点：

- 事务边界止于本方法；**Kafka offset 由容器在方法正常返回后提交**，不是数据库事务的一部分。
- 视频删除与点赞消费之间**没有强一致**：消费按"读取时的视频状态"过滤，删除后的展示仍要靠 `status` 过滤兜底。
- `IGNORED_STALE` / `VIDEO_NOT_FOUND` 也写操作记录，因此重复投递同样被去重吸收。

### 4.6 计数汇总：`VideoLikeCountJob` + `VideoLikeCountService`

- 定时：`fixedDelay = 2000ms`，`initialDelay = 5000ms`；`@EnableScheduling` 在 `VideoLikeCountTaskConfig` 上开启。
- 扫描：`SELECT DISTINCT video_id … WHERE dirty = 1 AND video_id > afterVideoId ORDER BY video_id LIMIT 100`；游标 `afterVideoId` 只在扫描线程内读写。
- 执行：`videoLikeCountExecutor`（core=2, max=2, queue=100, `AbortPolicy`, 关闭等待 30s）。提交被拒绝 → 记录并 `break`，游标停在最后提交的 ID，未提交的不会被跳过。
- 单视频汇总 `refreshCount(videoId)`（独立事务）：
  1. `SELECT status FROM video WHERE id = ? FOR UPDATE`（视频不存在 → 抛错回滚，dirty 保留）；
  2. `SELECT … FROM video_like_count_bucket WHERE video_id = ? ORDER BY partition_id FOR UPDATE`；
  3. 无桶 → 返回；无 `dirty = 1` → 返回（空转）；
  4. 求和 → `UPDATE video SET like_count = ? WHERE id = ? AND status = 0`；
  5. 清除本次锁定分桶的 `dirty`。
- 单个视频失败只记录日志，事务回滚后 dirty 仍在，下一轮（2s 后）自动重试。
- 游标收敛：本轮 `videoIds` 少于 100 且全部提交成功 → 游标归零；否则从 `lastSubmittedId` 继续。

> 注：`VideoLikeCountService` 第 44 行注释写"已删除的视频不再更新展示数量"，但代码条件是 `if (status == 0)`——`status = 0` 是**已发布**。实际行为以 SQL 的 `AND status = 0` 为准：已发布视频回写总数，已删除视频跳过更新但同样清 dirty。注释与判断方向相反，属待修正的文档瑕疵。

### 4.7 读端：谁在"消费"这个结果

| 读端 | 数据来源 | 可见性 | 代码 |
|---|---|---|---|
| 推荐流 | `video.like_count` | 汇总后 ≤ 2s（+ 消费延迟）可见 | [`VideoMapper.selectFeed`](../../backend/src/main/java/com/vibestream/video/mapper/videofeed/VideoMapper.java#L15) |
| 个人状态 | `video_like` 关系 | 消费事务提交后可见，与总数无原子关系 | [`VideoViewerMapper`](../../backend/src/main/java/com/vibestream/video/mapper/viewer/VideoViewerMapper.java#L12) |
| 客户端 | 两个接口的组合 | 先乐观 +1，再靠状态接口收敛 | [`design/api.md:215`](../../design/api.md) |

- 两个读接口都设 `Cache-Control: no-store`，当前**没有缓存层**（`design/video-viewer-api.md:26` 明确"当前未实现缓存"）。
- 点赞接口不返回实时总数（与 `design/api.md:115` 的旧契约不同，见第 9 节），前端按操作本地增减。
- 已设计但未实现：`GET /me/liked-videos`。因此"我点过哪些"目前只能靠 `viewer-states` 逐批查询。

## 5. 时序（正常路径 + 异步落库）

```mermaid
sequenceDiagram
    autonumber
    participant C as 客户端
    participant G as SecurityInterceptor
    participant S as VideoLikeService
    participant R as Redis
    participant K as Kafka
    participant L as VideoLikeConsumer
    participant D as MySQL
    participant J as VideoLikeCountJob

    C->>G: PUT /videos/100/like（X-Operation-Id + CSRF）
    G->>G: 登录 / Origin / CSRF
    G->>S: submit(100, opId, liked=true)
    S->>R: EVAL 绑定版本（key = opId）
    R-->>S: version（首次创建或复用旧值）
    S->>K: send(topic, key=userId:100, command)
    K-->>S: SendResult（acks=all）
    S-->>C: 202 ACCEPTED {operationId, status}

    Note over K,L: 异步段，与 HTTP 响应无因果关系
    K->>L: 批量 poll（≤100 条，4 并发）
    L->>D: BEGIN
    L->>D: 去重 / 锁桶 / 读最新版本
    L->>D: 插操作记录 + 增删关系 + 累计 delta
    L->>D: COMMIT
    L->>K: acknowledge 并提交 offset

    J->>D: 每 2s：取 dirty 视频
    J->>D: 锁 video 行 + 锁该视频全部桶
    J->>D: UPDATE video.like_count, dirty = 0

    C->>D: 下次 feed / viewer-states 读到新值
```

## 6. 涉及的表

| 表 | 作用 | 关键约束 / 字段 | 定义位置 |
|---|---|---|---|
| `video_like` | 点赞关系，取消即删除 | PK `(user_id, video_id)`；`created_at` 表示最近一次点赞 | [`schema.sql:83`](../../database/schema.sql#L83) |
| `video` | 展示用总数 | `like_count >= 0`；`status` 0 已发布 / 1 已删除 | [`schema.sql:58`](../../database/schema.sql#L58) |
| `video_like_operation` | 操作去重 + 版本水位 | PK `operation_id`；`result_code ∈ {APPLIED, IGNORED_STALE, VIDEO_NOT_FOUND}`；`version` | **仓库内无 DDL**，只有主键迁移脚本 [`alter-like-operation-primary-key.sql`](../../database/alter-like-operation-primary-key.sql) |
| `video_like_count_bucket` | 分片计数 | `(video_id, partition_id)` 唯一；`like_count`、`dirty` | **仓库内无 DDL** |

`video_like` 的 `liked` 字段与 `ck_video_like_liked` 约束已在迁移中移除（[`alter-video-like-remove-liked.sql`](../../database/alter-video-like-remove-liked.sql)），"存在即点赞"。

## 7. 幂等、顺序与一致性

| 风险 | 保证手段 | 边界 |
|---|---|---|
| 客户端重复提交 | 客户端复用 `X-Operation-Id`；Redis 返回同一 version | 客户端必须真的复用；换新 opId 会被当作新操作 |
| 消息重投 / 再均衡 | `operation_id` 主键 + `selectProcessedIds` 去重 | 依赖操作记录不被清理 |
| 乱序 / 旧操作覆盖 | key 同分区保序 + `version` 单调 + `IGNORED_STALE` | 分区数调整需重新评估顺序与计数归属 |
| 同批反复操作 | 内存顺序推演，只落最终状态；delta 合并 | — |
| 热点行竞争 | 按分区拆分计数桶，消费端只改桶不改 `video` 行 | 桶数 = 分区数 |
| 计数与关系一致 | 同一事务内改关系 + delta | 提交是原子的，读取不是 |
| 总数与桶一致 | 定时汇总（2s）+ 行锁 | 窗口内 feed 显示旧值 |
| 进程崩溃 | 事务未提交则全回滚；重试计数与待发 DLT 状态**不持久化** | 崩溃后可能重新执行业务（幂等兜底） |

## 8. 失败与恢复矩阵

| 情况 | 现象 | 处理 | 恢复动作 |
|---|---|---|---|
| Broker 不可用 / 发送超时 | 503 `MESSAGE_SEND_UNCONFIRMED` | 命令可能已写入 | 用原 opId 重试 |
| 异步等待超 15s | 503 `REQUEST_TIMEOUT` | 结果未知 | 同上 |
| MySQL 断开 / 连接池耗尽 | 消费端 `RETRY_FOREVER` | 每 5s 整批重投 | DB 恢复后自动继续 |
| 单条消息字段非法 | `RETRY_THEN_DLT` | 逐条重试 3 次 → DLT | 人工核对后按原分区重放 |
| 死锁 / 锁等待 / 语句超时 | `RETRY_THEN_DLT` | 逐条独立事务重试 | 通常自愈 |
| 权限 / SQL 配置 / 程序错误 | `STOP` | 容器停止，不再消费 | 修复后人工重启 |
| 汇总任务失败 | 单视频 ERROR 日志 | 事务回滚，dirty 保留 | 2s 后自动重试 |
| 消费者重启 / 分区迁移 | 重试计数清零 | 可能重复执行业务 | 靠 opId + version 收敛 |

失败分类的语义细节（哪些异常必须停止、哪些必须一直重试）见 [`KafkaFailurePolicy.java:38`](../../backend/src/main/java/com/vibestream/common/kafka/KafkaFailurePolicy.java#L38)；设计口径见 [`design/business-flows.md:161`](../../design/business-flows.md)。

## 9. 已知缺口与文档偏差

按影响排序，均已核对代码，未运行验证：

1. **两张表的 DDL 缺失**：`video_like_operation`、`video_like_count_bucket` 在 `database/schema.sql`（8 张表）里没有定义，仓库也只有一条主键迁移脚本。新环境按现有脚本建库会直接消费失败。
2. **接口契约与实现漂移**：`design/api.md:115` 仍写 `PUT /videos/{id}/like → {videoId, liked, likeCount}` 的同步语义；实现返回 `202 + {operationId, status}`，不返回数量。对已删除视频，设计写"404 VIDEO_NOT_FOUND"，实现是**先 202 接收**、消费时记 `VIDEO_NOT_FOUND`，HTTP 层不会得到 404。
3. **`ACCEPTED` 之后没有结果查询接口**：`video_like_operation.result_code` 只用于去重与版本水位，没有对外的"操作结果查询"接口，客户端只能靠重试幂等与 `viewer-states` 收敛（roadmap 里这条仍标为待补）。
4. **Redis 版本键无 TTL**：`vibestream:like:version:<opId>` 永不过期，每次点赞新增一个 key，长期会无限增长；也没有清理策略。语义上又不能随意删（删了重放会重新生成新 version）。
5. **计数汇总的注释方向错了**（见 4.6 注），`if (status == 0)` 与注释描述的意图相反。
6. **强一致表述风险**：视频删除与点赞消费没有强一致；若文档写"删除后点赞一定失败"就是错的，只有"删除后不再展示、消费按读到的状态过滤"。
7. **评论点赞未实现**：`comment_like`、`comment.like_count` 有表结构，`com.vibestream.comment` 只有 `package-info.java`。
8. **单实例假设**：`Sequence(1,1)` 的 workerId 固定、`afterVideoId` 游标只在单进程内存、`ThreadLocal` 失败状态不跨实例，多实例部署前需重新评估（至少 version 生成与汇总游标）。

## 10. 手动验证路径

前置：`docker compose -f infra/compose.yaml up -d`（MySQL 3307 / Redis 6380 / Kafka 9092 / RustFS 9000），并在 `backend` 下 `mvn spring-boot:run`。

1. 取 CSRF：`GET /api/v1/auth/csrf`，保存 cookie 与 `X-CSRF-Token`。
2. 点赞：`curl -X PUT http://localhost:8080/api/v1/videos/1/like -H "X-Operation-Id: <uuid>" -H "X-CSRF-Token: <token>" -H "Origin: http://localhost:8080" -b cookies.txt` → 期望 202 `ACCEPTED`。
   注意：`RequestOriginVerifier` 要求带 `Origin`（或 `Referer`）且命中 `app.security.allowed-origins`（默认 `http://localhost:8080`），否则直接 403 `CSRF_INVALID`。
3. 看消息：`kafka-console-consumer --topic vibestream-video-like-commands-v1 --from-beginning`（key 应为 `userId:videoId`）。
4. 查库四连：
   - `video_like_operation`：一条 `APPLIED`；
   - `video_like`：关系存在；
   - `video_like_count_bucket`：对应 `(video_id, partition_id)` 的 `like_count`、`dirty`；
   - `video.like_count`：≤ 2s 后更新。
5. 重放同一 opId 再发一次 → 仍 202，`video_like` 与计数不重复增加。
6. 故意发一条 `liked` 缺失或 UUID 非法的消息 → 观察逐条重试 3 次后进入 `…v1.DLT`。
7. 停 MySQL 再点赞 → 观察 5s 间隔 re-poll 与恢复后的自动继续（这条 `design/business-flows.md:185` 的联调清单还没跑过）。

## 11. 文件索引

```
backend/src/main/java/com/vibestream/
├── video/
│   ├── controller/VideoLikeController.java      # 202 入口
│   ├── service/VideoLikeService.java            # 版本绑定 + 发送
│   ├── service/VideoLikeConsumeService.java     # 消费事务核心
│   ├── service/VideoLikeCountService.java       # 汇总事务
│   ├── job/VideoLikeCountJob.java               # 2s 扫描
│   ├── mq/VideoLikeCommand.java                 # 消息体
│   ├── mq/VideoLikeProducer.java                # 生产者
│   ├── mq/VideoLikeConsumer.java                # 批量/逐条/DLT
│   ├── mapper/VideoLikeMapper.java              # 关系 + 视频计数 SQL
│   ├── mapper/VideoLikeOperationMapper.java     # 去重 + 版本水位
│   ├── mapper/videolikecount/*                  # 桶相关
│   └── mapper/viewer/*                          # 个人状态读
├── common/
│   ├── kafka/KafkaFailurePolicy.java            # 异常三分类
│   ├── config/KafkaConsumerConfig.java          # 容器 + DLT
│   ├── config/VideoLikeCountTaskConfig.java     # 线程池
│   ├── interceptor/SecurityInterceptor.java     # 鉴权 + CSRF
│   ├── exception/GlobalExceptionHandler.java    # 503/500 映射
│   └── id/VersionGenerator.java                 # 雪花版本
└── resources/application.yml                    # Kafka / 异步 / DB / Redis

database/{schema.sql, alter-like-operation-primary-key.sql, alter-video-like-remove-liked.sql}
design/{business-flows.md, api.md, database.md, backend-highlights-roadmap.md}
```
