# 为 APK 版编译 socfreqd。
#
# 与模块版唯一的差别是 SF_MODDIR：守护内部有几处硬编码路径必须在 App 布局下成立——
#   restart 时 execl(SF_MODDIR "/socfreqd")
#   adapt/<soc>.conf 兜底、app_categories.conf 兜底、disable/remove 标记检查
# 所以不能直接复用模块里那份二进制，必须带正确的 SF_MODDIR 重编一次。
#
# 为什么用 -include 头文件而不是 -DSF_MODDIR="..."：
# 宏值本身要带引号（C 字符串字面量），而 PowerShell 传原生参数时会把内层引号
# 吃掉，响应文件里的 \" 又要跟 clang 的转义规则打架。改成先写一个小头文件
# （#define SF_MODDIR "..."），命令行只多一个 -include 路径，没有任何引号问题。
#
# 用法：
#   powershell -File tools/build_app_daemon.ps1 -ModuleDir ..\..\Soc智能限频 -Out <输出文件>
param(
  [Parameter(Mandatory=$true)][string]$ModuleDir,
  [Parameter(Mandatory=$true)][string]$Out,
  [switch]$ForceNdk          # 跳过 musl，强制走 NDK（musl 出问题时用）
)

$ErrorActionPreference = 'Continue'
$appModDir = '/data/adb/soc_freqcap/app/modules/soc_freqcap'

# 优先走 musl：产物约 290 KB，bionic 是 930 KB，APK 的 payload 跟着小一半。
# 找不到工具链（或编译失败）就安静回退 NDK，不让构建卡死在环境上。
function Try-Musl {
  if($ForceNdk){ return $false }
  $script = Join-Path $ModuleDir 'tools\build_musl.ps1'
  if(-not (Test-Path $script)){ return $false }
  '=== 尝试 musl 构建 ==='
  $zl = $env:SOC_ZLIB_DIR
  $argv = @('-NoProfile','-ExecutionPolicy','Bypass','-File',$script,
            '-Out',$Out,'-ModDir',$appModDir)
  if($zl){ $argv += @('-ZlibDir',$zl) }
  & powershell @argv 2>&1 | Out-String
  return ($LASTEXITCODE -eq 0) -and (Test-Path $Out)
}

function Find-Clang {
  $roots = @()
  foreach($e in @($env:ANDROID_NDK_HOME, $env:ANDROID_NDK_ROOT)){ if($e){ $roots += $e } }
  if($env:ANDROID_HOME){ $roots += (Join-Path $env:ANDROID_HOME 'ndk') }
  if($env:LOCALAPPDATA){ $roots += (Join-Path $env:LOCALAPPDATA 'Android\Sdk\ndk') }
  if($env:USERPROFILE){ $roots += (Join-Path $env:USERPROFILE 'AppData\Local\Android\Sdk\ndk') }
  foreach($r in ($roots | Select-Object -Unique)){
    if(-not (Test-Path $r)){ continue }
    $cands = @($r)
    $cands += (Get-ChildItem $r -Directory -ErrorAction SilentlyContinue |
               Where-Object { Test-Path (Join-Path $_.FullName 'toolchains') } |
               ForEach-Object { $_.FullName })
    foreach($c in $cands){
      $bin = Join-Path $c 'toolchains\llvm\prebuilt\windows-x86_64\bin'
      if(-not (Test-Path $bin)){ continue }
      foreach($n in @('aarch64-linux-android21-clang.cmd','aarch64-linux-android21-clang.exe')){
        $p = Join-Path $bin $n
        if(Test-Path $p){ return $p }
      }
    }
  }
  return $null
}

if(Try-Musl){
  '=== musl 构建完成 ==='
  exit 0
}
'WARN musl 不可用，回退 bionic'

$cc = Find-Clang
if(-not $cc){ 'FAIL 找不到 aarch64-linux-android21-clang（装 NDK 或设 ANDROID_NDK_HOME）'; exit 1 }

$srcMain  = Join-Path $ModuleDir 'src\socfreqd.c'
$srcIcon  = Join-Path $ModuleDir 'src\icon.c'
$srcInfo  = Join-Path $ModuleDir 'src\appinfo.c'
$srcAdapt = Join-Path $ModuleDir 'src\adapt.c'
foreach($f in @($srcMain,$srcIcon,$srcInfo,$srcAdapt)){
  if(-not (Test-Path $f)){ "FAIL 缺少源码 $f"; exit 1 }
}

$outDir = Split-Path $Out -Parent
if(-not (Test-Path $outDir)){ New-Item -ItemType Directory -Force -Path $outDir | Out-Null }

# 头文件放临时目录：放输出目录会被当成 asset 打进 APK，还得再加一条 ignore
$hdr = Join-Path ([System.IO.Path]::GetTempPath()) 'sf_app_paths.h'
$hdrBody = @(
  '/* 由 tools/build_app_daemon.ps1 生成，勿手改 */',
  '#ifndef SF_APP_PATHS_H',
  '#define SF_APP_PATHS_H',
  ('#define SF_MODDIR "' + $appModDir + '"'),
  '#endif'
)
Set-Content -Path $hdr -Value $hdrBody -Encoding ASCII

'=== 编译（APK 版守护）==='
"clang: $cc"
"SF_MODDIR: $appModDir"
$cflags = @('-static','-O2','-s','-Wall','-Wextra',
            '-Wl,-z,max-page-size=16384',
            '-include',$hdr,
            '-o',$Out,
            $srcMain,$srcIcon,$srcInfo,$srcAdapt,'-lz')
& $cc @cflags 2>&1 | Out-String
$rc = $LASTEXITCODE
if($rc -ne 0){ "FAIL 编译失败（退出码 $rc）"; exit 1 }
if(-not (Test-Path $Out)){ 'FAIL 没有产出二进制'; exit 1 }

'=== 补 TLS 对齐 ==='
& node (Join-Path $ModuleDir 'tools\fix_tls_align.js') $Out 2>&1 | Out-String
if($LASTEXITCODE -ne 0){ 'FAIL TLS 对齐修复失败'; exit 1 }

'=== 加载期自检 ==='
& (Join-Path $ModuleDir 'tools\check_loadable.ps1') $Out static 2>&1 | Out-String
if($LASTEXITCODE -ne 0){ 'FAIL 加载期自检未通过'; exit 1 }

"OK  $((Get-Item $Out).Length) 字节"
exit 0
