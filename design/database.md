# 数据库设计

状态：8 张表范围已确认，结构草案见 [schema.sql](../database/schema.sql)，尚未执行。表间使用逻辑关联，禁止物理外键。

## 设计范围

一个 MySQL 数据库保存业务数据；会话放 Redis，媒体文件放 RustFS。账号密码注册、按发布时间倒序推荐、默认封面为当前设计建议，待确认。暂不加手机号、邮箱或第三方账号绑定。不单独建立粉丝、互关、主页、热评或登录 Token 表。

## 表与模块归属

| 模块 | 表 | 用途 |
|---|---|---|
| 用户与身份 | app_user | 账号、密码哈希、个人资料 |
| 媒体文件 | media_file | 文件归属、RustFS 对象标识、校验结果和清理状态 |
| 视频内容 | video | 作者、文案、媒体关联、发布状态和计数 |
| 视频内容 | video_like | 用户对视频的点赞关系 |
| 视频内容 | video_favorite | 用户对视频的收藏关系 |
| 评论 | comment | 一级评论与所有回复 |
| 评论 | comment_like | 用户对评论的点赞关系 |
| 社交 | user_follow | 单方向关注关系，支持正向和反向查询 |

## 字段约定

完整类型、空值、默认值和索引以 [schema.sql](../database/schema.sql) 为准，执行前提见[数据库初始化](../database/README.md)。

