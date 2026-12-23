param([string]$Archive)
$ErrorActionPreference = 'Stop'
if (!$Archive) {
    $archives = @(Get-ChildItem "$PSScriptRoot/../build/distributions/agm-*.zip")
    if ($archives.Count -ne 1) { throw 'Specify one distribution with -Archive' }
    $Archive = $archives[0].FullName
}
$Archive = (Resolve-Path $Archive).Path
$name = [IO.Path]::GetFileNameWithoutExtension($Archive)
$root = Join-Path ([IO.Path]::GetTempPath()) ("AGM test " + [guid]::NewGuid())
Expand-Archive -LiteralPath $Archive -DestinationPath $root
$homeDir = Join-Path $root $name
$files = Get-ChildItem $homeDir -Recurse -File
foreach ($file in $files) {
    $relative = $file.FullName.Substring($homeDir.Length + 1).Replace('\','/')
    if ($relative -notmatch '^(bin/agm(\.bat)?|lib/[^/]+\.jar|README\.md|INSTRUCTIONS\.md|examples/(optimize\.asm|include/copies\.inc))$') {
        throw "Unexpected distribution file $relative"
    }
}
if (!(Test-Path "$homeDir/lib/$name.jar")) { throw 'Version mismatch' }
$oldPath = $env:Path
$oldClasspath = $env:CLASSPATH
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin' } else { Split-Path (Get-Command java).Source }
$nasm = if ($env:NASM_EXE) { $env:NASM_EXE } else { (Get-Command nasm).Source }
Push-Location $homeDir
try {
    $env:Path = "$java;$(Split-Path $nasm);$env:SystemRoot\System32;$env:SystemRoot"
    $env:CLASSPATH = ''
    $source = 'examples/optimize.asm'
    $hash = (Get-FileHash $source).Hash
    $options = @($source, '-I', 'examples/include', '-D', 'FAST=1', '--output-mode', 'expanded', '--goal', 'size', '--strict')
    $preview = & ./bin/agm.bat @options --preview
    $preview
    if ($LASTEXITCODE -ne 0 -or !($preview -match 'PROVED') -or (Test-Path examples/optimize.optimized.asm)) {
        throw 'Preview failed or wrote an output'
    }
    & ./bin/agm.bat @options -o result.asm
    if ($LASTEXITCODE -ne 0 -or !(Test-Path result.asm) -or (Get-FileHash $source).Hash -ne $hash) {
        throw 'Save failed or input changed'
    }
    & $nasm -Werror -f win32 result.asm -o result.obj
    if ($LASTEXITCODE -ne 0 -or (Get-Item result.obj).Length -eq 0) { throw 'Assembly failed' }
    Write-Output "Distribution verified in $homeDir"
} finally {
    $env:Path = $oldPath
    $env:CLASSPATH = $oldClasspath
    Pop-Location
}
