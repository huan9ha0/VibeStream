# 分片上传增量设计

2026-11-11。已接入创建、分片签名、分片查询、前端上传、合并确认和同页面失败补传。已接入同标签页刷新后的任务恢复，需重新选择原文件并校验指纹。

## 数据及开关

本机已于2026-11-11执行 [任务表增量 SQL](../database/alter-upload-task-multipart.sql)，原有两条记录均为 SINGLE。本机勿重复执行；其他已有任务表的环境先执行一次再启动更新后的后端。
新增 upload_mode、multipart_upload_id、part_size_bytes 三个字段。旧记录默认 SINGLE；初始化暂用已有 lease_until、state_version 协调，不增加分片明细表。

storage.multipart.enabled 默认为 true，可用环境变量 STORAGE_MULTIPART_ENABLED=false 关闭新任务的分片选择。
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
- 创建请求超时、进程在创建成功与保存之间崩溃，可能留下数据库未记录的会话。后续分片回收必须覆盖此类孤儿上传，已接入专用前缀未完成会话扫描，48小时后Abort，覆盖孤儿上传；不宣称跨MySQL/RustFS恰好创建一次。
- 投稿前端按mode选择普通或分片上传，每批最多3片并行，重试时查询服务端已上传分片；刷新后可使用同标签页保存的任务信息恢复。
- 创建阶段已通过19项定向检查并应用本机数据库增量。后续链路验证见文末。

