# 双应用：热评缓存与异步点赞压测

目标：固定两个应用实例，测业务成功 QPS、成功请求 P95/P99、错误率，以及 Kafka 消费能力与最终数据正确性。这里只验证评论读取和视频点赞，不声称验证整个视频平台。

## 已实现的环境

`infra/loadtest/compose.yaml` 使用独立项目 `vibestream-loadtest` 和独立数据卷：Nginx → app-1/app-2 → MySQL、Redis、Kafka、RustFS。另有 Prometheus、Grafana、cAdvisor、node-exporter 和 MySQL/Kafka/Redis exporter。K6 按需运行。

- Java 21 通用镜像默认安装 Linux FFmpeg；本评论/点赞压测配置通过 `INSTALL_FFMPEG=false` 跳过媒体工具及其大量依赖，媒体后台任务也已关闭。容器通过服务名通信。两个应用的会话、CSRF 凭证、热评缓存共享 Redis。
- 单节点 KRaft Kafka；主 Topic 与 DLT 均为 **8 分区、1 副本**，应用各 4 个消费者，使用相同 group-id。实验过程中不能更改分区数：消息 key 到分区的映射与计数桶相关。
- 应用每份内存上限 1.5 GiB / 堆 768 MiB / 3 CPU；MySQL 2 GiB / buffer pool 1 GiB / 3 CPU；Kafka 1.5 GiB / 堆 512 MiB / 2 CPU。两份 Hikari 各 16 个连接。其余限制见 Compose。
- 默认 1000 个视频，每个 100 条一级评论。请求分布由 `DIST` 决定：`zipf`（默认，s=0.8，接近真实长尾）或 `hot`（旧的「80% 打视频 1」）。数据规模可用 `VIDEOS` 覆盖。素材只有数据库占位数据，不提供播放文件。
- profile `loadtest` 禁用媒体处理、清理及上传事件后台轮询，避免当前缺少上传表的初始化脚本导致持续报错或干扰实验；点赞计数汇总正常运行。上传接口不在本环境验收范围内。
- 热评缓存已改为「Caffeine 本地缓存 + Redis 两级」，本地缓存 200 条 / 5 秒 TTL，最大回源并发每实例 8。评论接口**没有**前置令牌桶限流（已移除）；点赞接口按用户 10 次/秒、突发 20 限流。报告需写明这些配置。
- 数据库、Redis 和 Kafka 不暴露宿主机端口。HTTP、Grafana、Prometheus 仅绑定本机；管理端口 9090 仅供容器网络采集。Nginx 不开放 Actuator。

## 多实例检查结论

| 项目 | 结论与处理 |
|---|---|
| 点赞版本 | 原来所有进程 `Sequence(1,1)`，可能同毫秒碰撞；只分配不同 worker-id 仍不能保证跨实例版本随请求递增。改为 Redis Lua 原子分配全局递增版本并绑定 operation-id，原 Snowflake 仅作为兼容旧版本的下界种子。按十进制字符串比较，避免 Lua double 丢失 long 精度。 |
| 点赞重试 | 同一 operation-id 保留同一版本；绑定用户、视频、目标状态不符仍拒绝。新操作分配及绑定在一次 Lua 中完成，Redis 不可用时不发送消息。 |
| 消费并发 | 同一用户/视频作为 Kafka key，同组消费者互斥分配分区；事务保存操作、关系和分桶。重平衡后可能重投，通过操作唯一约束和版本过滤处理。需现场再验证。 |
| 计数汇总 | `SELECT video ... FOR UPDATE` 后锁定分桶；双实例会重复扫描，但汇总串行、dirty 在事务内清除，不会直接把计数加两次。没有盲目加入分布式锁。 |
| 热评缓存 | 共享 Redis + Redisson 重建锁，失效删除缓存和重建 token，避免失效后的旧重建覆盖；故障冷却、信号量和降级合并是每实例状态，两实例总回源上限加倍，需要观察 MySQL。 |
| 后台任务 | 上传领取已有 `SKIP LOCKED` + 租期 + 版本 fencing；普通媒体清理的 AtomicBoolean 只约束单进程，多个实例仍可能重复清理。此次通过专用 profile 关闭媒体后台任务，未声称这些链路全部支持双实例。 |
| Redis 容量 | 原有 operation-id 绑定不设 TTL，本次保持幂等语义。长时间高吞吐会持续增长；Redis 使用 noeviction，避免把会话/版本当普通缓存淘汰。容量增长必须记录，后续需要单独设计幂等记录保留与清理策略。 |

版本修复以两个实例**全部升级**为前提，不支持新旧实现混跑；Redis 版本状态属于业务状态，不能在运行中随意清空。单节点结果不代表多副本 Kafka 的持久性或性能。

## 启动与冒烟

在项目根目录执行。需要 sudo 的命令请在本机终端输入密码，不要向聊天发送密码。

```bash
python3 loadtest/prepare.py
sudo bash loadtest/compose.sh up -d --build
sudo bash loadtest/compose.sh ps
python3 loadtest/users.py --users 200
python3 loadtest/smoke.py
```

