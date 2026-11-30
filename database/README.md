# 数据库初始化

> **推荐用迁移脚本**，不要手工执行单个 SQL：
>
> ```bash
> bash database/migrate.sh                    # 全新库：按序建全部表
> bash database/migrate.sh --baseline          # 已有库：只登记版本，不执行
> COMPOSE_FILE=infra/loadtest/compose.yaml bash database/migrate.sh
> ```
>
> 迁移文件在 [migrations/](migrations/)，已应用版本记录在 `schema_version` 表。
> `schema.sql` 只保留为最初 10 张表的参考，新增表都在迁移里。

[schema.sql](schema.sql) 是第一版 8 张业务表的结构草案，尚未在 MySQL 中执行。字段、索引及应用约束见[数据库设计](../design/database.md)。

## 使用前提

- MySQL 8.0.16 或更新的 8.0 版本，InnoDB，默认 16 KB 页；启用严格 SQL 模式。
- 选择专用空数据库后执行脚本；脚本不创建或删除数据库，不写演示数据或账号密码。
- 仅用于首次初始化，不是可重复执行的迁移脚本。遇到同名表应停止检查，不要删表重试。
- MySQL DDL 会提交，中途失败不能靠一次 ROLLBACK 撤销全部操作。
- 时间统一使用 UTC；应用连接也要采用 UTC，脚本设置仅影响执行脚本的连接。

## 验证要求

环境搭建时，在隔离测试库验证：

1. 8 张表能够初始化，账号与关系唯一约束、CHECK 约束有效。
2. 关键列表查询使用合理索引，分页顺序符合接口约定。
3. 业务实现后验证无效引用、目标删除、关系与计数更新的并发处理。

表间没有物理外键，数据库不自动保证引用存在或执行级联删除。当前仅完成结构静态核对，未验证执行计划、并发或吞吐量。

## 参考资料

- [MySQL CHECK 约束](https://dev.mysql.com/doc/refman/8.0/en/create-table-check-constraints.html)
- [InnoDB 限制](https://dev.mysql.com/doc/refman/8.0/en/innodb-limits.html)
