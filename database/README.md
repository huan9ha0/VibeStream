# VibeStream 数据库结构

`schema.sql` 是第一版 8 张表的完整结构草案，尚未在 MySQL 中执行。设计说明见 `../design/database.md`。

## 执行前提

- MySQL 8.0.16 或更新的 8.0 版本，InnoDB，默认 16 KB 页；CHECK 约束从 8.0.16 开始真正执行。
- 选择一个专用空数据库后执行脚本。脚本不创建或删除数据库、不写演示数据、不包含任何账号密码。
- 使用严格 SQL 模式，避免超长字段被静默截断。应用连接使用 UTC，与 DATETIME(3) 的时间约定保持一致。
- 脚本只用于首次初始化，不是可重复运行的迁移脚本；遇到同名表应停止并检查，不能靠删表解决。
- MySQL DDL 会提交，执行中途失败不能靠一次 ROLLBACK 回到执行前。现阶段不在现有数据库验证。

## 字段约定

| 内容 | 第一版取值 |
|---|---|
| 普通实体 ID | 有符号 BIGINT 自增，对外返回字符串 |
| 关系表 ID | 两个业务 ID 组成联合主键，无额外自增 ID |
| 登录账号 | 4–32 位 ASCII 字母、数字、下划线；服务端转小写，数据库唯一比较不区分大小写 |
| BCrypt 哈希 | VARCHAR(100)，区分大小写；输入密码长度规则在认证设计时明确 |
| 昵称 / 简介 | VARCHAR(20) / VARCHAR(100) |
| 视频文案 / 评论 | VARCHAR(300) / VARCHAR(300)，正常内容非空 |
| 文件标识 | 桶名 63、对象标识 512 个 ASCII 字符，大小写敏感；这是应用限制，不是 S3 的完整上限 |
| 时间 | DATETIME(3)，UTC |
| 计数 | BIGINT，非负 CHECK 约束 |
| 文本字符集 | utf8mb4，支持中文和表情 |

应用校验用户名字符集和内容，不让用户自定对象标识。前端的字符计数应与服务端一致，不能仅依赖 JavaScript 字符串长度判断表情字数。

## 状态约定

| 表 | 状态值 |
|---|---|
| app_user | 0 正常；1 停用 |
| video | 0 已发布；1 已删除 |
| comment | 0 正常；1 已删除 |
| media_file | 0 上传中；1 就绪；2 已关联；3 待清理；4 已清理 |
| media_file.purpose | 1 视频；2 封面；3 头像 |

不额外增加 is_deleted 与 status 表达同一件事。删除 video/comment 时同时写 status 和 deleted_at，删除 comment 还必须清空 content。

## 数据库保证与应用责任

数据库保证账号和关系唯一、引用对象存在、状态合法、计数非负、不能关注自己。外键采用默认限制行为，不自动级联删除数据。

应用必须处理：

- 文件属于当前用户、用途与关联位置一致、文件校验通过；通过状态条件更新保证一次关联。
- 上传前登记文件，上传中/就绪状态设置 expires_at，待清理状态设置 next_cleanup_at；已关联状态清空过期时间。
- 一级评论的 root_comment_id 与 reply_to_comment_id 同时为空；回复同时非空，根必须是同视频下的一级评论，目标必须处于同讨论串，禁止自引用或循环。
- 删除一级评论及所有正常回复、扣减视频评论数在同一事务中完成；重复请求不得重复扣数。
- 关系及计数的原子更新、统一锁顺序、有限重试。不能只靠数据库外键认定已删除作品仍可互动。
- 关注/粉丝统计由社交模块执行带索引 COUNT，关系状态列表批量查询，避免一行一次查询。
- 视频删除后的喜欢/收藏列表及数量只统计仍可见的视频，不能直接 COUNT 全部历史关系。
- 当前没有注销账号功能；不可直接物理删除带有作品、评论或文件引用的用户。

## 列表查询口径

- 推荐、作者作品：已发布作品，按 published_at、id 倒序。
- 我的喜欢/收藏：当前用户的关系，关联已发布作品，按关系 created_at、video_id 倒序。
- 一级评论最新：video_id 固定、root_comment_id 为空、status 正常，按 created_at、id 倒序。
- 一级评论最热：同样过滤，按 like_count、created_at、id 倒序。
- 展开回复：根评论和视频有效，按 root_comment_id 和正常状态过滤，created_at、id 正序。
- 关注与粉丝：分别按 follower_id / followee_id 过滤，created_at、另一方 ID 倒序。

所有列表都限制页大小。时间相同用 ID 排序，游标同时携带时间和 ID；热评还需要点赞数。热门排序随点赞变化可能漂移，前端去重，第一版不提供跨页快照。

## 验证边界

本轮只做文档和结构静态核对，不代表 MySQL 已成功建表，也未验证执行计划、并发事务或吞吐量。进入本地环境搭建后，再用隔离测试库验证初始化、唯一约束、CHECK、外键和关键查询。

官方参考：

- CHECK：https://dev.mysql.com/doc/refman/8.0/en/create-table-check-constraints.html
- 外键：https://dev.mysql.com/doc/refman/8.0/en/constraint-foreign-key.html
- 索引长度：https://dev.mysql.com/doc/refman/8.0/en/innodb-limits.html
