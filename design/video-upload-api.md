# 视频直传与异步处理 API

> 2026-11-10 调整：投稿改为提交后后台自动发布，通知改用户级 SSE + 持久化列表 + 每用户已读位置。以 [最新投稿与通知方案](submission-notifications.md) 为准；下文旧 complete、任务 SSE、READY 后前端发布描述仅保留作现有实现/迁移参考，不再作为后续目标。

确认日期：2026-11-09。状态：创建任务及签名接口已实现，尚未真实组件联调；complete 已实现，SSE 单实例通知已实现，异步处理待实现；旧中转上传接口暂时保留。基础阶段保持 100 MiB、60 秒、MP4/H.264、可选 AAC。分片续传、多清晰度转码为后续确定要做的阶段。

## 1. 前端主链路

```mermaid
sequenceDiagram
    participant F as 前端
    participant B as Java后端
    participant S as RustFS
    participant W as 后台处理
    F->>B: 创建任务并获取上传地址
    B-->>F: taskId、状态、上传凭证
    F->>S: PUT 文件
    S-->>F: 上传成功
    F->>B: POST complete
    B->>B: 确认对象并持久化待处理任务
    B-->>F: 202，无响应体
    F->>B: GET events，建立SSE
    B-->>F: 立即发送当前状态
    W->>W: 校验实际文件、提取元数据和封面
    W->>B: 提交结果后通知
    B-->>F: READY 或 FAILED
    F->>F: 关闭SSE
    opt READY
        F->>B: POST videos
        B-->>F: 发布成功
    end
```

先返回 202，再由前端连接 SSE。若处理先完成，SSE 初始快照直接返回 READY 或 FAILED。前端不轮询任务状态，不在文件上传期间维持 SSE。

## 2. 通用规则

- 后端路径统一以 `/api/v1` 开头；下文 JSON 仅展示普通响应的 `data`。202/204 和发布成功沿用无响应体。
- 任务接口均须登录且只能访问本人任务；不存在与非本人任务统一返回 404 `UPLOAD_TASK_NOT_FOUND`。写接口校验 CSRF，SSE GET 不改变业务状态、不需要 CSRF。
- 浏览器对 RustFS 的 PUT 仅带签名地址要求的请求头，不带后端登录 Cookie、CSRF 或管理密钥。CORS 必须允许实际前端来源及所需方法、请求头。
- 文案在前端保留，发布时提交；不把上传任务当成文案存储。ID 使用字符串。

## 3. 创建任务并获取上传地址

`POST /media/upload-tasks`

```json
{"requestId":"550e8400-e29b-41d4-a716-446655440000","fileName":"travel.mp4","sizeBytes":12582912}
```

首次创建返回 201；相同请求重试返回 200：

```json
{
  "taskId":"123",
  "status":"UPLOADING",
  "upload":{
    "url":"短期签名PUT地址",
    "expiresAt":"2026-11-09T08:10:00Z",
    "headers":{"Content-Type":"video/mp4"}
  }
}
```

- `(当前用户, requestId)` 防止重复创建；同编号但文件名或声明大小不同，返回 409 `UPLOAD_REQUEST_CONFLICT`。换文件生成新 requestId。
- 服务端生成临时对象键，不使用文件名作为路径；声明大小只用于提前拒绝，实际文件必须再次核验。
- UPLOADING 任务可通过原创建请求重新签发地址，无独立 upload-url 接口。不能以重签无限延长任务有效期。
- 任务已排队、处理或结束时返回原 taskId 和当前状态，不返回 upload；READY 同时返回 videoFileId，FAILED 同时返回 error，结构与 SSE 状态一致。前端不得重新上传。
- 已取消返回 409 `UPLOAD_TASK_CANCELLED`；已过期返回 410 `UPLOAD_TASK_EXPIRED`，不复活旧任务。
- 签名有效期初始建议 10 分钟，且不超过任务有效期；最终配置随任务模型确定。签名失败不能产生不可追踪的重复任务，可用原 requestId 重试。

## 4. 确认上传完成

`POST /media/upload-tasks/{taskId}/complete`，无请求体。

- 按任务保存的对象位置确认文件存在、实际大小符合声明及限制；不能由前端提交任意对象地址。
- HEAD 在事务外查询（总超时 10 秒），保存原始 ETag 后通过状态、state_version 和过期时间条件更新为 QUEUED，版本加一并设置 next_attempt_at。单条 UPDATE 原子提交后返回 202，无响应体。202 表示处理请求已接收，不表示格式校验完成或允许发布。
- 同一任务重复 complete 不重复安排处理；QUEUED、PROCESSING、READY 返回 202，前端通过 SSE 获取最新结果。FAILED 使用 retry，不通过 complete 隐式重试。
- 文件尚不存在：409 `UPLOAD_NOT_COMPLETE`；存储暂不可用：503 `STORAGE_UNAVAILABLE`；实际文件不符合声明：422 `MEDIA_INVALID`；超限：413 `FILE_TOO_LARGE`。
- complete 响应丢失可以重复调用，收到 202 后再建立 SSE，不重新创建任务或重复上传。

## 5. SSE 状态通知

`GET /media/upload-tasks/{taskId}/events`，响应 `text/event-stream`，不缓存、不放在数据库事务中长期等待。

```text
id: 3
event: task
data: {"status":"PROCESSING"}

id: 4
event: task
data: {"status":"READY","videoFileId":"456"}

```

