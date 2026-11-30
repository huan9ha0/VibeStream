$ErrorActionPreference = 'Stop'
$composeBase = Join-Path $PSScriptRoot 'compose.yaml'
$composeCors = Join-Path $PSScriptRoot 'compose.cors.yaml'
docker compose -f $composeBase -f $composeCors up -d --no-deps rustfs
if ($LASTEXITCODE -ne 0) { throw 'RustFS 启动失败' }
