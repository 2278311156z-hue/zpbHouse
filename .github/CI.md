# 栖居自动检查

[verify.yml](workflows/verify.yml) 的 `checks` 作业在推送到 `main`、拉取请求和手动运行时检查 Java 格式、前端代码与构建，以及桌面和安装程序的 C# 格式。此作业无需授权仓库权限。

## 后端与浏览器联调

服务端依赖 `io.zpb:license-client-java:1.0.0`。只有 `main` 推送和从 `main` 手动运行时，`backend` 作业才会读取固定版本的授权 SDK，执行 Maven 验证以及房源、租约、恢复测试。拉取请求不向作业提供跨仓库凭据。

如果需要启用该作业，在栖居仓库的 **Settings → Secrets and variables → Actions** 添加名为 `ZPB_LICENSE_READ_TOKEN` 的仓库机密。令牌仅选择 `2278311156z-hue/zpbLicense` 仓库，授予 **Contents → Read-only**。不要复制正式授权码、私钥、密钥库或签发账号。仓库机密仅传给指定版本的检出操作，运行器不持久化 Git 凭据，也不上传构建产物或测试数据。

未配置令牌时，`main` 工作流会显示警告并跳过 `backend`。此时绿色的 `checks` 只代表独立检查通过。SDK 升级后，核对并更新 `verify.yml` 中对应的完整提交哈希。

## 本机等价验证

本机已有同级 `zpbLicense` 时，可直接在栖居仓库根目录用 PowerShell 执行以下命令，无需额外配置 GitHub 机密。以下步骤只构建服务端与演示页面，不执行桌面签名或安装。请先停止演示，逐条执行，失败时停止。

```powershell
. ..\zpbLicense\scripts\Tools.ps1
..\zpbLicense\mvnw.cmd -f ..\zpbLicense\pom.xml -B -ntp -pl license-client-java -am install
npm.cmd ci --prefix ..\zpbLicense\e2e --ignore-scripts --no-audit --no-fund
npm.cmd ci --prefix web --no-audit --no-fund
npm.cmd --prefix web run build -- --mode demo
node demo/prepare.mjs
..\zpbLicense\mvnw.cmd -B -ntp -f server/pom.xml clean verify '-Dhouse.mode=demo' "-Dhouse.keys=$PWD\.demo\keys"
Copy-Item -LiteralPath server/target/server.jar -Destination .demo/demo.jar
if (!(Test-Path .tools/runtime/bin/java.exe)) {
    New-Item -ItemType Directory -Path .tools -Force | Out-Null
    $modules = 'java.se,jdk.accessibility,jdk.charsets,jdk.crypto.ec,jdk.crypto.mscapi,jdk.jfr,jdk.localedata,jdk.management,jdk.naming.dns,jdk.net,jdk.security.auth,jdk.unsupported,jdk.unsupported.desktop,jdk.zipfs'
    & "$env:JAVA_HOME\bin\jlink.exe" --add-modules $modules --output .tools/runtime --strip-debug --compress=zip-6 --no-header-files --no-man-pages
}
node tests/workflow.mjs
node tests/leasing.mjs
node tests/recovery.mjs
```
