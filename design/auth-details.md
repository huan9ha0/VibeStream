# 认证实现细节

这是 [API 契约第2节](api.md#2-认证与-cookie) 的补充资料，实现时查阅。Cookie 方案已确认；7天有效期、多设备登录、Cookie具体属性和CSRF配置仍是待审阅建议，尚未实现。本次仅调整文档展示，不改变认证方案。

已确认 HttpOnly Cookie 认证，Sa-Token + Redis 保存会话；建议前后端通过同一站点的 `/api` 访问，开发时走前端代理。

- Cookie 名称建议 `vibestream_session`，`HttpOnly; SameSite=Lax; Path=/api`，不设置 Domain；正式 HTTPS 环境加 Secure，本机 HTTP 开发单独配置。
- JavaScript 不读取会话 Token，也不把 Token 放 localStorage 或响应 JSON。会话建议固定有效期 7 天、不自动续期；允许多设备登录，退出只影响当前会话。期限和多端策略待审阅。
- Cookie 自动发送，因此配套 CSRF：`GET /auth/csrf` 建立短期匿名上下文或复用当前会话，返回 csrfToken；前端仅在内存中保存。所有 POST/PUT/PATCH/DELETE，包括注册、登录和上传，携带 `X-CSRF-Token`，后端验证其与上下文绑定，并校验 Origin，必要时回退检查 Referer。
- 登录成功重新生成会话并轮换 CSRF Token，响应带新 csrfToken；退出时失效当前会话并清 Cookie。登录前匿名上下文也有明确短期过期时间，建议 30 分钟。
- 缺失/不匹配的 CSRF 返回 403 `CSRF_INVALID`；重新获取 CSRF 后由用户重试写操作，不自动重放发表评论或上传。
- 不使用允许任意来源携带凭据的跨域配置。确需跨域时仅允许明确的前端 Origin。
- 公开读取接口：不携带会话或会话过期时按游客返回 `viewer: null`；有效会话返回个人状态。会话查询依赖故障时返回 503，不伪装成“未点赞”。受保护接口过期返回 401，Redis 故障返回 503。
- 受保护接口先验证身份，再验证 CSRF 与资源权限；登录/注册使用匿名 CSRF 上下文。停用账号不可写入，返回 403 `ACCOUNT_DISABLED`。
