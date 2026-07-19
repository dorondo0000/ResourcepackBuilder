$ErrorActionPreference = 'Stop'

$projectRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
$serverRoot = Split-Path -Parent $projectRoot
$sourceRoot = Join-Path $projectRoot 'src\main\java'
$resourcesRoot = Join-Path $projectRoot 'src\main\resources'
$classesRoot = Join-Path $projectRoot 'build\classes'
$pom = [xml](Get-Content -Raw -LiteralPath (Join-Path $projectRoot 'pom.xml'))
$projectVersion = $pom.project.version
$outputJar = Join-Path $projectRoot "build\ResourcepackBuilder-$projectVersion.jar"
$pluginJar = Join-Path $serverRoot 'plugins\ResourcepackBuilder.jar'

$javac = (Get-Command javac -ErrorAction Stop).Source
$jar = Join-Path (Split-Path -Parent $javac) 'jar.exe'
if (-not (Test-Path -LiteralPath $jar)) {
    $javacTarget = (Get-Item -LiteralPath $javac -Force).Target | Select-Object -First 1
    if ($javacTarget) {
        $jar = Join-Path (Split-Path -Parent $javacTarget) 'jar.exe'
    }
}
if (-not (Test-Path -LiteralPath $jar)) {
    $jar = Get-ChildItem -Path (Join-Path $env:ProgramFiles 'Java') -Filter 'jar.exe' -Recurse -ErrorAction SilentlyContinue |
        Select-Object -First 1 -ExpandProperty FullName
}
if (-not $jar -or -not (Test-Path -LiteralPath $jar)) {
    throw 'jar.exe was not found. Install a full JDK and try again.'
}
$dependencies = Get-ChildItem -Path (Join-Path $serverRoot 'libraries') -Filter '*.jar' -Recurse | ForEach-Object FullName
$classPath = $dependencies -join [IO.Path]::PathSeparator
$sources = Get-ChildItem -Path $sourceRoot -Filter '*.java' -Recurse | ForEach-Object FullName

if (Test-Path -LiteralPath $classesRoot) {
    Remove-Item -LiteralPath $classesRoot -Recurse -Force
}
New-Item -ItemType Directory -Force -Path $classesRoot | Out-Null

& $javac --release 21 -encoding UTF-8 -classpath $classPath -d $classesRoot $sources
if ($LASTEXITCODE -ne 0) { throw "javac failed with exit code $LASTEXITCODE" }

Copy-Item -Path (Join-Path $resourcesRoot '*') -Destination $classesRoot -Recurse -Force
New-Item -ItemType Directory -Force -Path (Split-Path -Parent $outputJar) | Out-Null
& $jar --create --file $outputJar -C $classesRoot .
if ($LASTEXITCODE -ne 0) { throw "jar failed with exit code $LASTEXITCODE" }
Copy-Item -LiteralPath $outputJar -Destination $pluginJar -Force

Write-Host "Built: $outputJar"
Write-Host "Installed: $pluginJar"