`prepare.py` 已生成本地随机凭据和 SQL，不覆盖已有文件，不包含真实业务数据。账号注册/登录通过真实 CSRF 流程完成，预备阶段不计入测量。k6 运行用户取 prepare 时的 UID/GID，避免 sudo 写出不能读取的测试结果。不要用 sudo 执行 prepare/users。

冒烟会让同一会话穿过两个应用：重试同一点赞操作、拒绝复用 operation-id 改变目标状态、再取消点赞，并检查 `X-Upstream` 确实出现两个后端。接下来跑一轮小流量点赞并执行对账，才算完整冒烟通过。

- 应用：<http://localhost:8080>
- Grafana：<http://localhost:3000/d/vibestream-loadtest>，账号 `admin`，密码在 `infra/loadtest/.env` 的 `GRAFANA_PASSWORD`。
- Prometheus targets：<http://localhost:9091/targets>。**全部 7 个 target 必须 UP**；容器 CPU/内存必须出现 app-1、app-2、mysql、kafka 数据，不能把缺失曲线当作零负载。

构建执行单元测试，排除旧 `VibeStreamApplicationTests`：它依赖外部开发库且硬编码仅 8 张表，已经与当前 schema 不符。`*IT` 仍需专用外部服务，不包含在默认单元测试通过的声明里。

当前 Linux 主机的代理只监听 `127.0.0.1:12450`，建议用已配好的启动脚本：

```bash
sudo bash loadtest/up-proxy.sh
```

脚本同时配置构建客户端代理、apt 的代理构建参数，以及 Maven 的 settings.xml 代理。仅构建阶段使用 host 网络，让 RUN 步骤能访问宿主机的回环代理；应用运行时仍使用 Compose 隔离网络。应用镜像只构建一次，随后启动两个实例。Maven 依赖使用 BuildKit 缓存挂载，失败重试可复用已经下载的依赖。首次启用该缓存仍需下载依赖。

如代理端口不同：`sudo env LOADTEST_PROXY_PORT=端口 bash loadtest/up-proxy.sh`。默认关闭可选 Bake 委派，当前 Compose 的 deprecated 提示不是构建失败原因；BuildKit 仍启用。普通无代理环境仍可使用 `compose.sh up -d --build`。

## 可调参数

`run.sh` 透传给 k6，按需覆盖：

| 变量 | 默认 | 说明 |
|---|---|---|
| `MAX_VUS` | 200 | 并发 VU 上限；likes 模式需 `sessions.json` 数量 ≥ 该值 |
| `PREALLOC_VUS` | 50 | 预分配 VU；高 RPS 不要盲目调大（每个 VU 有独立 JS 运行时） |
| `VIDEOS` | 1000 | 视频池大小 |
| `DIST` | zipf | 请求分布：`zipf` 或 `hot` |
| `ZIPF_S` | 0.8 | Zipf 形状参数，越大头部越集中 |
| `HOT_RATIO` | 0.8 | 仅 `DIST=hot` 时生效 |
| `P99_MS` | 500 | 延迟阈值 |

点赞模式注意事项：

- 用户数必须够：限流是 **10 次/秒/用户/实例**，压测时每用户速率 ≈ `RPS ÷ 用户数`。用户数不足会测到限流器而不是链路能力。先 `python3 loadtest/users.py --users N`。
- `workload.js` 按迭代轮换用户（`sessions[(vuId + iteration) % N]`），避免固定「一 VU 一用户」导致高 RPS 时每用户速率爆表。

播放上报压测（独立脚本，纯 Redis 写入）：

```bash
sudo env RATE=10000 DURATION=30s MAX_VUS=800 bash -c 'cd ~/VibeStream && bash loadtest/compose.sh run --rm -T \
  -e RATE=10000 -e DURATION=30s -e MAX_VUS=800 \
  -e BASE_URL=http://nginx:8080 -e ORIGIN=http://localhost:8080 \
  k6 run /scripts/plays.js'
```

## 测试顺序（直接双应用）

每轮只跑一种业务，先评论、再点赞。先做 30 秒低流量预热，不把预热报告作为结果；正式每档建议 2 分钟，接近瓶颈后延长至 5 分钟。先 100 → 300 → 600 → 1000 请求/秒；只有错误率、P99 和积压满足要求才继续上调。最高合格档再持续 10 分钟验证内存与积压趋势。

```bash
sudo bash loadtest/run.sh comments 50 30s
sudo bash loadtest/run.sh comments 100 2m
sudo bash loadtest/run.sh comments 300 2m
sudo bash loadtest/run.sh comments 600 2m

sudo bash loadtest/run.sh likes 20 30s
# 使用刚生成的 likes 报告路径；每轮点赞都对账，未清空积压不要继续加压。
sudo python3 loadtest/verify.py loadtest/results/<run-prefix>likes.json
sudo bash loadtest/run.sh likes 100 2m
sudo python3 loadtest/verify.py loadtest/results/<run-prefix>likes.json
```

