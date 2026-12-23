$ErrorActionPreference = 'Stop'
$dir = Join-Path $PSScriptRoot '../build/benchmark'
$nasm = if ($env:NASM_EXE) { $env:NASM_EXE } else { (Get-Command nasm).Source }
& $nasm -v
$rows = foreach ($count in 16, 1024) {
    $samples = foreach ($i in 0..5) {
        $info = [Diagnostics.ProcessStartInfo]::new($nasm, "-Werror -f win32 $count.asm -o $count.obj")
        $info.WorkingDirectory = (Resolve-Path $dir).Path
        $info.UseShellExecute = $false
        $info.CreateNoWindow = $true
        $info.EnvironmentVariables.Remove('NASMENV')
        $timer = [Diagnostics.Stopwatch]::StartNew()
        $process = [Diagnostics.Process]::Start($info)
        try {
            $peak = 0L
            while (!$process.HasExited) {
                $process.Refresh()
                try { $peak = [Math]::Max($peak, $process.PeakWorkingSet64) }
                catch { if (!$process.HasExited) { throw } }
            }
            $timer.Stop()
            if ($process.ExitCode -ne 0) { throw "NASM failed for $count instructions" }
            if ($i -gt 0) {
                [pscustomobject]@{ ms = $timer.Elapsed.TotalMilliseconds; bytes = $peak }
            }
        } finally { $process.Dispose() }
    }
    $memory = ($samples.bytes | Sort-Object)[2]
    if (!$memory) { throw 'NASM exited too quickly to sample memory' }
    [pscustomobject]@{
        instructions = $count
        median_ms = [Math]::Round(($samples.ms | Sort-Object)[2], 3)
        median_sampled_peak_bytes = $memory
    }
}
$rows | Export-Csv (Join-Path $dir 'nasm.csv') -NoTypeInformation
$rows
