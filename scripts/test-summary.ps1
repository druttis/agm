param([string[]]$Suites = @('test', 'nativeTest'))
$ErrorActionPreference = 'Stop'
$lines = @('| Suite | Executed | Passed | Skipped | Failed |', '|---|---:|---:|---:|---:|')
$missing = $false
foreach ($suite in $Suites) {
    $reports = @(Get-ChildItem "$PSScriptRoot/../build/test-results/$suite/TEST-*.xml" -ErrorAction SilentlyContinue)
    if (!$reports.Count) {
        $lines += "| $suite | missing | | | |"
        $missing = $true
        continue
    }
    $total = $skipped = $failed = 0
    foreach ($report in $reports) {
        $result = ([xml](Get-Content $report.FullName -Raw -Encoding utf8)).testsuite
        $total += [int]$result.tests
        $skipped += [int]$result.skipped
        $failed += [int]$result.failures + [int]$result.errors
    }
    $ran = $total - $skipped
    $lines += "| $suite | $ran | $($ran - $failed) | $skipped | $failed |"
}
$lines
if ($env:GITHUB_STEP_SUMMARY) { $lines | Add-Content $env:GITHUB_STEP_SUMMARY -Encoding utf8 }
if ($missing) { throw 'Missing JUnit reports' }
