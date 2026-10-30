# MQ 收据消费样例

- 范围与类型已预先确认：MQ 消费 + 异步 + 持久化 + 本地事务；不含生产者。
- 教学源码：[mq_flow.py](fixtures/mq_flow.py)；Pika 通道基线为 1.3.2，标准库基线为 Python 3.12，不代表目标项目或生产实现。
- 样例故意保留阻塞等待、无重试上限和重复编号内容不校验，说明应暴露现状，不能替代码美化。

## 面试速览页

- 一句话：手动确认消费，回调将收据写入工作线程，提交后才 ACK；非法载荷不重排，数据库失败重排。
- 面试可讲：提交后确认配合 event_id 唯一键减少重投造成的重复记录；它没有实现端到端 exactly-once。
- 边界：Future.result 仍阻塞消费回调，长任务可能影响连接处理；队列和 Broker 策略不能从源码完全确定。

## 业务总览

```mermaid
flowchart LR
    B["Broker队列"] --> C["消费回调"]
    C --> P["工作线程池"]
    P --> D["SQLite收据"]
    C -->|手动确认| B
```

```mermaid
sequenceDiagram
    participant B as Broker
    participant C as 连接所属线程
    participant W as 收据工作线程
    participant D as SQLite
    B->>C: 投递消息
    C->>W: submit写收据
    Note over C: result阻塞等待
    W->>D: 插入并提交
    D-->>W: 提交成功
    W-->>C: Future完成
    C->>B: basic_ack
```

| 阶段 | 职责 | 输入 → 输出 | 类型 |
|---|---|---|---|
| S1 | 消费并保存收据 | 消息字节 → 收据行与确认 | MQ、异步、持久化、事务 |

```mermaid
flowchart LR
    B["消息字节"] -->|decode_event| C["收据命令"]
    C -->|persist_event| R["收据行"]
    R -->|ReceiptConsumer.on_message| A["ACK或NACK"]
```

这里“ACK或NACK”是调用结果，不是实体 status 字段；不画虚构状态机。命令提交为 0 行也会 ACK，表示重复编号被忽略。

## 阶段 S1 消费并保存

### 一句话定位与主图

