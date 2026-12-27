# 栖居房屋管理系统开发规范

适用于本仓库的日常维护、功能开发和重构。新代码和本次修改的代码都按下列规范执行，避免夹带无关改动。

## 日常编码

- 先读改动模块和相关测试。修复缺陷先补可复现的用例，重构保留接口、持久化格式、错误提示、权限和界面行为。新增需求按用户最新说明执行。
- 目录按业务组织，类和函数围绕单一职责。用清楚的业务名称，动作用动词，布尔判断用 `is`、`has`、`can` 等表达。避免大而全的工具类、只有透传的接口层、无意义缩写和重复封装。
- 每行一条语句，每次声明一个变量，解构除外。复杂条件提取具名判断，优先提前返回。多行分支加大括号，避免在三元表达式中嵌套业务规则。常量、状态和金额要能看出含义与单位。
- 中文注释解释约束、兼容性和失败处理。公开接口写清参数、返回值及异常约定。注释随代码更新，清除失效注释、调试输出与废弃分支。
- 按 `.editorconfig` 编码和缩进。Java 用 4 个空格，Vue、TypeScript 和 CSS 用 2 个空格。PowerShell 脚本使用 UTF-8 BOM 和 CRLF，保留 Windows PowerShell 兼容性。
- Java 21 使用 Spotless 的 Palantir 格式和 Checkstyle。每个文件一个顶层类型，显式导入普通类，资源用 try-with-resources 释放。错误在边界统一转换，预期的忽略或重试要能看出原因。
- Vue 3 使用 `<script setup lang="ts">`。组件处理展示和交互，组合函数管理跨步骤状态、请求竞态、监听与清理。类型导入使用 `import type` 或行内 `type`，外部数据先校验。模板里的多步操作提取具名函数。

## 模块边界

- Java 后端按层分包，根包只保留程序入口。`controller` 接收 HTTP 参数和组装响应，`facade` 编排跨服务用例，`service` 执行业务规则，`dao` 提供仓储、Mapper 和数据库基础设施，`model` 放跨层模型。简单操作可由控制器调用单个服务。控制器和门面不直接访问 DAO，底层不能反向引用上层。
- 只有 DAO 能引用 Mapper 和调用 `Mappers.call`。仓储对外提供具名读写操作，查询投影和持久化实体放在 `dao.entity`，接口专用的输入放在 `model.dto`，输出放在 `model.vo`，共用的业务模型保留在 `model`。依赖通过构造器注入。多个业务服务共用 `BusinessTransactions`，同一操作内向仓储传入同一连接。
- 租约的余额索引必须和收退、作废、变更、续租关系在同一事务更新。计费以 `LeaseService` 为准，列表只用索引做筛选、计数和分页。变更算法须考虑旧库重建，并验证列表和逐份账单一致。
- 单表读写优先使用 MyBatis-Plus `BaseMapper` 和 `Wrappers.lambdaQuery`、`Wrappers.lambdaUpdate`，用实体方法引用指定字段。联表、聚合、批量和复杂条件放在 `src/main/resources/mapper/*Mapper.xml`。参数用 `#{...}` 绑定，动态排序等通过 `<choose>` 白名单处理。禁止在 Java 中拼写业务 SQL 或在 XML 中直接插值用户输入。
- 建表、索引与升级脚本放在 `server/src/main/resources/schema/`。SQLite 连接设置、事务及备份控制限定在 DAO 基础设施中。Mapper 复用当前事务连接。改动查询或映射时补充覆盖排序、空值、回滚或旧库兼容性的测试。`ArchitectureTest` 在 Maven 测试阶段检查层间依赖及 SQL 位置。
- 栖居后端位于 `server/src/main/java/io/zpb/house`。业务编排参考 `LeaseController → LeaseFacade → LeaseCommandService → LeaseRepository`。账号的单表查询参考 `AccountRepository`。新增 Mapper 在 `dao/Mappers` 注册。房源分页和 Excel 导出共用 `HousePageMapper.xml` 中的筛选和排序条件。
- 同一业务操作用同一个连接。保留写事务内的身份和版本复核，关联变更、日志与版本号一起提交或回滚。租约、账单和实收流水分开处理。金额按现有分单位和舍入规则计算。
- `web/src` 中业务接口放 `api/`，类型放 `types/`，领域数据和纯计算放 `models/`，组合函数放 `composables/`。房源列表参考 `useHouseList`，登录和改密参考 `useAuthentication`。列表内滚动，轮询避免打断编辑，旧请求不得覆盖新结果。
- C# 使用 4 空格、独立行大括号和有意义的方法名。保持现有 .NET Framework 编译器可用。启动、连接、WebView、更新分别维护。新增客户端编译文件同步维护 `desktop/ClientSources.ps1`。服务宿主、控制台和供电管理各自负责资源释放。
- 保护离线授权、更新包校验、数据目录和卸载保留行为。正式包与演示资料隔离，每个 Windows 架构保留一个固定名称的 MSI，内部升级号由安装脚本维护。

## 常用检查

在仓库根目录运行。开发环境使用同级 zpbLicense 的脚本和 Maven Wrapper。首次安装依赖可直接运行 `.\Build.ps1`。本地 SDK 8 及以上版本用于 C# 格式检查，客户端和服务器运行时不依赖该 SDK。

```powershell
. ..\zpbLicense\scripts\Tools.ps1
npm.cmd --prefix web run format
npm.cmd --prefix web run lint
npm.cmd --prefix web run build
..\zpbLicense\mvnw.cmd -f server/pom.xml spotless:apply
..\zpbLicense\mvnw.cmd -f server/pom.xml verify
.\scripts\Format-CSharp.ps1 -Fix
.\scripts\Format-CSharp.ps1
```

修改对应模块时运行相关检查。格式化命令会写入文件，核对差异后再提交。完整检查使用 `.\Build.ps1`，依赖已就绪且锁文件未变时可加 `-SkipInstall`。安装包改动额外运行 `.\Build.ps1 -WithInstaller` 和 `.\installer\tests\Test-Host.ps1`。

业务回归按改动选择 `node tests/workflow.mjs --xlsx`、`node tests/leasing.mjs`、`node tests/gallery.mjs` 和 `node tests/recovery.mjs`。桌面更新还需运行 `desktop/tests` 对应脚本，依赖与测试环境见 README。

## 交付前

- 先看 `git status` 和差异，保留用户改动。按模块组织提交，提交前运行 `git diff --cached --check`。不要提交真实凭据、密钥、授权码、数据库、备份、缓存、发布文件和本地 IDE 配置。
- 测试用独立目录和临时服务。不要用正式数据做破坏性验证。交付时说明影响范围、执行结果和未验证的部分。只有用户要求时才推送、部署或操作正在运行的服务。
