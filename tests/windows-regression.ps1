# Run in Windows PowerShell with a built Hydra.exe. No VPN or firewall is modified.
param([string]$HydraExe = (Join-Path $PSScriptRoot '..\Hydra.exe'))
$ErrorActionPreference = 'Stop'
$stage = Join-Path ([IO.Path]::GetTempPath()) ('hydra-test-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $stage | Out-Null
$app = Join-Path $stage 'Hydra.exe'
Copy-Item -LiteralPath $HydraExe -Destination $app
$runner = Join-Path $stage 'WindowsRegression.exe'
$csc = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
& $csc /nologo /target:exe /optimize+ /codepage:65001 "/r:$app" /r:System.Windows.Forms.dll /r:System.Drawing.dll "/out:$runner" (Join-Path $PSScriptRoot 'WindowsRegression.cs')
if ($LASTEXITCODE) { throw 'Test build failed' }
& $runner
if ($LASTEXITCODE) { throw 'Windows regression failed' }

# Exercise the exact replacement script against an in-memory firewall store.
$assembly = [Reflection.Assembly]::LoadFrom($app)
$flags = [Reflection.BindingFlags]'Static,NonPublic'
$script = $assembly.GetType('Hydra.KillSwitch').GetField('ReplaceRules', $flags).GetRawConstantValue()
$apply = [scriptblock]::Create($script)
$events = [Collections.Generic.List[string]]::new()
$existing = @([pscustomobject]@{DisplayName='Hydra KillSwitch'; Name='legacy'},
              [pscustomobject]@{DisplayName='Unrelated'; Name='untouched'})
function Get-NetFirewallRule($PolicyStore) { $existing }
function New-NetFirewallRule($DisplayName,$PolicyStore,$Direction,$Action,[Alias('Profile')]$firewallProfile,$LocalAddress,$Program,$RemoteAddress) {
    if ($Action -ne 'Block' -or $Direction -ne 'Outbound' -or $LocalAddress.Count -ne 2) { throw 'Invalid firewall request' }
    if ($failSecond -and $RemoteAddress) { throw 'Simulated failure' }
    if ($Program) { $events.Add('add app') } elseif ($RemoteAddress) { $events.Add('add IPs') }
}
function Remove-NetFirewallRule($InputObject,[switch]$Confirm) { $events.Add('remove ' + $InputObject.Name) }
$rules = @(@{program='C:\Fixture App\app.exe'; local='a,b'}, @{remote=@('192.0.2.1'); local='c,d'})
$failSecond = $true
try { & $apply; throw 'Missing failure' } catch { if ($_.Exception.Message -ne 'Simulated failure') { throw } }
if (($events -join ',') -ne 'add app') { throw 'Removed protection after a failed replacement' }
$failSecond = $false
$events.Clear()
& $apply
if (($events -join ',') -ne 'add app,add IPs,remove legacy') { throw 'Unsafe rule installation order' }
Write-Output 'PASS firewall replacement order, legacy rules, partial failure and unrelated rules'