回调按结果确认或重排消息，配置入口为 [consume](fixtures/mq_flow.py#L56)；生产发送和 Broker 确认不在源码范围。

```mermaid
flowchart TD
    M["收到消息"] --> V["decode_event"]
    V -->|合法| W["提交工作任务"]
    V -->|InvalidEvent| N["NACK不重排"]
    W -->|提交成功| A["ACK"]
    W -->|sqlite3.Error| R["NACK重排"]
    W -->|未捕获异常| F["退出消费循环"]
    A -->|确认失败| F
    R -->|确认失败| F
    N -->|确认失败| F
    F --> C["关闭连接"]
```

NACK 不重排后的去向取决于 Broker 死信策略；本代码不声明 DLX，不能写成“必进死信”。

### 数据变形链路图

复用总览数据图：decode_event 保留 event_id 与 quantity；persist_event 按 event_id 唯一插入，返回 rowcount，不把结果数量发给生产者。

### 方法解剖卡片

<a id="component-mq-register"></a>
首次通道注册位于 [consume](fixtures/mq_flow.py#L56)：

```python
channel.queue_declare(queue="receipt", durable=True)
channel.basic_qos(prefetch_count=1)
channel.basic_consume(
    queue="receipt", on_message_callback=self.on_message, auto_ack=False
)
```

| 要素 | 说明 |
|---|---|
| 是什么 | Pika BlockingChannel 的声明、流控与回调注册；start_consuming 执行消费分派，connection.channel 获取通道 |
| 此处参数效果 | 队列 receipt，durable=True 不代表消息本身已持久化；prefetch=1 限制未确认投递，auto_ack=False 明确由回调确认；无独立消费线程创建代码 |
| 想改怎么调 | 面试可讲：prefetch 放大会增加未确认工作量，但本回调同步等待，不自动并行；队列参数修改需核对现有声明兼容性 |

<a id="component-mq-life"></a>
首次生命周期控制位于 [63–67 行](fixtures/mq_flow.py#L63)：

```python
try:
    channel.start_consuming()
finally:
    connection.close()
    self.pool.shutdown(wait=True)
```

| 要素 | 说明 |
|---|---|
| 是什么 | Pika 消费循环和连接关闭，加线程池关闭；finally 不等于异常被处理成功 |
| 此处参数效果 | 回调抛出未捕获异常会离开循环并进 finally；连接关闭失败会阻止随后 shutdown，这里无更外层兜底 |
| 想改怎么调 | 面试可讲：增加恢复/告警需明确重连和退出边界；若想保证两次清理都尝试，应嵌套 finally，不能宣称当前已保证 |

<a id="method-mq-consume"></a>
#### ReceiptConsumer.consume(self, connection)

证据：[56–67 行](fixtures/mq_flow.py#L56)。

| 字段 | 内容 |
|---|---|
| 输入 | 调用方创建的 Pika 1.3.2 BlockingConnection；有效连接配置未给出 |
| 输出 | 正常停止或异常传播；无业务响应 |
| 做了什么 | 建通道 → 声明队列 → 配置回调 → 消费循环 → 关闭连接与池 |
| 独特设计 | 面试可讲：手动 ACK 保留业务判断权；若自动 ACK，写库失败时消息可能已被确认；消费分派在连接所属线程，未新建后台消费者 |
| 独特 API | [通道注册](#component-mq-register)、[生命周期](#component-mq-life) |
| 数据结构 | delivery_tag 标识本通道投递，不是跨连接业务幂等键；event_id 才用于去重 |

<a id="component-mq-pool"></a>
首次线程池构造与异步调用分别在 [41–43 行](fixtures/mq_flow.py#L41)、[48 行](fixtures/mq_flow.py#L48)：

```python
self.pool = ThreadPoolExecutor(max_workers=1, thread_name_prefix="receipt")
self.pool.submit(persist_event, command, self.database).result()
```

| 要素 | 说明 |
|---|---|
| 是什么 | ThreadPoolExecutor.submit 返回 Future；Future.result 观察返回值或重新抛任务异常 |
| 此处参数效果 | 1 个工作线程、名称前缀 receipt；result 未给 timeout，阻塞调用者；max_workers 不等于有界排队容量 |
| 想改怎么调 | 面试可讲：去掉 result 不能直接马上 ACK，否则任务未提交就确认；要异步 ACK 还需回到 Pika 连接线程并管理未完成任务 |

<a id="component-mq-ack"></a>
首次确认调用在 [49–54 行](fixtures/mq_flow.py#L49)：

```python
except InvalidEvent:
    channel.basic_nack(method.delivery_tag, requeue=False)
except sqlite3.Error:
    channel.basic_nack(method.delivery_tag, requeue=True)
else:
    channel.basic_ack(method.delivery_tag)
```

| 要素 | 说明 |
|---|---|
| 是什么 | basic_ack/basic_nack 在当前通道确认或拒绝该投递；不是生产发送确认 |
| 此处参数效果 | 非法载荷不重排；DB 异常重排；成功或重复插入均 ACK。requeue=False 是否死信取决于 Broker 配置，不能仅凭此调用确定 |
| 想改怎么调 | 面试可讲：无限重排可能形成热循环，需另建有限重试与失败处理；确认 API 的异常不会被前面的同层 except 再次捕获 |

<a id="method-mq-callback"></a>
#### ReceiptConsumer.on_message(self, channel, method, properties, body: bytes)

证据：[45–54 行](fixtures/mq_flow.py#L45)。

| 字段 | 内容 |
|---|---|
| 输入 | 当前通道、投递元数据、未使用的 properties、消息字节 |
| 输出 | ACK/NACK 调用；未捕获错误继续向消费循环传播 |
| 做了什么 | 解析 → 提交 persist_event → 等待 → 根据异常或成功确认 |
| 独特设计 | 面试可讲：提交后确认，避免先 ACK 再写库丢处理；这只是顺序机制，不保证端到端 exactly-once。<br>线程：连接所属线程 → receipt 工作线程；ACK 回连接线程。<br>原线程：result 无超时阻塞，长任务可能影响连接循环。<br>异步异常：Future 保存，result 重抛；sqlite3.Error 被此回调捕获，其余向外传播。<br>结果回传：Future 的 rowcount 未使用，只有成功/异常影响确认，不回传生产者。<br>事务：工作线程自行开 SQLite 连接和事务，不从回调线程继承 |
| 独特 API | [线程池与 Future](#component-mq-pool)、[ACK/NACK](#component-mq-ack) |
| 数据结构 | 命令字典与 Future；delivery_tag 与 event_id 责任不同 |

<a id="component-mq-json"></a>
首次解析与包装位于 [11–20 行](fixtures/mq_flow.py#L11)：

```python
data = json.loads(body)
# 业务字段检查后，仅返回 event_id 和 quantity
```

| 要素 | 说明 |
|---|---|
| 是什么 | 标准库 JSON 解码，业务包装 InvalidEvent 保留异常原因 |
| 此处参数效果 | bytes 输入，要求非空字符串 event_id 与严格 int quantity；不限制数量正负 |
| 想改怎么调 | 面试可讲：增加数量规则需同步生产契约；直接吞解析错误会无法区别坏消息与 DB 临时故障 |

<a id="method-mq-decode"></a>
#### decode_event(body: bytes)

证据：[11–20 行](fixtures/mq_flow.py#L11)。

| 字段 | 内容 |
|---|---|
| 输入 | 消息原始 bytes |
| 输出 | event_id、quantity 字典，或 InvalidEvent |
| 做了什么 | 解析、校验对象与字段、生成新字典，包装 ValueError/UnicodeError |
| 独特设计 | 面试可讲：包装时使用 from exc 保留原因；若全归 DB 错误会把永久坏消息无限重排；不改变 quantity 正负语义 |
| 独特 API | [json.loads](#component-mq-json) |
| 数据结构 | 去重键只取 event_id，完整来源/租户未进入键，是否够用需业务定义 |

<a id="component-mq-db"></a>
首次数据库调用在 [23–37 行](fixtures/mq_flow.py#L23)：

```python
connection = sqlite3.connect(database)
with connection:
    cursor = connection.execute(
        "INSERT OR IGNORE INTO receipt(event_id, quantity) VALUES (?, ?)",
        (command["event_id"], command["quantity"]),
    )
    return cursor.rowcount
```

| 要素 | 说明 |
|---|---|
| 是什么 | sqlite3.connect/execute/连接上下文及 close；上下文正常退出提交，异常时按标准库语义回滚事务，close 释放资源 |
| 此处参数效果 | event_id 为主键；参数绑定避免拼 SQL；INSERT OR IGNORE 的重复键返回 0，不检查同 ID 内容冲突；DDL 不应被描述成和插入必然同事务 |
| 想改怎么调 | 面试可讲：去掉唯一键会重投重复插入；若不同 payload 复用 ID，应加冲突检查；迁移到生产 DB 需核对隔离、异常与锁语义，不能照搬 SQLite 保证 |

<a id="method-mq-persist"></a>
#### persist_event(command: dict, database: str)

证据：[23–37 行](fixtures/mq_flow.py#L23)。

| 字段 | 内容 |
|---|---|
| 输入 | 校验后的命令和 SQLite 文件路径 |
| 输出 | 新插入为 1，忽略重复为 0；返回交付给 Future 前须完成上下文退出 |
| 做了什么 | 建连接、确保表存在、插入、提交或异常回滚、finally 关闭 |
| 独特设计 | 面试可讲：按 event_id 去重使重复投递不新增收据；若直接追加，每次重投都会产生新记录；当前内容冲突被忽略是局限 |
| 独特 API | [sqlite3 与 SQL](#component-mq-db) |
| 数据结构 | receipt(event_id TEXT PRIMARY KEY, quantity INTEGER NOT NULL)，只保存收据，不修改其他业务表 |

<a id="method-mq-init"></a>
#### ReceiptConsumer.__init__(self, database: str)

证据：[41–43 行](fixtures/mq_flow.py#L41)。

| 字段 | 内容 |
|---|---|
| 输入 | 数据库路径 |
| 输出 | 持有路径和线程池的实例 |
| 做了什么 | 保存路径，构造工作线程池 |
| 独特设计 | 面试可讲：一个实例复用池而不是每条消息建池，减少反复创建；实际提交才发生线程切换，见 on_message 五项 |
| 独特 API | [ThreadPoolExecutor](#component-mq-pool) |
| 数据结构 | 实例级 pool 生命周期由 consume 的 finally 管理 |

### 组件卡片

仅回链：[注册](#component-mq-register)、[生命周期](#component-mq-life)、[线程池](#component-mq-pool)、[确认](#component-mq-ack)、[JSON](#component-mq-json)、[SQLite](#component-mq-db)。

### 异常捕获表

<a id="mq-errors"></a>

| 异常类 | 定义位置 | 抛出点 | 捕获点 | 捕获后动作 | 最终状态 |
|---|---|---|---|---|---|
| json.JSONDecodeError / ValueError / UnicodeDecodeError | Python 标准库 | decode_event:13–17 | decode_event:19，再由 on_message:49 接 InvalidEvent | 保留 cause、NACK requeue=False | 不回原队列；[待确认：Broker DLX/策略决定死信或丢弃] |
| InvalidEvent | mq_flow.py:7 | decode_event:20 | on_message:49 | NACK 不重排，不提交 DB 工作 | 无收据，消息去向同上 |
| sqlite3.Error 及实际子类 | Python sqlite3 | persist_event 连接/执行/提交/关闭 | Future 保存 → result:48 重抛 → on_message:51 | NACK requeue=True | 原事务可能回滚；关闭时或提交后异常不能一概说未提交，消息等待重投 |
| RuntimeError | Python concurrent.futures | 已关闭池后 submit:48 | 无业务 catch；从回调传播离开 Pika 消费循环，执行 consume finally | 关闭连接再关池；无自动重连实现 | 未确认投递在连接关闭后的处理由 Broker 决定，无业务成功响应 |
| Pika 通道/连接异常，具体类待确认 | Pika 1.3.2 | 注册:57–62、ACK/NACK:50–54、消费/关闭:64–66 | 注册在 try 外；回调错误可离开循环；关闭失败无外层捕获 | 能进入 finally 时尝试 close/shutdown；注册失败不保证执行 finally | 消息确认可能未知；[待确认：连接参数、外层启动和 Broker 策略] |
| 事件：重复 event_id | schema 主键，mq_flow.py:29/32 | persist_event:31 | SQL OR IGNORE，不抛业务异常 | rowcount=0 后 ACK | 原收据保留，内容差异不校验 |

### 想改怎么调

| 目标 | 位置 | 后果与联动 | 验证 |
|---|---|---|---|
| 消费不阻塞连接 | on_message:48 | 面试可讲：需异步完成通知、连接线程确认和关闭时收尾；不能只删 result | 长任务心跳、关停、ACK 丢失 |
| 有限失败重试 | on_message:51–52 | 面试可讲：需持久重试信息与最终失败出口，不能持续 requeue=true | 连续 DB 故障与毒消息 |
| 完整去重语义 | persist_event:31 | 面试可讲：同 ID 不同载荷应冲突而非静默忽略 | 重投、ID 复用、提交后断连 |

## 附录 A 异常速查

| 异常类 | 定义位置 | 抛出点 | 捕获点 | 捕获后动作 | 最终状态 |
|---|---|---|---|---|---|
| json.JSONDecodeError / ValueError / UnicodeDecodeError | Python 标准库 | decode_event:13–17 | decode_event:19，再由 on_message:49 接 InvalidEvent | 保留 cause、NACK requeue=False | 不回原队列；[待确认：Broker DLX/策略决定死信或丢弃] |
| InvalidEvent | mq_flow.py:7 | decode_event:20 | on_message:49 | NACK 不重排，不提交 DB 工作 | 无收据，消息去向同上 |
| sqlite3.Error 及实际子类 | Python sqlite3 | persist_event 连接/执行/提交/关闭 | Future 保存 → result:48 重抛 → on_message:51 | NACK requeue=True | 原事务可能回滚；关闭时或提交后异常不能一概说未提交，消息等待重投 |
| RuntimeError | Python concurrent.futures | 已关闭池后 submit:48 | 无业务 catch；从回调传播离开 Pika 消费循环，执行 consume finally | 关闭连接再关池；无自动重连实现 | 未确认投递在连接关闭后的处理由 Broker 决定，无业务成功响应 |
| Pika 通道/连接异常，具体类待确认 | Pika 1.3.2 | 注册:57–62、ACK/NACK:50–54、消费/关闭:64–66 | 注册在 try 外；回调错误可离开循环；关闭失败无外层捕获 | 能进入 finally 时尝试 close/shutdown；注册失败不保证执行 finally | 消息确认可能未知；[待确认：连接参数、外层启动和 Broker 策略] |
| 事件：重复 event_id | schema 主键，mq_flow.py:29/32 | persist_event:31 | SQL OR IGNORE，不抛业务异常 | rowcount=0 后 ACK | 原收据保留，内容差异不校验 |

## 附录 B 方法索引

| 方法 | 阶段 | 输入 → 输出 | 源码 | 卡片 |
|---|---|---|---|---|
| ReceiptConsumer.consume(self, connection) | S1 | 连接 → 循环/退出 | [56](fixtures/mq_flow.py#L56) | [方法](#method-mq-consume) |
| ReceiptConsumer.on_message(self, channel, method, properties, body: bytes) | S1 | 消息 → 确认 | [45](fixtures/mq_flow.py#L45) | [方法](#method-mq-callback) |
| decode_event(body: bytes) | S1 | bytes → dict | [11](fixtures/mq_flow.py#L11) | [方法](#method-mq-decode) |
| persist_event(command: dict, database: str) | S1 | dict → 行/数量 | [23](fixtures/mq_flow.py#L23) | [方法](#method-mq-persist) |
| ReceiptConsumer.__init__(self, database: str) | S1 | 路径 → 实例 | [41](fixtures/mq_flow.py#L41) | [方法](#method-mq-init) |

## 附录 C 组件索引

| 组件及关键 API | 版本 | 首次阶段 | 卡片 |
|---|---|---|---|
| channel/queue_declare/basic_qos/basic_consume | Pika 1.3.2 | S1 | [注册](#component-mq-register) |
| start_consuming/close/shutdown | Pika 1.3.2 / Python 3.12 | S1 | [生命周期](#component-mq-life) |
| ThreadPoolExecutor/submit/result | Python 3.12 | S1 | [线程池](#component-mq-pool) |
| basic_ack/basic_nack | Pika 1.3.2 | S1 | [确认](#component-mq-ack) |
| json.loads | Python 3.12 | S1 | [JSON](#component-mq-json) |
| sqlite3.connect/execute/上下文/close | Python 3.12 | S1 | [数据库](#component-mq-db) |

## 附录 D 环节类型规则覆盖自查表

| 类型 | 规则 | 阶段 | 证据 | 结果 |
|---|---|---|---|---|
| MQ | M1 | S1 | 主干图；生产者不在范围 | [x] 消费侧已覆盖 |
| MQ | M2 | S1 | 数据图、队列/去重键、方法卡 | [x] |
| MQ | M3 | S1 | 通道、ACK、DB 组件卡 | [x] |
| MQ | M4 | S1 | 异常表；发送分支不适用 | [ ] Pika 最终类需连接配置 |
| MQ | M5 | S1 | 故障图和异常表 | [ ] Broker 策略未给 |
| MQ | M6 | S1 | 去重边界及无 exactly-once 承诺 | [x] |
| MQ | M7 | S1 | 异步五项和本地事务 | [x] 无分区/批消费，相关条件不适用 |
| 异步 | A1 | S1 | 双线程时序 | [x] |
| 异步 | A2 | S1 | on_message 独特设计五项 | [x] |
| 异步 | A3 | S1 | 命令、Future、rowcount | [x] |
| 异步 | A4 | S1 | 线程池组件卡与关闭 | [x] |
| 异步 | A5 | S1 | 任务异常和关闭后提交；未配置等待超时/取消 | [x] 条件行不适用 |
| 异步 | A6 | S1 | 回调异常传播与 finally | [x] |
| 异步 | A7 | S1 | 无界队列局限、线程事务 | [x] |
| 持久化 | P1 | S1 | 提交先于 ACK | [x] |
| 持久化 | P2 | S1 | receipt 字段、主键、rowcount | [x] |
| 持久化 | P3 | S1 | SQLite 组件卡及 SQL | [x] |
| 持久化 | P4 | S1 | sqlite3.Error，唯一冲突被 OR IGNORE 处理 | [x] 无对象存储 |
| 持久化 | P5 | S1 | 去重局限、DB 与 ACK 非同事务 | [x] |
| 持久化 | P6 | S1 | 主键插入，无列表查询/分页 | 不适用，未声称执行计划或性能结果 |
| 事务 | L1 | S1 | 时序及 DB 组件卡 | [x] 无分布式锁 |
| 事务 | L2 | S1 | 主键与影响行数 | [x] 租期/owner 不适用 |
| 事务 | L3 | S1 | SQLite 上下文 | [x] 无代理事务 |
| 事务 | L4 | S1 | DB 异常和提交未知 | [x] 无租约/解锁 |
| 事务 | L5 | S1 | 工作线程独立连接 | [x] |
| 事务 | L6 | S1 | 提交后确认失败和重复投递 | [ ] Broker 最终策略待确认 |

## 文末自检

- [x] 范围与四类环节已确认；入口、客户端、标准库 API 和自定义异常已扫描。
- [x] 全局关系、主干、阶段与数据图对应；六段及五张固定字段卡片齐全。
- [x] 反事实和面试可讲明确，首次组件就地解释，后续回链。
- [x] on_message 的线程切换五项位于独特设计，未把 submit 描述成非阻塞完成。
- [x] 异常双呈现与 A–C 索引闭合；D 各规则逐条检查，未知未打通过。
- [ ] 外层连接异常具体类、Broker 策略与启动配置待确认；没有 Broker 故障演练结果。
- [x] 节点 ≤15 字，alt 深度为 0，连续散文 ≤3 行，无显式状态字段不画状态机。
- [ ] Mermaid 实测渲染与 RabbitMQ 联调不由教学源码自动证明，交付时记录实际验证结果。

依据：[Pika 1.3.2 实现](https://github.com/pika/pika/blob/1.3.2/pika/adapters/blocking_connection.py)、[Python Future](https://docs.python.org/3.12/library/concurrent.futures.html)、[sqlite3 上下文](https://docs.python.org/3.12/library/sqlite3.html#how-to-use-the-connection-context-manager)。
