param([string] $Jar = (Join-Path $PSScriptRoot '../target/registration-agent-1.0.0.jar'))
$ErrorActionPreference = 'Stop'
Push-Location (Join-Path $PSScriptRoot '..')
try {
    java -jar $Jar --reseed
    if ($LASTEXITCODE -ne 0) { throw "The reseed command exited with code $LASTEXITCODE." }
} finally {
    Pop-Location
}
