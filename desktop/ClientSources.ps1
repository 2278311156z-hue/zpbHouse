# 客户端及桌面集成测试共用同一组源文件，避免分拆窗口后遗漏编译项。
@(
    'Client.cs'
    'ClientInstance.cs'
    'Shortcut.cs'
    'Common.cs'
    'Connect.cs'
    'Discovery.cs'
    'ServerChoice.cs'
    'WebViewLoader.cs'
    'Workspace.cs'
    'Workspace.Updates.cs'
    'SavedLogin.cs'
    'ClientFleet.cs'
    'ClientUpdate.cs'
) | ForEach-Object { Join-Path $PSScriptRoot $_ }
