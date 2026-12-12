# Pont « musique du PC » de Minecraft Phone pour Windows (Windows PowerShell 5.1).
# Lit l'état des contrôles multimédias du système (SMTC : Spotify, navigateur, Deezer, VLC…)
# et l'écrit en JSON (une ligne par état). Commandes sur l'entrée standard : toggle, next, prev, seek <secondes>, quit.
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false
Add-Type -AssemblyName System.Runtime.WindowsRuntime
$out = [Console]::Out
function Emit([string]$line) { $out.WriteLine($line); $out.Flush() }
$asTask = [System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
    $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'
} | Select-Object -First 1
function Await($op, [Type]$type) {
    $task = $asTask.MakeGenericMethod($type).Invoke($null, @($op))
    if ($task.Wait(3000)) { return $task.Result }
    return $null
}
$null = [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager, Windows.Media.Control, ContentType = WindowsRuntime]
$null = [Windows.Storage.Streams.DataReader, Windows.Storage.Streams, ContentType = WindowsRuntime]
$MgrT = [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager]
$PropsT = [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionMediaProperties]
$mgr = Await ($MgrT::RequestAsync()) $MgrT
if ($null -eq $mgr) { Emit '{"error":"SMTC indisponible"}'; exit 1 }
Emit '{"ready":true}'

function Read-Cover($props) {
    try {
        if ($null -eq $props.Thumbnail) { return $null }
        $stream = Await ($props.Thumbnail.OpenReadAsync()) ([Windows.Storage.Streams.IRandomAccessStreamWithContentType])
        if ($null -eq $stream -or $stream.Size -eq 0 -or $stream.Size -gt 3000000) { return $null }
        $reader = New-Object Windows.Storage.Streams.DataReader ($stream.GetInputStreamAt(0))
        $n = Await ($reader.LoadAsync([uint32]$stream.Size)) ([uint32])
        $bytes = New-Object byte[] $n
        $reader.ReadBytes($bytes)
        $reader.Dispose(); $stream.Dispose()
        return [Convert]::ToBase64String($bytes)
    } catch { return $null }
}

# [Console]::In.ReadLineAsync() est bloquant sous PowerShell 5.1 : vrai lecteur asynchrone de l'entrée standard.
$in = New-Object System.IO.StreamReader ([Console]::OpenStandardInput()), (New-Object System.Text.UTF8Encoding $false)
$pending = $in.ReadLineAsync()
$lastKey = ''; $coverTries = 0; $lastCoverLen = -1
$nextPoll = [DateTime]::MinValue
while ($true) {
    if ($pending.IsCompleted) {
        $cmd = $pending.Result
        if ($null -ne $cmd) { $cmd = $cmd.Trim([char]0xFEFF, [char]32) }
        if ($null -eq $cmd -or $cmd -eq 'quit') { break }
        try {
            $s = $mgr.GetCurrentSession()
            if ($null -ne $s) {
                if ($cmd -eq 'toggle') { $null = Await ($s.TryTogglePlayPauseAsync()) ([bool]) }
                elseif ($cmd -eq 'next') { $null = Await ($s.TrySkipNextAsync()) ([bool]) }
                elseif ($cmd -eq 'prev') { $null = Await ($s.TrySkipPreviousAsync()) ([bool]) }
                elseif ($cmd -match '^seek (\d+)$') { $null = Await ($s.TryChangePlaybackPositionAsync([long]$matches[1] * 10000000)) ([bool]) }
            }
        } catch { }
        $pending = $in.ReadLineAsync()
        $nextPoll = [DateTime]::Now.AddMilliseconds(150)
    }
    if ([DateTime]::Now -ge $nextPoll) {
        $nextPoll = [DateTime]::Now.AddMilliseconds(700)
        try {
            $s = $mgr.GetCurrentSession()
            if ($null -eq $s) {
                Emit '{"none":true}'
                $lastKey = ''
            } else {
                $p = Await ($s.TryGetMediaPropertiesAsync()) $PropsT
                $pb = $s.GetPlaybackInfo()
                $tl = $s.GetTimelineProperties()
                $playing = ($pb.PlaybackStatus.ToString() -eq 'Playing')
                $pos = $tl.Position.TotalSeconds
                if ($playing -and $tl.LastUpdatedTime.Year -gt 2000) {
                    $lag = ([DateTimeOffset]::Now - $tl.LastUpdatedTime).TotalSeconds
                    if ($lag -gt 0 -and $lag -lt 36000) { $pos += $lag }
                }
                $dur = ($tl.EndTime - $tl.StartTime).TotalSeconds
                $title = ''; $artist = ''; $album = ''
                if ($null -ne $p) { $title = $p.Title; $artist = $p.Artist; $album = $p.AlbumTitle }
                $key = "$($s.SourceAppUserModelId)|$title|$artist"
                $o = [ordered]@{
                    app = $s.SourceAppUserModelId; title = $title; artist = $artist; album = $album
                    playing = $playing; pos = [math]::Round($pos, 2); dur = [math]::Round($dur, 2)
                    canNext = $pb.Controls.IsNextEnabled; canPrev = $pb.Controls.IsPreviousEnabled; canSeek = $pb.Controls.IsPlaybackPositionEnabled
                }
                if ($key -ne $lastKey) { $lastKey = $key; $coverTries = 6; $lastCoverLen = -1 }
                # La pochette arrive parfois après le titre (Spotify) : on réessaie quelques fois.
                if ($coverTries -gt 0 -and $null -ne $p) {
                    $coverTries--
                    $c = Read-Cover $p
                    if ($null -ne $c -and $c.Length -ne $lastCoverLen) { $o.cover = $c; $lastCoverLen = $c.Length }
                }
                Emit ($o | ConvertTo-Json -Compress)
            }
        } catch {
            Emit '{"none":true}'
        }
    }
    Start-Sleep -Milliseconds 40
}