| 内容 | 约定 |
|---|---|
| 主键 | 实体使用有符号 BIGINT 自增；关系表使用两个业务 ID 的联合主键；对外 ID 为字符串 |
| 时间与文本 | DATETIME(3)，UTC；文本使用 utf8mb4，长度按 Unicode 码点校验 |
| 登录账号 | 4–32 位 ASCII 字母、数字、下划线，服务端转小写，唯一比较不区分大小写 |
| 密码哈希 | VARCHAR(100)，区分大小写；密码输入规则见[接口设计](api.md#3-用户与身份接口) |
| 文本长度 | 昵称 20、简介 100、文案和评论各 300；正常文案与评论非空 |
| 文件标识 | 桶名 63、对象键 512 个 ASCII 字符，区分大小写；属于应用限制，不是 S3 完整上限 |
| 计数 | BIGINT，非负 CHECK；关系和计数在同一事务中更新 |

### 状态值

| 字段 | 取值 |
|---|---|
| app_user.status | 0 正常；1 停用 |
| video.status / comment.status | 0 正常（视频为已发布）；1 已删除 |
| media_file.status | 0 上传中；1 就绪；2 已关联；3 待清理；4 已清理 |
| media_file.purpose | 1 视频；2 封面；3 头像 |

不重复增加 is_deleted。删除视频或评论时写 status 和 deleted_at，删除评论同时清空正文。

## 数据表

### 1. app_user

| 字段 | 说明 |
|---|---|
| id | 用户 ID |
| username | 唯一登录账号；明确规范化规则后存储 |
| password_hash | BCrypt 密码哈希，不保存明文或可逆密码 |
| nickname | 昵称，允许重名 |
| bio | 个人简介 |
| avatar_file_id | 关联媒体文件；空值表示默认头像 |
| status | 账号状态：正常、停用；不代表第一版增加管理后台 |
| created_at / updated_at | 创建与更新时间 |

关键约束：username 唯一。密码哈希不进入任何用户资料响应。默认头像使用系统默认资源，不为每位用户复制文件。

第一版暂不把关注数、粉丝数放进用户表：由社交模块按带索引的关系表统计，避免社交模块频繁修改用户模块的数据。以后有明确性能瓶颈再单独设计社交计数。

### 2. media_file

| 字段 | 说明 |
|---|---|
| id | 文件记录 ID |
| owner_id | 上传用户 |
| purpose | 用途：视频、封面、头像 |
| bucket / object_key | RustFS 桶名、对象标识；不保存签名 URL |
| original_name | 原始文件名，仅作展示，不能直接作为对象路径 |
| content_type / size_bytes | 后端确认的类型和大小 |
| duration_ms / width / height | 视频时长和媒体尺寸；不适用时为空 |
| status | 上传中、就绪、已关联、待清理、已清理 |
| expires_at | 未关联文件的清理期限；已关联后清空 |
| next_cleanup_at / cleanup_attempts | 待清理文件的下次重试时间与尝试次数 |
| created_at / updated_at | 创建与更新时间 |

关键约束：(bucket, object_key) 唯一，对象标识按大小写敏感方式比较；每次上传使用新的随机对象标识，不使用原始文件名覆盖现有对象。

上传前登记文件及对象标识。上传中、就绪状态设置 expires_at，关联后清空；待清理状态设置 next_cleanup_at。文件归属、用途、校验状态及一次关联由应用保证，发布与清理通过条件更新协调，详见[上传和发布](business-flows.md#3-上传和发布)。

### 3. video

| 字段 | 说明 |
|---|---|
| id | 视频作品 ID |
| author_id | 作者用户 ID |
| video_file_id | 视频文件 ID，唯一关联 |
| cover_file_id | 封面文件 ID，可为空 |
| caption | 作品文案 |
| status | 已发布、已删除 |
| like_count / favorite_count | 当前有效点赞数、收藏数，默认 0 |
| comment_count | 有效评论及回复总数，默认 0；删除内容不计入 |
| published_at | 发布时间 |
| created_at / updated_at / deleted_at | 创建、更新及删除时间 |

第一版不提供草稿箱：文件处理阶段由媒体记录表达，文件就绪后才插入已发布作品。无需为每次失败上传生成一条公开作品。

原型中的视频时长、编码、尺寸由关联媒体提供，不重复复制多个来源。预置视频与用户投稿使用相同结构，不另建预置素材业务表。

### 4. video_like

字段：user_id、video_id、created_at。

使用 (user_id, video_id) 联合主键，既标识关系，也防止重复点赞。取消点赞删除关系，再次点赞重新插入，created_at 表示最近一次点赞时间。

消费端按消息顺序计算状态和计数变化，再批量保存最终点赞关系、删除最终取消的关系。同批先取消再重新点赞时刷新 created_at。使用过 liked 字段的本地数据库，停止后端后执行 [移除 liked 的迁移脚本](../database/alter-video-like-remove-liked.sql)，先清除 liked=0 的记录，再删除字段和调整索引。操作去重记录与计数分桶保持不变。

### 5. video_favorite

字段：user_id、video_id、created_at。

使用 (user_id, video_id) 联合主键。取消收藏删除关系。喜欢与收藏只允许读取当前登录用户的列表，前端传入其他用户 ID 不会获得访问权。

### 6. comment

| 字段 | 说明 |
|---|---|
| id | 评论或回复 ID |
| video_id | 所属视频 |
| author_id | 发言用户 |
| root_comment_id | 一级评论为空；回复指向所属一级评论 |
| reply_to_comment_id | 一级评论为空；回复指向实际被回复的评论或回复 |
| content | 评论正文，以纯文本处理 |
| like_count | 当前有效点赞数，默认 0 |
| status | 正常、已删除 |
| created_at / updated_at / deleted_at | 创建、更新及删除时间 |

回复示例：B 回复一级评论 A，则 root=A、reply_to=A；C 再回复 B，则 root=A、reply_to=B。页面都放在 A 的回复列表里，避免无限嵌套。

不额外保存 reply_to_user_id，因为被回复用户可以从 reply_to_comment_id 查询，避免两份数据不一致。回复数量可按 root_comment_id 批量统计，第一版不增加冗余计数字段。

写入时检查：一级评论的 root_comment_id 与 reply_to_comment_id 同时为空，回复则同时非空。根评论必须是同视频下的一级评论，目标属于同一讨论串且未删除；禁止自引用或循环。

删除一级评论时，作者可连同所有回复一起删除，包括他人回复；同一事务清空被删正文，按实际变更行数扣减视频评论数，重复删除不重复扣数。

单条回复建议仅删除自身；后续回复仍保留，指向已删目标时显示提示，不返回被删正文。该行为待确认。删除与新增回复、点赞的协调见[评论事务](business-flows.md#5-点赞收藏与评论事务)。

### 7. comment_like

字段：user_id、comment_id、created_at。

使用 (user_id, comment_id) 联合主键。点赞前检查评论及所属视频可用。取消点赞只在关系实际存在并成功删除时减少计数。

### 8. user_follow

字段：follower_id（发起关注的人）、followee_id（被关注的人）、created_at。

使用 (follower_id, followee_id) 联合主键。限制两个 ID 不能相同。

- A 关注 B：写入 (A, B)。
- A 取消关注 B：删除 (A, B)。
- A 将 B 移出粉丝：删除 (B, A)。
- A 和 B 互关：同时存在 (A, B)、(B, A)，不再保存互关状态。

关注列表按 follower_id 查询，粉丝列表按 followee_id 查询。数量使用相同条件统计。重复请求不会重复增加关系；移除粉丝和取消关注都要使用服务端识别出的当前用户 ID。

## 索引与查询

| 表 | 查询 | 索引建议 |
|---|---|---|
| app_user | 账号登录 | UNIQUE(username) |
| media_file | 定位存储对象 | UNIQUE(bucket, object_key) |
| media_file | 未关联文件过期扫描 | (status, expires_at, id) |
| media_file | 文件清理重试 | (status, next_cleanup_at, id) |
| video | 作者作品列表 | (author_id, status, published_at, id) |
| video | 初版推荐列表 | (status, published_at, id) |
| video | 防止重复发布同一文件 | UNIQUE(video_file_id) |
| video_like / video_favorite | 我的喜欢、收藏 | (user_id, created_at, video_id) |
| video_like / video_favorite | 按视频核对关系或分批清理 | (video_id, user_id) |
| comment | 一级评论最新排序 | (video_id, root_comment_id, status, created_at, id) |
| comment | 一级评论热度排序 | (video_id, root_comment_id, status, like_count, created_at, id) |
| comment | 展开回复、定位待删除回复 | (root_comment_id, status, created_at, id) |
| comment_like | 按评论核对点赞或清理 | (comment_id, user_id) |
| user_follow | 关注列表和数量 | (follower_id, created_at, followee_id) |
| user_follow | 粉丝列表和数量 | (followee_id, created_at, follower_id) |

关系表还有各自的联合主键。comment 的列表查询仅返回正常状态的评论和回复，同时检查根评论和作品的可见性；索引据此包含 status。

列表使用有限页大小及游标翻页，避免一次性加载全部视频、粉丝或回复。热评按点赞数、时间、ID 排序，不另建热评表；点赞数在翻页期间变化可能导致排序漂移，第一版接受并按 ID 去重，不承诺快照一致。

以上查询索引已写入 SQL，另保留头像、媒体上传者、视频封面、评论作者和回复目标的关联字段索引，用于反向查找与关联清理；已有组合索引能覆盖查询时不再增加重复单列索引。这些普通索引不校验引用完整性。尚未进行执行计划或压力测试。

## 应用约束

- 数据库保证账号和关系唯一、状态合法、计数非负、不能关注自己；引用存在性、权限、同视频评论关系及文件用途由应用检查。
- 引用校验与目标删除在同一事务中协调，不只在事务外查一次存在性；锁顺序和失败处理见[事务规则](business-flows.md#9-逻辑外键与事务规则)。
- 关系与计数按实际变更行数原子更新，禁止先读数再覆盖；视频计数由视频模块维护。
- 已删除视频不出现在推荐、作品、喜欢、收藏和评论读取中，也不签发新地址；喜欢/收藏数量必须关联可见视频统计。
- 关注/粉丝数采用带索引 COUNT，列表关系状态批量读取，暂不增加用户统计表或 Redis 计数。
- 当前没有注销账号功能，不能直接物理删除仍被作品、评论或文件引用的用户。
- 媒体清理与大文件传输不占用长数据库事务，业务记录和待清理状态先提交，再处理存储操作。

## 待验证

在隔离数据库验证建表、唯一约束、CHECK、关键查询执行计划及并发引用/删除场景。当前仅静态核对结构，未完成数据库运行或性能验证。
