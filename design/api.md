# VibeStream API 契约草案

状态：API 与业务流程设计阶段，供逐项审阅；尚无接口实现或联调结果。沿用 8 张表、模块化单体、逻辑外键和私有对象存储。Cookie 认证已确认；本文件中其他新增默认值均为设计建议，不能当成已经实现或全部确认。

配套阅读：[业务流程](business-flows.md)、[数据库设计](database.md)、[架构记录](architecture.md)。

## 1. 通用约定

- 地址前缀 `/api/v1`，字段用 camelCase；除文件上传外，请求和响应使用 JSON。
- ID 都是十进制字符串，校验为正的有符号 BIGINT；不暴露自增或雪花的生成细节。本轮不修改 ID 方案。
- 时间使用 UTC ISO 8601，例如 `2026-10-17T08:00:00.000Z`；时长单位毫秒，文件大小单位字节。
- 数量使用非负 JSON 整数，接口值必须在 JavaScript 安全整数范围内；禁止静默精度丢失。
- 当前操作者从会话获取。请求不接受 authorId、ownerId、userId 等字段来指定操作者；路径中的 userId 只能表示被访问或被操作的目标。
- 不向前端返回密码哈希、存储凭据、内部对象路径或数据库实体全字段。浏览器获得的签名 URL 本身属于临时读取凭证，不写入访问日志。
- 昵称、简介、文案、评论均按纯文本展示；长度按 Unicode 码点计算。服务端统一去除这些文本首尾空白后校验；密码不裁剪、不自动规范化。
- 请求体字段采用白名单，未定义字段返回 400；PATCH 中未出现的字段不变，null 只有明确允许的字段可用。
- 私有数据、认证响应、包含个人互动状态或签名地址的响应使用 `Cache-Control: no-store`。第一版不引入公共 API 缓存。

成功响应示例（HTTP 200）：

```json
{
  "code": "OK",
  "message": "成功",
  "data": { "liked": true, "likeCount": 12 },
  "requestId": "req-example-001"
}
```

失败响应示例（HTTP 409）：

```json
{
  "code": "MEDIA_NOT_READY",
  "message": "文件尚未就绪，请重新检查上传结果",
  "data": null,
  "details": {},
  "requestId": "req-example-002"
}
```

参数错误的 details 使用 `{"fieldErrors":[{"field":"caption","message":"请输入作品文案"}]}`。客户端按 code 分支，不匹配中文 message。requestId 用于排查，不承担幂等作用。无业务数据的成功响应使用 `data: null`，仍返回 200；新建资源返回 201，有对应详情接口时提供 Location，业务失败不包装成 HTTP 200。

`field` 表示校验失败的请求字段名，`caption` 就是发布作品时提交的文案字段。前端据此在文案输入框下展示 message，并标记该输入框；多个字段失败时 fieldErrors 返回多个条目。它不是数据库列名，也不用于日志关联。无法对应到具体字段的错误使用顶层 code/message，前端遇到不认识的字段名时回退为通用提示。

