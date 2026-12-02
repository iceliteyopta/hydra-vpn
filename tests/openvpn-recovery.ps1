# Runs two loopback OpenVPN endpoints in user space. No system TUN is installed.
param([Parameter(Mandatory=$true)][string]$SingBox,
      [string]$HydraExe)
$ErrorActionPreference = 'Stop'
if (!$HydraExe) { $HydraExe = Join-Path $PSScriptRoot '..\Hydra.exe' }
$core = (Resolve-Path $SingBox).Path
$assembly = [Reflection.Assembly]::LoadFrom((Resolve-Path $HydraExe).Path)
$stage = Join-Path ([IO.Path]::GetTempPath()) ('hydra-ovpn-' + [guid]::NewGuid().ToString('N'))
[IO.Directory]::CreateDirectory($stage) | Out-Null
$testDll = Join-Path $stage 'OpenVpnWatch.dll'
$csc = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
& $csc /nologo /target:library /codepage:65001 "/r:$($assembly.Location)" "/out:$testDll" (Join-Path $PSScriptRoot 'OpenVpnWatch.cs')
if ($LASTEXITCODE) {throw 'OpenVPN watch test build failed'}
[Reflection.Assembly]::LoadFrom($testDll) | Out-Null
$env:HYDRA_DATA = $stage
$text = New-Object Text.UTF8Encoding($false)
$flags = [Reflection.BindingFlags]'NonPublic,Instance'
$tag = 'Office test'
$ready = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,0)
$ready.Start()
$servicePort = $ready.LocalEndpoint.Port
$reserve = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,0)
$reserve.Start()
$vpnPort = $reserve.LocalEndpoint.Port
$reserve.Stop()

function Start-Core($name,$config) {
    $file = Join-Path $stage ($name + '.json')
    [IO.File]::WriteAllText($file,($config | ConvertTo-Json -Depth 20),$text)
    $proc = Start-Process -FilePath $core -ArgumentList @('run','-c',('"' + $file + '"'),'--disable-color') -WorkingDirectory $stage -WindowStyle Hidden -PassThru -RedirectStandardError (Join-Path $stage ($name + '.log'))
    Start-Sleep -Milliseconds 400
    if ($proc.HasExited) { throw (Get-Content -Raw (Join-Path $stage ($name + '.log'))) }
    return $proc
}

$result = New-Object Hydra.BuildResult
$probes = $result.GetType().GetField('OpenVpnProbes',$flags).GetValue($result)
$probeType = $assembly.GetType('Hydra.OpenVpnProbe')
$tags = [Collections.Generic.List[string]]::new()
$tags.Add($tag)
$inbounds = [Collections.Generic.List[object]]::new()
$rules = [Collections.Generic.List[object]]::new()
$probeType.GetMethod('Configure',[Reflection.BindingFlags]'Static,NonPublic').Invoke($null,@($tags,$probes,$inbounds,$rules,0))
$probe = $probes[$tag]
$meta = [Collections.Generic.Dictionary[string,object]]::new()
$meta['network'] = 'tcp'
$meta['type'] = 'tun/tun-in'
$meta['destinationPort'] = [string]$servicePort
$meta['destinationIP'] = '10.92.0.1'
$check = $probeType.GetMethod('Check',$flags)
$active = [Func[bool]]{return $true}
$key = New-Object byte[] 256
$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
$rng.GetBytes($key)
$rng.Dispose()
$hex = [BitConverter]::ToString($key).Replace('-','').ToLowerInvariant()
$pem = @('-----BEGIN OpenVPN Static key V1-----') + @([regex]::Matches($hex,'.{32}') | ForEach-Object Value) + @('-----END OpenVPN Static key V1-----')
$keyPath = Join-Path $stage 'test.key'
[IO.File]::WriteAllLines($keyPath,$pem,$text)
$common = @{mode='static_key'; network='tcp'; topology='p2p'; static_key_path=$keyPath; cipher='AES-256-CBC'; auth='SHA256'; mss_fix_disabled=$true}
$server = $common + @{type='openvpn-server'; tag='server'; listen='127.0.0.1'; listen_port=$vpnPort; address=@('10.92.0.1/30'); peer_address='10.92.0.2'; key_direction='server'; max_clients=1}
$client = $common + @{type='openvpn-client'; tag=$tag; server='127.0.0.1'; server_port=$vpnPort; address=@('10.92.0.2/30'); peer_address='10.92.0.1'; key_direction='client'; ping_restart_disabled=$true}
try {
    if ($null -ne $check.Invoke($probe,@($active))) {throw 'No known service must be inconclusive'}
    $serverProc = Start-Core 'server' @{endpoints=@($server);outbounds=@(@{type='direct';tag='direct'})}
    $clientProc = Start-Core 'client' @{endpoints=@($client);inbounds=$inbounds;route=@{rules=$rules;final='block'};outbounds=@(@{type='block';tag='block'})}
    $probeType.GetMethod('Observe',$flags).Invoke($probe,@($meta,[DateTime]::UtcNow))
    if ($check.Invoke($probe,@($active)) -ne $true) {throw 'Fresh handshake through native endpoint failed'}
    if (!$ready.Pending()) { Start-Sleep -Milliseconds 300 }
    if (!$ready.Pending()) {throw 'No connection reached service across OpenVPN'}
    $ready.AcceptTcpClient().Close()
    [OpenVpnWatch]::Check($result,$false,$false)
    if (!$ready.Pending()) { Start-Sleep -Milliseconds 300 }
    if (!$ready.Pending()) {throw 'The recovery decision did not open a new connection'}
    $ready.AcceptTcpClient().Close()
    $serverProc.Kill()
    $serverProc.WaitForExit()
    if ($check.Invoke($probe,@($active)) -ne $false) {throw 'Dead OpenVPN server did not produce confirmed failure'}
    if ($ready.Pending()) {throw 'Probe bypassed dead OpenVPN endpoint'}
    [OpenVpnWatch]::Check($result,$true,$true)
    [OpenVpnWatch]::Check($result,$true,$false)
    $clientProc.Kill()
    $clientProc.WaitForExit()
    if ($null -ne $check.Invoke($probe,@($active))) {throw 'Unavailable local probe must be inconclusive'}
    'PASS live OpenVPN handshake, outage, isolated recovery, single-tunnel restart, stale errors and stale callbacks'
} finally {
    foreach ($child in @($clientProc,$serverProc)) {
        if ($child) {if (!$child.HasExited) {$child.Kill(); $child.WaitForExit()}; $child.Dispose()}
    }
    $ready.Stop()
    Remove-Item -LiteralPath $keyPath
}
