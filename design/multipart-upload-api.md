# 分片上传增量设计

2026-11-11。当前实现到创建分片任务，分片签名、上传、合并和续传尚待接入。

## 数据及开关

本机已于2026-11-11执行 [任务表增量 SQL](../database/alter-upload-task-multipart.sql)，原有两条记录均为 SINGLE。本机勿重复执行；其他已有任务表的环境先执行一次再启动更新后的后端。
新增 upload_mode、multipart_upload_id、part_size_bytes 三个字段。旧记录默认 SINGLE；初始化暂用已有 lease_until、state_version 协调，不增加分片明细表。

storage.multipart.enabled 默认为 false。前端支持分片且合并/续传/回收就绪后再开启，例如环境变量 STORAGE_MULTIPART_ENABLED=true。
开启时，新增任务的文件大小达到16 MiB采用 MULTIPART，每片8 MiB。文件最大100 MiB和时长60秒继续沿用现有实现。本轮阈值属于初始开发参数，尚未实测调优。
任务一旦创建，其上传模式和分片大小固定；重复请求复用数据库记录，不能因开关调整而改变已有任务的上传方式。

## 创建接口

POST /api/v1/media/upload-tasks，请求不变。

~~~json
{"requestId":"550e8400-e29b-41d4-a716-446655440000","fileName":"test001.mp4","sizeBytes":22202336}
~~~

首次201，重复请求200。普通上传 data 示意如下。

~~~json
{
  "taskId":"42",
  "status":"UPLOADING",
  "upload":{
    "mode":"SINGLE",
    "url":"预签名PUT地址",
    "expiresAt":"2026-11-11T06:10:00Z",
    "headers":{"Content-Type":"video/mp4"}
  }
}
~~~

分片上传返回分片参数，后续根据 taskId 获取指定分片的签名。

~~~json
{
  "taskId":"43",
  "status":"UPLOADING",
  "upload":{"mode":"MULTIPART","partSizeBytes":8388608}
}
~~~

RustFS uploadId、bucket、objectKey只供后端使用。前端根据原文件大小和partSizeBytes计算片数。已进入处理或已发布的任务不重新签发上传凭证。

## 创建及故障边界

~~~mermaid
flowchart TD
    A[按用户及requestId查找或创建任务] --> B{模式}
    B -->|SINGLE| C[返回普通PUT签名]
    B -->|MULTIPART| D{已有RustFS上传编号}
    D -->|有| E[复用原会话和分片参数]
    D -->|无| F[数据库条件领取30秒初始化权]
    F --> G[事务外创建RustFS分片上传 调用总超时10秒]
    G --> H[按版本及期限保存uploadId并释放初始化权]
    H --> E
~~~

- 同一任务并发初始化最多采用一个会话；竞争者读取已保存的编号，尚未完成返回503 UPLOAD_INITIALIZING，使用原requestId重试。
- 明确保存0行时尝试Abort本次未采用会话，不能把旧执行者结果写回任务。
- 保存抛异常时可能已提交，不立即Abort该编号，避免破坏已经采用的会话；原请求重试查询任务确认。
- 创建请求超时、进程在创建成功与保存之间崩溃，可能留下数据库未记录的会话。后续分片回收必须覆盖此类孤儿上传，完成回收前保持开关关闭。本轮不宣称跨MySQL/RustFS恰好创建一次。
- 已有投稿前端继续普通直传。下一步接分片签名/上传、合并、断点续传，再开启分片模式验收。
- 本轮已通过19项定向检查，并应用本机数据库增量、核对旧任务默认值。尚未进行真实RustFS分片联调。

参考 [S3 multipart流程](https://docs.aws.amazon.com/AmazonS3/latest/userguide/mpuoverview.html)。
RustFS的具体兼容行为仍以本项目后续联调为准。
