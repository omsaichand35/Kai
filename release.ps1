param([Parameter(Mandatory)][ValidatePattern('^\d+\.\d+\.\d+$')][string]$Version)
$ErrorActionPreference='Stop'
Set-Location $PSScriptRoot
$dir="build/releases/$Version"
if (Test-Path "$dir/companion-nim.jar") { throw "Version $Version already archived" }
$f='resources/fabric.mod.json'
$meta=Get-Content $f -Raw | ConvertFrom-Json
$meta.version=$Version
$meta | ConvertTo-Json -Depth 10 | Set-Content $f -Encoding utf8
$f='src/Kai.java'
(Get-Content $f -Raw).TrimEnd() -replace 'v\d+\.\d+\.\d+ auto=',"v$Version auto=" | Set-Content $f -Encoding utf8
./build.ps1
New-Item -ItemType Directory -Force $dir | Out-Null
Copy-Item build/companion-nim.jar "$dir/companion-nim.jar"
Compress-Archive -Path src,tests,resources,build.ps1,release.ps1,test-world.ps1 -DestinationPath "$dir/source.zip"
Get-FileHash "$dir/companion-nim.jar" | Format-List Hash