`requestId` 对应后端同一次请求的日志编号，不代表保存完整请求或将请求写入数据库。精简日志方案见 [业务流程第10节](business-flows.md#10-精简日志设计)。只有相关日志仍被保留时才能通过该编号排查，采样或过期清理后可能查不到。

### 分页

所有列表接受 `cursor?: string`、`limit?: integer`，默认 20，范围 1–50；推荐流默认 5、上限 10。超出范围返回 400，不静默截断。列表 data 统一为：

```json
{
  "items": [],
  "nextCursor": null,
  "hasMore": false
}
```

cursor 是服务端生成的不可解释字符串，绑定列表类型、目标、排序和适用的当前用户；必须校验结构和参数，不能作为授权凭证。更换排序或列表时从第一页开始；不合法或不匹配返回 `INVALID_CURSOR`。cursor 最长 2048 字符。查询 limit+1 条判断下一页，不默认计算 total。

按时间与 ID 组合翻页；热评额外包含点赞数。列表不是快照，热度或关系变化可能导致跨页遗漏或重复，前端按 ID 去重；不承诺稳定排名。

## 2. 认证与 Cookie

已确认 HttpOnly Cookie 认证，Sa-Token + Redis 保存会话；建议前后端通过同一站点的 `/api` 访问，开发时走前端代理。

- Cookie 名称建议 `vibestream_session`，`HttpOnly; SameSite=Lax; Path=/api`，不设置 Domain；正式 HTTPS 环境加 Secure，本机 HTTP 开发单独配置。
- JavaScript 不读取会话 Token，也不把 Token 放 localStorage 或响应 JSON。会话建议固定有效期 7 天、不自动续期；允许多设备登录，退出只影响当前会话。期限和多端策略待审阅。
- Cookie 自动发送，因此配套 CSRF：`GET /auth/csrf` 建立短期匿名上下文或复用当前会话，返回 csrfToken；前端仅在内存中保存。所有 POST/PUT/PATCH/DELETE，包括注册、登录和上传，携带 `X-CSRF-Token`，后端验证其与上下文绑定，并校验 Origin，必要时回退检查 Referer。
- 登录成功重新生成会话并轮换 CSRF Token，响应带新 csrfToken；退出时失效当前会话并清 Cookie。登录前匿名上下文也有明确短期过期时间，建议 30 分钟。
- 缺失/不匹配的 CSRF 返回 403 `CSRF_INVALID`；重新获取 CSRF 后由用户重试写操作，不自动重放发表评论或上传。
- 不使用允许任意来源携带凭据的跨域配置。确需跨域时仅允许明确的前端 Origin。
- 公开读取接口：不携带会话或会话过期时按游客返回 `viewer: null`；有效会话返回个人状态。会话查询依赖故障时返回 503，不伪装成“未点赞”。受保护接口过期返回 401，Redis 故障返回 503。
- 受保护接口先验证身份，再验证 CSRF 与资源权限；登录/注册使用匿名 CSRF 上下文。停用账号不可写入，返回 403 `ACCOUNT_DISABLED`。

## 3. 页面返回对象

以下为 data 内的对象结构。`?` 表示可空；除 PATCH 的请求字段外，返回对象字段应保持存在，缺值时返回 null。计数都是本次读取时的值，不承诺与其他请求组成全局快照。

| 对象 | 字段 |
|---|---|
| ImageRef | url: string；expiresAt: UTC时间或null。默认头像/封面用站点静态资源，expiresAt=null；自定义图片用签名地址 |
| UserSummary | id、nickname、avatar: ImageRef |
| UserProfile | UserSummary 全部字段；bio: string；workCount、followingCount、followerCount: integer；viewer: {isSelf, following, followedBy} 或 null |
| Me | UserProfile 全部字段；username、likedVideoCount、favoriteVideoCount。私有数量仅计仍可见作品 |
| Video | id、caption、author: UserSummary、cover: ImageRef；durationMs、width、height: integer；likeCount、favoriteCount、commentCount；publishedAt；viewer: {liked, favorited, followingAuthor, canDelete} 或 null |
| Comment | id、videoId、rootCommentId: ID或null；author: UserSummary；content、createdAt、likeCount、replyCount；replyTo: {commentId, author: UserSummary或null, deleted: boolean} 或 null；viewer: {liked, canDelete} 或 null |
| RelationItem | user: UserSummary；following、followedBy: boolean；relatedAt: UTC时间 |
| MediaUpload | fileId、purpose: VIDEO或AVATAR；contentType、sizeBytes；durationMs、width、height: integer或null；expiresAt: UTC时间 |

Comment 的 replyCount 仅在一级评论表示正常回复数量，回复项固定为 0。目标回复被删除时，replyTo.deleted=true、author=null，不返回被删正文。游客 viewer=null，不等同于已登录但尚未点赞。

Video 列表不包含播放 URL；即将播放时单独获取，避免给整页甚至全部作品签名。图片地址到期时重新读取所在页面数据；不开放任意 fileId 的公开签名接口。

## 4. 用户与身份接口

以下路径均省略 `/api/v1`。权限“本人”表示通过会话识别用户；“游客”允许未登录访问。

| 方法与路径 | 权限 | 请求参数 | 成功 data |
|---|---|---|---|
| GET /auth/csrf | 游客 | 无 | {csrfToken: string} |
| POST /auth/register | 游客+CSRF | {username, password, nickname} | 201，{userId}，注册后不自动登录 |
| POST /auth/login | 游客+CSRF | {username, password} | {user: Me, sessionExpiresAt, csrfToken}，同时设置 Cookie |
| POST /auth/logout | 本人+CSRF | 无 | null，删除当前会话和 Cookie |
| GET /me | 本人 | 无 | Me |
| PATCH /me | 本人+CSRF | {nickname?, bio?, avatarFileId?} | Me |
| GET /users/{userId} | 游客 | userId | UserProfile |

校验建议：username 规范化小写，4–32 位字母、数字、下划线；nickname 1–20 码点；bio 0–100 码点。密码建议至少 8 码点且 UTF-8 编码不超过 72 字节，超过直接拒绝，绝不截断后交给 BCrypt。账号重复为 409 `USERNAME_TAKEN`；登录统一返回 401 `INVALID_CREDENTIALS` 表示账号或密码错误，不区分账号是否存在。

PATCH 至少有一个字段；nickname/bio 不接受 null。avatarFileId 不传表示不改，null 表示恢复默认，否则必须是本人上传、用途 AVATAR 且可关联的文件。再次提交当前头像 ID 视为无变化。登录名不允许通过此接口修改。

他人主页不返回 username、喜欢/收藏数量或对应列表权限。第一版只提供本人的关注/粉丝列表；公开主页可展示关注/粉丝数量，不新增查看他人关系列表入口。用户不存在返回 404；资料不开放任意字段修改。

退出重试时若 Cookie 已缺失/会话已失效，返回 200 并清除本地 Cookie；该无身份分支不触碰其他会话。有效会话退出仍必须通过 CSRF 检查。Redis 不可用时返回 503，不能声称服务端会话已撤销。

## 5. 视频浏览、作品和互动

| 方法与路径 | 权限 | 请求参数 | 成功 data |
|---|---|---|---|
| GET /videos/feed | 游客 | cursor?, limit? | Page<Video>，按 publishedAt、id 倒序 |
| GET /videos/{videoId} | 游客 | videoId | Video |
| GET /users/{userId}/videos | 游客 | userId、cursor?、limit? | Page<Video>，仅已发布作品 |
| GET /me/liked-videos | 本人 | cursor?、limit? | Page<Video>，按点赞时间倒序 |
| GET /me/favorite-videos | 本人 | cursor?、limit? | Page<Video>，按收藏时间倒序 |
| GET /videos/{videoId}/playback | 游客 | videoId | {videoId, url, expiresAt, contentType, durationMs} |
| POST /videos | 本人+CSRF | {videoFileId, caption} | 201，Video；相同作品重试返回 200 |
| DELETE /videos/{videoId} | 作者+CSRF | videoId | {videoId, deleted: true} |
| PUT /videos/{videoId}/like | 本人+CSRF | videoId，无请求体 | {videoId, liked: true, likeCount} |
| DELETE /videos/{videoId}/like | 本人+CSRF | videoId，无请求体 | {videoId, liked: false, likeCount} |
| PUT /videos/{videoId}/favorite | 本人+CSRF | videoId，无请求体 | {videoId, favorited: true, favoriteCount} |
| DELETE /videos/{videoId}/favorite | 本人+CSRF | videoId，无请求体 | {videoId, favorited: false, favoriteCount} |

caption 去除首尾空白后 1–300 码点。videoFileId 必须是本人就绪 VIDEO 文件。第一版建议使用默认封面，暂不增加用户上传封面和自动提取流程；这是待审阅的实现简化，cover_file_id 保留可空，不修改表结构。

播放地址有效期建议 10 分钟，返回 expiresAt，具体值可配置。签发前检查作品仍公开及媒体可用，不要求每次向对象存储执行 HEAD。签名成功不代表 RustFS 一定可达；前端还需处理媒体加载失败。

点赞/收藏接口表达目标状态，重复 PUT 不重复加计数，重复 DELETE 不重复减计数，成功返回提交时的实际状态。第一版不能点赞/收藏已删除视频，包括取消接口均返回 404 `VIDEO_NOT_FOUND`；客户端移除该作品，历史关系由后台清理。删除作品只检查作者权限；重复删除自己的已删除作品仍成功，不存在或访问他人作品的删除统一返回 404。

投稿重试按 videoFileId 唯一关联处理：本人同文件、相同规范化文案且作品仍公开，返回原作品；文案不同或作品已删除返回 409 `MEDIA_ALREADY_PUBLISHED`。并发请求由文件锁与唯一约束兜底。已有作品检查先于“文件必须就绪”，否则成功重试会被已关联状态误拒绝。

## 6. 上传文件

| 方法与路径 | 权限 | 请求参数 | 成功 data |
|---|---|---|---|
| POST /media/uploads | 本人+CSRF | multipart/form-data：purpose=VIDEO或AVATAR，file=单个文件 | 201，MediaUpload |

用途由枚举限定，不能传入桶名、对象路径、文件所有者、文件状态。服务端检查真实格式、尺寸、时长和编码，不能只信扩展名或请求 Content-Type。拒绝 SVG、可执行内容和损坏文件。

待确认默认值：视频 MP4、最大 100 MiB（104857600 字节）、最长 60000 毫秒；H.264 视频、可选 AAC 音轨，拒绝其他编码，不提供转码。头像 JPEG/PNG、最大 5 MiB、长宽分别不超过 4096 像素；解码时限制像素和内存。视频分辨率、码率和帧率上限在播放器与媒体检查工具确定后补齐，不承诺所有 MP4 都可播放。

上传同步返回：收到 201 才表示校验及存储完成，HTTP 上传进度 100% 只代表数据发送完毕。前端在此后显示“处理中”。未关联文件建议 24 小时后过期；返回 expiresAt，发布时再次判断是否过期。

错误：超大小 413 `FILE_TOO_LARGE`；格式或编码不支持 415 `MEDIA_TYPE_UNSUPPORTED`；损坏、超时长或超尺寸 422 `MEDIA_INVALID`；存储/处理服务暂不可用 503。代理层拒绝的大请求可能没有统一 JSON，前端也必须按 HTTP 状态处理。

该 POST 不保证重试幂等。超时可能已经产生文件，不能自动反复上传；用户主动重试可能生成第二份文件，未关联的那份按 expiresAt 清理。第一版不增加上传任务表、断点续传或查询进度接口。临时文件和处理耗时需设上限，上传读取不把整个文件放入 JVM 堆。

## 7. 评论和回复

| 方法与路径 | 权限 | 请求参数 | 成功 data |
|---|---|---|---|
| GET /videos/{videoId}/comments | 游客 | sort=hot或latest，默认hot；cursor?、limit? | Page<Comment>，仅一级评论 |
| GET /comments/{commentId}/replies | 游客 | commentId 必须为一级评论；cursor?、limit? | Page<Comment>，回复按时间、ID正序 |
| POST /videos/{videoId}/comments | 本人+CSRF | {content, replyToCommentId?} | 201，{comment: Comment, commentCount, rootReplyCount: integer或null} |
| DELETE /comments/{commentId} | 作者+CSRF | commentId | {commentId, rootCommentId, deletedCount, commentCount} |
| PUT /comments/{commentId}/like | 本人+CSRF | commentId，无请求体 | {commentId, liked: true, likeCount} |
| DELETE /comments/{commentId}/like | 本人+CSRF | commentId，无请求体 | {commentId, liked: false, likeCount} |

content 去首尾空白后 1–300 码点。replyToCommentId 不传或为 null 是一级评论，否则表示回复。rootCommentId 由服务端根据目标推导，不让前端同时提供两套可能冲突的父关系。目标必须正常、属于路径指定视频，其根评论也必须正常；不符合返回 404 `COMMENT_NOT_FOUND`。

删除一级评论连同所有正常回复一起逻辑删除、清空正文。deletedCount 是本次实际删除数量，重复删除自己的已删评论返回 0。rootCommentId 在删除一级评论时返回该评论自身 ID，删除回复时返回所属根 ID。其他人的删除请求与不存在的评论统一 404；不允许作品作者删除别人独立发表的一级评论。

删除单条回复建议只删除该条，其他回复保留，指向已删目标时展示“回复内容已删除”；此细节仍待审阅。点赞已删除评论或已删除视频下的评论返回 404，包括取消点赞；评论点赞关系可之后清理。

发表评论是非幂等 POST：前端发送中禁用按钮，网络超时不自动重放，保留输入并提示“结果未确认，请刷新评论后再决定是否重发”。相同文本可以是合法的两条评论，不能靠内容去重。若后续要求可靠自动重试，再增加持久化请求标识；当前不声称 exactly-once。

## 8. 关注和粉丝

| 方法与路径 | 权限 | 请求参数 | 成功 data |
|---|---|---|---|
| GET /me/following | 本人 | cursor?、limit? | Page<RelationItem> |
| GET /me/followers | 本人 | cursor?、limit? | Page<RelationItem> |
| PUT /me/following/{userId} | 本人+CSRF | 目标用户ID，无请求体 | RelationResult |
| DELETE /me/following/{userId} | 本人+CSRF | 目标用户ID，无请求体 | RelationResult |
| DELETE /me/followers/{userId} | 本人+CSRF | 要移除的粉丝ID，无请求体 | RelationResult |

RelationResult = `{userId, following, followedBy, followingCount, followerCount}`；两个数量均属于当前登录用户，两个布尔值均从当前登录用户视角表达。回关复用 PUT，互关由 following && followedBy 得出。

关注自己返回 422 `CANNOT_FOLLOW_SELF`，目标不存在返回 404 `USER_NOT_FOUND`，新增关注停用账号返回 409 `USER_UNAVAILABLE`。取消关系允许清除停用账号的历史关系。

A 移除 B 粉丝只删除 (B,A)，A 取消关注 B 只删除 (A,B)；重复操作成功。移除不等于拉黑，对方之后可再次关注。前端移除前确认；服务端不增加“二次确认接口”。

操作完成后的数量可能受同时发生的其他关注影响，不保证多个请求读到完全相同值。前端使用服务端返回结果更新按钮和个人数量，不按点击次数盲目加减。

## 9. 异常与前端行为

| HTTP | code 示例 | 前端行为 |
|---|---|---|
| 400 | INVALID_ARGUMENT、INVALID_CURSOR | 展示字段错误；游标错误允许重载第一页，不自动重新写入 |
| 401 | LOGIN_REQUIRED、SESSION_EXPIRED、INVALID_CREDENTIALS | 按场景打开登录或提示账号密码错误；保留未提交文本 |
| 403 | CSRF_INVALID、ACCOUNT_DISABLED | 显示原因；刷新 CSRF 或停止写入，不无限登录重试 |
| 404 | USER_NOT_FOUND、VIDEO_NOT_FOUND、COMMENT_NOT_FOUND、MEDIA_NOT_FOUND | 目标不可用；移除相应卡片或返回列表 |
| 409 | USERNAME_TAKEN、MEDIA_NOT_READY、MEDIA_ALREADY_PUBLISHED、MEDIA_EXPIRED、USER_UNAVAILABLE、STATE_CONFLICT | 按业务原因刷新状态或修改输入；不要直接重复原写请求 |
| 413 | FILE_TOO_LARGE | 提示选择更小文件 |
| 415 | MEDIA_TYPE_UNSUPPORTED | 提示支持的格式和编码 |
| 422 | MEDIA_INVALID、CANNOT_FOLLOW_SELF | 提示业务规则不满足 |
| 429 | RATE_LIMITED | 读取 Retry-After 秒数并等待，不持续重试 |
| 500 | INTERNAL_ERROR | 提示失败并保留 requestId；不暴露 SQL、堆栈和内部路径 |
| 503 | SERVICE_UNAVAILABLE、STORAGE_UNAVAILABLE、BUSY | 提示稍后重试；有明确可重试时间时返回 Retry-After |

登录错误既不回显密码，也不区分“用户不存在”和“密码错误”。非本人文件 ID 返回 MEDIA_NOT_FOUND，避免泄露上传归属。所有查询的目标引用都由应用验证，逻辑外键不等于免校验。

网络中断与 5xx 不一定表示写入没有成功。PUT/DELETE 可以在用户确认状态后重试；发表评论、注册、上传等 POST 不全局自动重试。发布作品使用同一 videoFileId 有明确重试规则。GET 可进行少量退避重试，停止重试后保留页面和手动重试入口。

RustFS 直接返回的错误不是上述 JSON。播放器加载失败先区分本地离线、URL 过期和解码失败；URL 已到期或疑似签名失败时重新获取一次播放地址，同一失败不循环刷新。刷新仍失败则显示重试按钮；解码错误不反复获取新 URL。

## 10. 页面调用顺序

| 页面动作 | 调用顺序与本地行为 |
|---|---|
| 首次打开推荐 | GET feed → 为当前视频 GET playback；只预加载相邻少量视频，后续按 cursor 获取 |
| 打开/排序评论 | GET comments；独立更新评论面板，保持播放器实例、src 和 currentTime |
| 切换视频 | 暂停旧视频、取消旧面板请求；响应按 videoId 匹配，迟到响应不覆盖当前视频 |
| 登录 | GET csrf → POST login → 更新当前用户、重取需要个人状态的页面数据 |
| 进入主页 | GET me 或 GET users/{id} → GET users/{id}/videos；喜欢/收藏只在本人选中标签时读取 |
| 查看关注/粉丝 | GET me 获取数量 + 对应列表；切换标签重新获取/使用该标签游标 |
| 修改头像资料 | 本地预览 → POST media/uploads(AVATAR) → PATCH me；保存成功后更新各处本人头像 |
| 投稿 | 本地预览 → POST media/uploads(VIDEO) → POST videos → 跳转作品详情/本人作品 |
| 点赞/关注 | 可乐观更新；同一资源同一操作一次只允许一个在途请求，失败回滚或重取状态 |
| 会话过期 | 写请求收到401弹出登录，保留文本；不得登录后自动重发评论或重新上传文件 |

## 11. 待审阅与验证

已确认：Cookie 认证、逻辑外键、删除一级评论连同回复。仍需审阅：上传限制、会话7天和多端策略、密码规则、默认封面、单条回复删除行为、接口路径与字段。喜欢/收藏保持私有；不新增搜索、通知、私信或关注流。

本轮只核对文档与现有表、页面的一致性。后续再生成 OpenAPI/Apifox 定义并验证 Cookie/CSRF、权限、分页、重复请求、并发删除、上传异常与签名播放。本文件不是已经可调用的接口。

参考依据（2026-10-17核对）：

- [HTTP 方法、状态和幂等语义，RFC 9110](https://www.rfc-editor.org/rfc/rfc9110.html)。
- [Cookie 认证下的 CSRF 防护，OWASP](https://cheatsheetseries.owasp.org/cheatsheets/Cross-Site_Request_Forgery_Prevention_Cheat_Sheet.html)。
- [BCrypt 输入长度限制，OWASP](https://cheatsheetseries.owasp.org/cheatsheets/Password_Storage_Cheat_Sheet.html)。