参考 [S3 multipart流程](https://docs.aws.amazon.com/AmazonS3/latest/userguide/mpuoverview.html)。
RustFS的具体兼容行为仍以本项目后续联调为准。


## 分片传输接口

以下路径前缀为 /api/v1/media/upload-tasks/{taskId}，沿用登录和写操作CSRF。只能操作本人任务，取消或过期任务拒绝继续上传。

| 接口 | 请求/返回 |
|---|---|
| GET /parts | 返回 {completed, parts:[{partNumber,etag,sizeBytes}]}。从RustFS读取，成功合并后返回completed=true及空parts |
| POST /parts/urls | 请求 {partNumbers:[1,2,3]}，每批1至3个合法、不同编号。返回 {items:[{partNumber,url,expiresAt,headers}]} |
| POST /multipart/complete | 请求 {parts:[{partNumber,etag}]}，按编号连续排列。成功204，无响应体 |

上传成功后浏览器从ETag响应头保存分片版本。合并时后端核对实际分片数、逐片大小和ETag，再调用SDK合并。合并结果用HEAD核对总大小及任务元数据，保存source_etag后才允许submit。
如果合并已成功但响应或数据库确认丢失，重复complete可先核对最终对象并确认，不重复上传；此时允许空parts。RustFS uploadId用完后的重复合并也按最终对象恢复。
小文件继续普通PUT；大文件file.slice后每批最多3个上传，失败后等本批请求全部结束。重试查询parts并跳过大小正确的已成功分片，缺失或大小异常的片重新签名上传。合并后仍走原submit后台发布和用户通知。

## 回收

每分钟扫描uploads/tasks/前缀下最多100个未完成上传，保留分页标记。超过48小时的会话执行Abort。任务有效期固定24小时，因此不会清掉有效任务；该扫描可覆盖未记录uploadId的孤儿会话。
同时按下述规则回收已完成的临时源对象，使用DeleteObject；未完成分片仍使用Abort。

## 验证记录

- 23项投稿相关定向检查通过，覆盖归属、分片编号、大小、初始化并发及重复合并确认。
- 真实RustFS签名UploadPart、ListParts、CompleteMultipartUpload及下载校验通过。
- 使用桌面test001.mp4，22202336字节。上传两片后重建客户端并查询，恢复仅发送第三片5425120字节。合并后SHA-256与原文件相同，测试对象已清理。
- 前端脚本模拟一片失败后重试，发送编号为2、3、3，已成功的2未重复发送。
- 浏览器页面及端到端自动发布由用户验收。后端可重启后再使用大于等于16MiB的样本投稿。

本机联调复现可设置RUN_LOCAL_S3=true及RUSTFS_ACCESS_KEY/RUSTFS_SECRET_KEY，运行MultipartUploadIT。测试只写随机临时对象，不写任务数据库；任务Mapper与用户查询以Mock隔离。浏览器CORS及数据库合并确认仍由页面验收覆盖。


## 刷新后的恢复

sessionStorage按账号保存本标签页的一份未完成投稿，字段包含owner、requestId、taskId、文件名/大小/SHA-256、文案、上传确认状态和已尝试提交的文案。文件内容、签名URL和登录凭证不写入恢复记录。
进入投稿页面提示未完成任务并回填文案。重新选择文件后，在Worker计算整文件SHA-256；文件名、大小或指纹不一致均阻止继续，用户可重新选原文件或清空后开始新投稿。
恢复仍用原requestId查询创建接口，再从RustFS获取实际已上传分片并补传缺片。合并已确认时只重试submit；提交响应丢失后保持原文案，收到202才清除记录。任务有效性以服务端为准，不因本地时间经过24小时直接丢掉尚未确认提交的记录。
切换账号隔离显示和写入，并使旧的文件校验/上传结果不能继续提交。点击清空只删除当前账号记录。sessionStorage不可用时继续允许投稿，同时提示刷新恢复可能不可用。
当前文件上限100 MiB，Worker使用一次完整ArrayBuffer做SHA-256。后续提升文件上限时需改成增量哈希，避免大文件内存增长。

验证命令为 node --test backend/src/test/js/submission-resume.test.mjs。三项前端定向检查通过，使用实际SHA-256及分片调度，浏览器DOM/XHR/Worker消息通道使用测试替身。覆盖刷新补缺片、同名同大小不同内容拒绝、跨账号隔离、未确认提交恢复、清空和存储不可用。
浏览器验收仍由用户进行；普通浏览器关闭标签页后sessionStorage结束，跨标签页或跨设备恢复不属于当前交付。
参考 [sessionStorage](https://developer.mozilla.org/en-US/docs/Web/API/Window/sessionStorage) 与 [SubtleCrypto.digest](https://developer.mozilla.org/en-US/docs/Web/API/SubtleCrypto/digest)。


## 临时源文件回收

复用MultipartUploadCleanup定时入口，每分钟分别处理一页分片会话和一页uploads/tasks/对象，每页最多100条，分页标记独立。服务重启后从头枚举，所有删除均可重试。

| 对象对应的任务 | 回收条件 |
|---|---|
| PUBLISHED、CANCELLED、EXPIRED | 对象最后写入至少15分钟且无有效执行租约 |
| UPLOADING、READY、FAILED | 任务已过期、无有效执行租约，且对象最后写入至少15分钟 |
| QUEUED、PROCESSING或其他状态 | 保留，由后台先完成任务状态及结果通知 |
| 无任务记录 | 对象最后写入至少48小时 |

任何尚在使用的media_file记录（status=0/1/2）引用同一bucket/key时保留。查询任务和媒体记录均按现有对象唯一索引定位。数据库异常时停止本轮源文件扫描，不能当成孤儿删除。
过期且未提交文案的UPLOADING任务每轮最多100条转EXPIRED并增加state_version。已提交任务的失败和过期结果仍由后台处理事务负责。
删除前HEAD再次比较列表ETag，以当前ETag发送DeleteObject If-Match。404视为对象已消失，412视为对象变化，本轮跳过。只处理uploads/tasks/，最终视频和封面仍由原media_file生命周期管理。
不记录永久“已清理”标记。删除后才完成的迟到上传，后续枚举仍能发现并再次回收。新对象仍保留15分钟宽限，任务有效性及可重试期限继续由服务端判断。

本轮验证包括17项投稿与清理定向测试、MySQL回滚事务中的11种状态/引用组合，以及真实RustFS条件删除。旧ETag删除返回412并保留新内容，当前ETag删除成功；临时探针对象已清理，数据库测试行已回滚。没有针对已有业务对象手工触发批量回收，定时行为待用户重启后验收。
参考 [S3条件删除](https://docs.aws.amazon.com/AmazonS3/latest/userguide/conditional-deletes.html)。