默认 k6 以恒定到达率发请求，最多 200 VU，每个 VU 独占一个登录用户；点赞和取消交替，每个请求有新 operation-id。它会包含“状态已经是目标值”的操作，报告应明确这一点。如 VU 不够，先检查 P99 和 dropped_iterations；需要扩到 500 VU 时先 `python3 loadtest/users.py --users 500`，再 `sudo env MAX_VUS=500 bash loadtest/run.sh likes 1000 2m`。

默认阈值是实验起点：业务错误率 <1%、成功请求 P99 <500ms、dropped_iterations=0。阈值失败会返回非零，但仍写 JSON。不要只统计 HTTP 202 或总请求数就宣称系统可以持续承受此速率。

### 热评缓存对照

仍保持两个应用实例。先默认缓存开启测一组。然后在 `infra/loadtest/.env` 加 `HOT_COMMENTS_CACHE_ENABLED=false`，执行：

```bash
sudo bash loadtest/compose.sh up -d --no-deps app-1 app-2
# 等两实例 healthy；重建应用后重启 Nginx，让 upstream 解析新的容器地址。
sudo bash loadtest/compose.sh restart nginx
```

相同数据、限流、资源、请求分布下再测一组。该开关仍走**相同热评 SQL、相同排序和相同回源信号量**；不拿 latest 排序冒充无缓存对照。恢复 `true` 后同样重建两实例并重启 Nginx。每组先预热，再取稳定窗口；默认 TTL 20–30s，因此稳定窗口也会覆盖过期重建。缓存读取命中率包含锁内二次查询，是 Redis 读取命中率，不等同于请求级命中率。

### 点赞完成与正确性

`verify.py` 会等待 Kafka lag=0、dirty 分桶清零、本轮记录数量至少达到 HTTP 成功受理数，再比较：

1. 本轮唯一操作记录数与成功受理数；超时但实际发送成功会导致两者不等，报告保留为待解释异常，不静默算成功。
2. 每个用户/视频最后 APPLIED 版本的目标状态与 `video_like`。
3. 点赞关系数、分桶求和、`video.like_count` 三者一致。
4. 本轮无非法业务结果，DLT 从建环境以来一直为空。

监控的“消息创建 → 数据库提交 P99”包含排队和事务提交，**不包含 HTTP 请求开始至创建消息的耗时，也不包含展示计数定时汇总**；重投记录会再次被观察。数据库消费 records/s 包含去重后空事务返回的重投记录，不是唯一业务写入 QPS。真实唯一操作数用数据库对账。verifier 的 drainCheckSeconds 从执行 verifier 开始计算，并包含采集确认时间，不能当作精确单条最终一致性延迟。

## 监控与报告

Grafana 已预置：接口 QPS/P99/错误与限流、热评 Redis 读取命中率和 SQL 回源速率、Kafka 写入/消费/积压/DLT、消息到提交 P99、批次失败、容器 CPU/内存、主机 CPU/可用内存、JVM 堆/GC、Hikari 活跃和等待、MySQL QPS/线程/行锁等待/buffer pool 物理读、Redis 内存/命令吞吐。

每轮保留 `loadtest/results/*.json` 及 `.verification.json`，同时在 Grafana 固定该轮起止时间观察曲线。结果填写：

| 场景 | 缓存 | 目标 RPS | 成功 QPS | P99 ms | 错误率 | 丢弃迭代 | Kafka lag 趋势/峰值 | 提交 P99 | CPU/内存峰值 | MySQL QPS/锁等待 | 对账 |
|---|---|---:|---:|---:|---:|---:|---|---:|---|---|---|
| 待实际运行 | | | | | | | | | | | |

同时记录 git revision/未提交补丁、镜像 digest、资源限制、数据规模、`DIST`/`ZIPF_S`、缓存开关、分区数、并发数、批大小、测试时长。k6 与服务同机争抢 CPU，笔记本电源模式/温度也会影响结果；先用主机和压测容器监控确认发生瓶颈的位置。停止用 `sudo bash loadtest/compose.sh down`，默认保留卷，不提供自动删库命令。

实现参考：[Spring Boot metrics](https://docs.spring.io/spring-boot/3.5/reference/actuator/metrics.html)、[MySQL exporter](https://github.com/prometheus/mysqld_exporter)、[Kafka exporter](https://github.com/danielqsj/kafka_exporter)。

## 本次验证状态（2026-11-18）

- 临时 JDK 21 / Maven 构建成功：148 项测试中 145 项通过、3 项条件跳过；旧外部数据库测试被显式排除。
- 真实 Redis 8.0.5 临时进程执行生产 Lua：4 项回归通过，覆盖 1000 次并发唯一分配、重复绑定、时钟种子回退、旧绑定兼容。部署镜像为 Redis 7.4，仍须做容器冒烟。
- Compose 配置解析、YAML/JSON、Python/JavaScript/Shell 语法检查通过。
- 尚未启动这套 Docker 环境，未验证 MySQL 初始化、采集目标、应用健康和业务端到端流程；没有实测 QPS/P99 或容量结论。当前用户无 Docker socket 权限，sudo 需要在用户本机终端输入密码。

首次启动时，Kafka exporter 对尚未提交位点的分区可能返回 lag=-1。对账和看板对此使用 Topic 末端 offset 作为待处理量（空分区为零），防止负数抵消真实积压。
