# HTTP 报价链路样例

- 类型与范围已在样例任务中确认：HTTP 入口，`POST /quote` → 计算报价 → 写响应。
- 教学源码：[http_flow.py](fixtures/http_flow.py)；不代表任何业务项目现状，不复制到目标文档充当证据。
- 核对基线为 Python 3.12；未提供服务启动配置，端口、请求超时及运行并发度待确认。

## 面试速览页

- 一句话：请求字节先变成校验后的字典，再计算整数分金额，最后写成 JSON 响应。
- 面试可讲：整数字段严格拒绝布尔值，金额用分避免浮点运算；这是代码机制，不是支付级精度承诺。
- 边界：这里只报价，没有数据库写入、鉴权、限流或幂等记录；不能描述成订单创建链路。

## 业务总览

### 全局组件图

```mermaid
flowchart LR
    C["调用者"] --> H["HTTP处理器"]
    H --> P["参数解析"]
    H --> Q["金额计算"]
    H --> W["响应流"]
```

### 主干链路图

```mermaid
sequenceDiagram
    participant C as 调用者
    participant H as 请求处理线程
    participant P as 解析与计算
    C->>H: POST报价
    H->>P: parse_order
    P-->>H: 校验字典
    H->>P: quote
    P-->>H: 金额结果
    H-->>C: send_json
```

### 阶段清单与数据全链路变形

| 阶段 | 职责 | 输入 → 输出 | 环节类型 |
|---|---|---|---|
| S1 | 解析、计算与响应 | 请求字节 → JSON字节 | HTTP/RPC |

```mermaid
flowchart LR
    B["请求字节"] -->|parse_order| O["数量与单价"]
    O -->|quote| R["总价字典"]
    R -->|Handler.send_json| J["响应字节"]
```

## 阶段 S1 报价

### 一句话定位与主图

