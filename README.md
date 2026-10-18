# VibeStream

网页端短视频社区，支持视频浏览、投稿、评论、点赞收藏和关注。

已开始搭建后端：新增 Java 21 + Spring Boot 3.5.16 基础工程。MySQL 建表、Redis 读写和 RustFS 私有桶上传下载已由用户在本机验证；后端暂未接入这些服务，业务接口尚未实现。

## 文档导航

| 文档 | 内容 |
|---|---|
| [后端启动](backend/README.md) | IDEA 导入、运行与打包 |
| [产品说明](design/product.md) | 第一版范围、页面交互、原型边界 |
| [架构设计](design/architecture.md) | 技术选型、模块职责、性能与可用性 |
| [数据库设计](design/database.md) | 表结构、关联规则、索引和计数 |
| [接口设计](design/api.md) | 认证、请求响应、权限和错误处理 |
| [业务流程](design/business-flows.md) | 事务、并发、失败恢复和日志 |
| [数据库初始化](database/README.md) | 建表前提和验证要求 |

[查看交互原型](design/vibestream.html) · [查看建表脚本](database/schema.sql)

## 设计约定

- 后端采用模块化单体，按用户、媒体、视频、评论、社交划分职责。
- 登录使用 Sa-Token、Redis 和 HttpOnly Cookie；密码使用 BCrypt。
- 媒体采用 RustFS 私有桶，后端中转上传，浏览器通过短期签名地址播放。
- 第一版包含 8 张业务表，禁止物理外键，引用与事务一致性由应用保证。
- 文档中的“建议”“待确认”均未定稿；原型演示不代表真实服务能力。

前端技术栈、上传限制、会话策略等待确认项见各主题文档。当前可启动后端骨架，尚无可用的完整业务应用。
