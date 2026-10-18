# VibeStream 后端

基于 Java 21 和 Spring Boot 的最小后端骨架，目前仅验证应用上下文能够启动。

## 导入与启动

可在 IntelliJ IDEA 中打开 `backend/pom.xml` 作为 Maven 项目。以下命令在 `backend` 目录执行：

```bash
mvn spring-boot:run
```

默认监听 `8080` 端口。当前没有业务接口，访问根路径返回 `404` 属于预期行为。

## 验证与打包

```bash
mvn verify
```

构建后的可执行 JAR 位于 `target/vibestream-backend-0.0.1-SNAPSHOT.jar`。