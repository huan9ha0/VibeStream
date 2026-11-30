# RustFS 浏览器直传跨域

## 启动

在项目根目录执行：

```powershell
./infra/start-rustfs.ps1
```

脚本合并 `compose.yaml` 与 `compose.cors.yaml`，仅创建或更新 RustFS，保留数据卷。
后续重建 RustFS 继续使用此脚本；仅用原始 compose.yaml 执行 up 可能移除覆盖配置。
普通 docker compose restart 不改变现有容器环境。

## 配置

- `RUSTFS_CORS_ALLOWED_ORIGINS`：`http://localhost:8080,http://localhost:9001`。
- 8080 为投稿页面，9001 保留管理控制台对 S3 API 的访问。
- RustFS 全局 CORS 按来源限制；当前版本响应允许 GET/POST/PUT/DELETE/OPTIONS/HEAD 及请求头，不是仅允许 PUT 的桶规则。
- 不修改桶策略、ACL 或密钥。浏览器直传仍需有效签名 URL，不携带应用 Cookie 或 CSRF Token。
- 如页面改用 127.0.0.1、不同端口或正式域名，须同步调整来源列表并重新运行脚本。

## 2026-11-09 实测

| 检查 | 结果 |
|---|---|
| 8080 来源 OPTIONS，申请 PUT + content-type | 200，返回正确 Allow-Origin 及允许方法/请求头 |
| untrusted.invalid 来源 OPTIONS | 200，但不返回 Allow-Origin，浏览器不会放行 |
| 匿名读取 hello.txt | 403 AccessDenied |

没有执行真实签名文件上传；前端仍使用原中转上传，待 complete/SSE 链路完成后切换。

参考：[RustFS CORS 配置](https://docs.rustfs.com/en/administration/cors)。