失败示例：

```text
id: 4
event: task
data: {"status":"FAILED","error":{"code":"MEDIA_INVALID","message":"文件损坏或不是有效的 MP4 视频","retryable":false}}

```

| status | 前端行为 |
|---|---|
| UPLOADING | 文件尚未确认完成，返回上传阶段提示 |
| QUEUED | 显示等待处理 |
| PROCESSING | 显示正在处理，不伪造百分比 |
| READY | 关闭 SSE，使用 videoFileId 调用发布接口 |
| FAILED | 关闭 SSE，展示原因；retryable=true 时提供重试处理 |
| CANCELLED / EXPIRED | 关闭 SSE，提示已取消或需要重新上传 |

- 每次连接及重连都发送最新已提交状态；无需回放全部历史事件。`id` 为单调递增的任务状态版本，不作为授权凭证。
- 注册订阅与读取初始快照需协调，发送端及前端按版本去重，防止注册窗口漏通知或旧快照覆盖新状态。
- 状态先持久化再推送。SSE 通知失败不回滚处理结果；重连通过数据库快照恢复。
- 前端使用 EventSource 自动重连，不轮询 GET 状态接口。心跳仅保活，不触发业务处理；连接设置期限，重连重新鉴权并检查任务归属。
- READY、FAILED、CANCELLED、EXPIRED 后前端主动 close；不能仅依赖服务端断开，否则 EventSource 可能自动重连。退出登录或离开投稿页也关闭连接，不隐式取消后台任务。
- 同一投稿页只保留一个任务连接；READY 的重复事件不得触发并发发布。网络断线显示“连接恢复中”，不能显示“处理失败”。
- 默认单个 Spring Boot 应用中的后台任务通知本实例连接；如增加应用实例，必须补跨实例状态通知，不能依赖本机订阅表假装支持多实例。

## 6. 重试、取消和发布

| 接口 | 结果与约束 |
|---|---|
| `POST /media/upload-tasks/{id}/retry` | 无请求体；可重试失败重新排队，持久化后返回 202，无响应体。排队中、处理中或 READY 重复请求不重复执行。不可重试失败返回 409 `TASK_NOT_RETRYABLE`；取消/过期拒绝。手动重试也受次数与频率限制。 |
| `DELETE /media/upload-tasks/{id}` | 成功及重复取消返回 204，无响应体；立即阻止后续结果生效及发布，异步清理文件。已发布任务返回 409 `MEDIA_ALREADY_PUBLISHED`，删除作品走原视频删除接口。 |
| `POST /videos` | 保留 `{videoFileId, caption}`；首次 201、同文件同文案重复发布 200，均无响应体。后端关联封面，前端不传 coverFileId。未就绪 409 `MEDIA_NOT_READY`，已过期沿用现有媒体过期错误。 |

重试处理的 202 返回后重新建立 SSE。文件格式、编码、时长不合格时换文件，不重试相同坏文件。发布超时用原 videoFileId 和文案重试，不重复上传。

## 7. 实现与扩展边界

- 任务状态必须持久化，重启后恢复待处理及领取超时任务；处理重试、取消和过期需要阻止旧执行者覆盖结果。
- 处理同一份实际文件，输出到不能被原上传地址覆盖的最终位置。签名地址仍有效及在途上传可能产生迟到对象，取消/过期清理必须覆盖它们。
- 普通上传与处理独立：分片续传后续扩展上传部分，合并完成后仍进入 complete/SSE/发布流程；多清晰度转码扩展处理及播放资源，不改变基础通知方式。
- 保持现有 media_file 状态含义；任务创建与签名已接入，跨域已配置验证，complete 已接入，下一步实现 SSE 和后台领取处理。
- 失败提示按 error_code 生成，不存中文提示或 retryable。当前仅 STORAGE_UNAVAILABLE、SERVICE_UNAVAILABLE 在未过期且尝试次数未达上限时提示可重试；未知错误不可重试。处理次数上限暂定 3，可用 storage.processing.max-attempts 调整，后续 worker/retry 必须共用此预算。

参考：[SSE 重连与 Last-Event-ID](https://html.spec.whatwg.org/dev/server-sent-events.html)。协议具备重连机制，不等于业务事件自动可靠投递，初始快照和持久化结果仍需实现。

实现边界：ETag 是对象标识，不按 MD5 解释。后台读取时必须绑定 source_etag（条件读取或固定快照），不能直接处理签名地址覆盖后的新对象；本阶段尚未实现后台读取。

## SSE 单连接实现（2026-11-10）

- 每个任务只保留一个连接，新连接替换旧连接；旧连接收到 `event: replaced` 后前端必须 `close()`，禁止重连抢占。
- `task` 事件使用 state_version 作为 id，每连接忽略重复和旧版本；终态发送后服务端结束连接，前端也必须 close。
- 先检查归属、登记连接，再查询并发送快照；旧连接回调按连接实例删除，不能误删新连接。
- 单实例最多 200 个任务连接，连接期限 120 秒，15 秒注释心跳；断线、超时、应用退出清理。超时重连重新鉴权。
- 不增加每用户计数、连接集合或跨实例消息通道；心跳不查询数据库。
- 后台事务提交后调用 publish；complete 提交后通知当前连接。后台 worker 尚未实现，任务仍会停在 QUEUED。
- 投稿前端尚未切换；接入时必须处理 replaced、终态关闭以及断线自动重连。