由 [Handler.do_POST](fixtures/http_flow.py#L35) 选择路径、校验长度和内容，成功返回 200；输入错误返回 400。

```mermaid
flowchart TD
    A["POST入口"] --> P{"路径匹配"}
    P -->|否| N["404响应"]
    P -->|是| D["解析并计算"]
    D -->|成功| R["200响应"]
    D -->|输入异常| V["400响应"]
    R --> W["写响应流"]
    V --> W
    N --> W
    W -->|断连| F["异常向服务端传播"]
```

### 数据变形链路图

复用[全链路数据图](#业务总览)，本例只有一个阶段；quantity 和 price_cents 进入校验字典，quote 仅输出 total_cents。

### 方法解剖卡片

<a id="component-http-dispatch"></a>
组件首次出现在 [Handler](fixtures/http_flow.py#L26) 和 [do_POST](fixtures/http_flow.py#L35)：

```python
class Handler(BaseHTTPRequestHandler):
    def do_POST(self) -> None:
```

| 要素 | 说明 |
|---|---|
| 是什么 | 标准库 BaseHTTPRequestHandler 按 HTTP 方法分派到 do_POST；继承不等于已经启动服务器 |
| 此处参数效果 | 路径由 do_POST 手动匹配 `/quote`；请求线程由实际 server 类决定，样例不提供启动配置 |
| 想改怎么调 | 面试可讲：改路由需改 do_POST；改并发需核对启动 server。不能把继承 Handler 误认为每请求新线程 |

<a id="method-http-handler"></a>
#### Handler.do_POST(self)

证据：[入口与捕获](fixtures/http_flow.py#L35)，长度校验在 40–42 行，异常转换在 46–47 行。

| 字段 | 内容 |
|---|---|
| 输入 | path、Content-Length、rfile；请求体必须 1–8192 字节 |
| 输出 | 无业务返回值；调用 send_json 写 200/400/404 响应 |
| 做了什么 | ① 路径匹配 ② 读取并解析 ③ 调用 quote ④ 将输入异常映射为 400 ⑤ 写响应 |
| 独特设计 | 面试可讲：写响应在 try 外；若把断连也转成“参数错误”再写一次，会误报原因且仍无法送达；没有异步切换 |
| 独特 API | [HTTP 分派](#component-http-dispatch)、[JSON 解析](#component-http-json)、[响应写出](#component-http-output) |
| 数据结构 | 规范化字典只保留 quantity、price_cents；错误字典仅含 code |

<a id="component-http-json"></a>
首次 JSON 解析位于 [parse_order](fixtures/http_flow.py#L10)：

```python
data = json.loads(body)
```

| 要素 | 说明 |
|---|---|
| 是什么 | 标准库 json.loads 将输入字节解码并解析为 Python 对象，不替业务校验字段 |
| 此处参数效果 | body 直接传入；语法错误抛 JSONDecodeError，继承 ValueError；编码错误可为 UnicodeDecodeError |
| 想改怎么调 | 面试可讲：只解析不校验会放行数组或缺字段；字段规则在 parse_order 修改，错误映射仍由 do_POST 接管 |

<a id="method-http-parse"></a>
#### parse_order(body: bytes)

证据：[10–19 行](fixtures/http_flow.py#L10)。

| 字段 | 内容 |
|---|---|
| 输入 | 请求原始字节 |
| 输出 | quantity、price_cents 两字段字典 |
| 做了什么 | JSON 解析 → 对象检查 → 数量与单价校验 → 创建新字典 |
| 独特设计 | 面试可讲：使用 type(x) is int；若仅 isinstance(x, int)，Python 的 bool 也会通过；这不是跨语言通用规则 |
| 独特 API | [json.loads](#component-http-json) |
| 数据结构 | 新字典去掉多余字段；quantity 为 1–10，price_cents 为非负整数 |

<a id="method-http-quote"></a>
#### quote(order: dict)

证据：[22–23 行](fixtures/http_flow.py#L22)。

| 字段 | 内容 |
|---|---|
| 输入 | 经 parse_order 校验的字典 |
| 输出 | `{"total_cents": quantity * price_cents}` |
| 做了什么 | 整数乘法后创建结果字典 |
| 独特设计 | 面试可讲：按整数分计算，避免本步骤引入浮点误差；改浮点金额需重新定义舍入规则；这里只计算，不持久化 |
| 独特 API | 无非平凡库 API |
| 数据结构 | 输入和输出均为新字典；没有共享计数或状态机字段 |

<a id="component-http-output"></a>
首次响应写出位于 [send_json](fixtures/http_flow.py#L27)：

```python
body = json.dumps(payload).encode("utf-8")
self.send_header("Content-Length", str(len(body)))
self.end_headers()
self.wfile.write(body)
```

| 要素 | 说明 |
|---|---|
| 是什么 | json.dumps/encode 生成字节；send_response/send_header/end_headers 完成状态与头，wfile.write 写正文 |
| 此处参数效果 | Content-Type 为 application/json；Content-Length 使用编码后字节数，不能用字符数；写流可能因客户端断开抛 OSError 子类 |
| 想改怎么调 | 面试可讲：换编码需同步长度；流式输出需另定分帧策略；响应已发出后不能可靠换成另一个错误响应 |

<a id="method-http-send"></a>
#### Handler.send_json(self, status: int, payload: dict)

证据：[27–33 行](fixtures/http_flow.py#L27)。

| 字段 | 内容 |
|---|---|
| 输入 | HTTP 状态整数、结果或错误字典 |
| 输出 | UTF-8 JSON 响应字节；Python 返回 None |
| 做了什么 | 序列化、编码、计算长度、写头和正文 |
| 独特设计 | 面试可讲：按字节写长度；若用中文字数会报错长度，客户端可能等待或截断；写成功也不证明调用方业务已处理 |
| 独特 API | [响应组件](#component-http-output) |
| 数据结构 | 字典 → str → bytes；内存中完整构造正文，不适合无界大响应 |

### 组件卡片

首次卡片：[HTTP 分派](#component-http-dispatch)、[JSON 解析](#component-http-json)、[响应写出](#component-http-output)。

### 异常捕获表

<a id="http-errors"></a>

| 异常类 | 定义位置 | 抛出点 | 捕获点 | 捕获后动作 | 最终状态 |
|---|---|---|---|---|---|
| InvalidRequest | http_flow.py:6 | parse_order:13/16/18、do_POST:42 | do_POST:46，按 ValueError 父类捕获 | 生成 INVALID_REQUEST，send_json 写 400 | 无业务持久状态；响应写成功才可见 400 |
| json.JSONDecodeError | Python json 库 | parse_order:11 | do_POST:46 | 同上 | 同上 |
| ValueError / UnicodeDecodeError | Python 内建 | int(length):40 / JSON 字节解码:11 | do_POST:46 | 转 400 | 原请求被拒绝，无数据写入 |
| BrokenPipeError / ConnectionResetError | Python 内建 | send_json:33，断连写流 | 无业务 catch；传播至实际 server 错误边界 | 若采用标准 socketserver，handle_error 默认打印 traceback 并清理连接；样例未覆盖该机制 | 报价未持久化；响应是否收到未知；[待确认：未给启动 server 类] |

### 想改怎么调

| 修改目标 | 位置 | 后果与联动 | 验证 |
|---|---|---|---|
| 数量/体积上限 | parse_order:15、do_POST:41 | 面试可讲：放大限制增加资源消耗，不能只改前端 | 边界、超限和错误编码 |
| 写入真正订单 | quote 与新持久层 | 面试可讲：新增副作用后需幂等与事务，当前报价重试语义不再足够 | 重复提交、提交成功但断连 |

## 附录 A 异常速查

| 异常类 | 定义位置 | 抛出点 | 捕获点 | 捕获后动作 | 最终状态 |
|---|---|---|---|---|---|
| InvalidRequest | http_flow.py:6 | parse_order:13/16/18、do_POST:42 | do_POST:46，按 ValueError 父类捕获 | 生成 INVALID_REQUEST，send_json 写 400 | 无业务持久状态；响应写成功才可见 400 |
| json.JSONDecodeError | Python json 库 | parse_order:11 | do_POST:46 | 同上 | 同上 |
| ValueError / UnicodeDecodeError | Python 内建 | int(length):40 / JSON 字节解码:11 | do_POST:46 | 转 400 | 原请求被拒绝，无数据写入 |
| BrokenPipeError / ConnectionResetError | Python 内建 | send_json:33，断连写流 | 无业务 catch；传播至实际 server 错误边界 | 若采用标准 socketserver，handle_error 默认打印 traceback 并清理连接；样例未覆盖该机制 | 报价未持久化；响应是否收到未知；[待确认：未给启动 server 类] |

## 附录 B 方法索引

| 方法 | 阶段 | 输入 → 输出 | 源码 | 卡片 |
|---|---|---|---|---|
| Handler.do_POST(self) | S1 | HTTP → 响应 | [35](fixtures/http_flow.py#L35) | [方法](#method-http-handler) |
| parse_order(body: bytes) | S1 | bytes → dict | [10](fixtures/http_flow.py#L10) | [方法](#method-http-parse) |
| quote(order: dict) | S1 | dict → dict | [22](fixtures/http_flow.py#L22) | [方法](#method-http-quote) |
| Handler.send_json(self, status: int, payload: dict) | S1 | dict → bytes | [27](fixtures/http_flow.py#L27) | [方法](#method-http-send) |

## 附录 C 组件索引

| 组件与 API | 版本/来源 | 首次阶段 | 卡片 |
|---|---|---|---|
| BaseHTTPRequestHandler/do_POST | Python 3.12 标准库 | S1 | [HTTP 分派](#component-http-dispatch) |
| json.loads | 同上 | S1 | [JSON](#component-http-json) |
| dumps/encode/send_response/send_header/end_headers/write | 同上 | S1 | [响应](#component-http-output) |

## 附录 D 环节类型规则覆盖自查表

| 类型 | 规则 | 阶段 | 证据 | 结果 |
|---|---|---|---|---|
| HTTP/RPC | H1 | S1 | 主干时序及线程角色 | [x] |
| HTTP/RPC | H2 | S1 | 数据图、解析和长度限制 | [x] |
| HTTP/RPC | H3 | S1 | 三张首次组件卡 | [x] |
| HTTP/RPC | H4 | S1 | 阶段异常表；鉴权/依赖无实现，不适用 | [x] |
| HTTP/RPC | H5 | S1 | 失败图与断连行 | [ ] server 类待确认 |
| HTTP/RPC | H6 | S1 | 纯报价无副作用；未设超时 | [x] 仅静态代码语义 |

## 文末自检

- [x] 范围与类型预先确认；入口、组件、自定义异常均已扫描。
- [x] 全局图、主干、阶段与数据变形一致；阶段六段及四张六字段方法卡齐全。
- [x] 反事实与“面试可讲”明确；首次组件就地解释、后续回链；无线程切换，异步五项不适用。
- [x] 异常图表与 A–C 索引闭合；D 逐条列出 H1–H6；位置、签名、数值可在附件逐行核对。
- [ ] 外层 server 未给出，不能证明实际错误处理覆盖；保留 H5 待确认。
- [x] 节点 ≤15 字，alt 深度为 0，散文 ≤3 行；无显式状态字段，状态图不适用。
- [ ] Mermaid 仅示范标准语法，实际渲染结果随交付验证记录填写，不预先宣称通过。

框架依据：[Python http.server](https://docs.python.org/3.12/library/http.server.html)、[socketserver](https://docs.python.org/3.12/library/socketserver.html)。
