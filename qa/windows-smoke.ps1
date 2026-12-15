# 仅验证本仓库生成的预览版。启动五次，最后一轮验证交互与空闲指标。
param([ValidateSet('release','debug')][string]$Profile='release')
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName UIAutomationClient,UIAutomationTypes
$exe = (Resolve-Path "$PSScriptRoot/../desktop/src-tauri/target/$Profile/timetable-preview.exe").Path
function Find-PreviewElement($root, $name) {
    $condition = [System.Windows.Automation.PropertyCondition]::new(
        [System.Windows.Automation.AutomationElement]::NameProperty,$name)
    $root.FindFirst([System.Windows.Automation.TreeScope]::Descendants,$condition)
}
function Wait-PreviewElement($root, $name) {
    $timer = [Diagnostics.Stopwatch]::StartNew()
    do {
        $p.Refresh()
        if ($p.MainWindowHandle -ne 0) {
            $root = [System.Windows.Automation.AutomationElement]::FromHandle($p.MainWindowHandle)
        }
        $element = Find-PreviewElement $root $name
        if ($element) { return $element }
        Start-Sleep -Milliseconds 25
    } while ($timer.Elapsed.TotalSeconds -lt 12)
    $names = $root.FindAll([System.Windows.Automation.TreeScope]::Descendants,[System.Windows.Automation.Condition]::TrueCondition) | ForEach-Object {$_.Current.Name} | Select-Object -First 15
    throw "未显示 $name，窗口 $($p.MainWindowTitle)，内容 $names"
}
function Invoke-PreviewButton($root, $name) {
    $item = Wait-PreviewElement $root $name
    $item.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
}
function Get-PreviewMetrics($app) {
    $children = Get-CimInstance Win32_Process -Filter "Name='msedgewebview2.exe'"
    $ids = @($app.Id)
    do {
        $more = @($children | Where-Object { $_.ParentProcessId -in $ids -and $_.ProcessId -notin $ids } | ForEach-Object ProcessId)
        $ids += $more
    } while ($more.Count)
    if ($ids.Count -lt 2) { throw '未找到渲染进程' }
    $rows = @(Get-CimInstance Win32_PerfFormattedData_PerfProc_Process | Where-Object { $_.IDProcess -in $ids })
    if ($rows.Count -ne $ids.Count) {throw '进程计数不一致'}
    $before = (Get-Process -Id $ids | Measure-Object CPU -Sum).Sum
    $watch = [Diagnostics.Stopwatch]::StartNew()
    Start-Sleep -Seconds 5
    $after = (Get-Process -Id $ids | Measure-Object CPU -Sum).Sum
    $percent = 100 * ($after-$before) / $watch.Elapsed.TotalSeconds / [Environment]::ProcessorCount
    $listen = @(Get-NetTCPConnection -State Listen | Where-Object OwningProcess -In $ids)
    [PSCustomObject]@{
        Processes=$ids.Count
        PrivateWorkingSetBytes=($rows | Measure-Object WorkingSetPrivate -Sum).Sum
        CpuPercent=[Math]::Round($percent,4)
        ListeningSockets=$listen.Count
    } | ConvertTo-Json -Compress
}
$times = @()
for ($i=1; $i -le 5; $i++) {
    $timer = [Diagnostics.Stopwatch]::StartNew()
    $p = Start-Process -FilePath $exe -PassThru -WindowStyle Hidden
    try {
        do {
            Start-Sleep -Milliseconds 20
            $p.Refresh()
            if ($p.HasExited -or $timer.Elapsed.TotalSeconds -gt 12) {throw '窗口未就绪'}
        } until ($p.MainWindowHandle -ne 0 -and $p.MainWindowTitle -eq '课表查询预览版')
        $root = [System.Windows.Automation.AutomationElement]::FromHandle($p.MainWindowHandle)
        $null = Wait-PreviewElement $root '数据结构 明理 B305 顾遥 进行中'
        if (!(Wait-PreviewElement $root '下一周').Current.IsEnabled) { throw '切周不可用' }
        $times += $timer.ElapsedMilliseconds
        "第 $i 次 $($times[-1]) ms"
        if ($i -eq 5) {
            "中位数 $(($times | Sort-Object)[2]) ms，最慢 $(($times | Sort-Object)[4]) ms"
            Invoke-PreviewButton $root '创新实践 创客中心 冲突'
            $null = Wait-PreviewElement $root '许南'
            Invoke-PreviewButton $root '关闭详情'
            '详情验证通过'
            Start-Sleep -Seconds 60
            Get-PreviewMetrics $p
            for ($j=1; $j -le 10; $j++) {
                Invoke-PreviewButton $root '下一周'
                $null = Wait-PreviewElement $root '2026.10.19 — 2026.10.25'
                Invoke-PreviewButton $root '本周'
                $null = Wait-PreviewElement $root '数据结构 明理 B305 顾遥 进行中'
            }
            '20 次切周验证通过'
            Start-Sleep -Seconds 60
            Get-PreviewMetrics $p
        }
    } finally {
        if (!$p.HasExited) {
            Start-Sleep -Milliseconds 800
            $p.Refresh()
            $null = $p.CloseMainWindow()
            if (!$p.WaitForExit(8000)) { $p.Kill(); throw '预览版退出超时' }
        }
        Start-Sleep -Seconds 2
    }
}
