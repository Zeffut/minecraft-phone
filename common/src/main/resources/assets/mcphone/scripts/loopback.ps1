# MC Phone : capture du son du PC pour l'écoute de groupe (WASAPI).
# Arguments : pid du jeu, puis l'appli qui joue la musique (identifiant SMTC, ex. Spotify.exe ou SpotifyAB...!Spotify).
# Sortie standard binaire : "MCPL" + mode (2 = seulement l'appli de musique, 1 = son des applis sans le jeu,
# 0 = tout le son du PC) puis du PCM brut 48 kHz, 16 bits, stéréo, little-endian.
# Par défaut on ne capte QUE l'appli de musique : ni Discord, ni le jeu, ni les notifications.
# S'arrête quand le jeu se ferme ou que la sortie est fermée.
param([int]$GamePid = 0, [string]$App = "")
$ErrorActionPreference = 'Stop'

Add-Type -TypeDefinition @'
using System;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Threading;

namespace McPhone {
  [StructLayout(LayoutKind.Sequential, Pack = 2)]
  public struct WaveFormatEx { public ushort tag, channels; public uint rate, bytesPerSec; public ushort blockAlign, bits, cbSize; }

  [StructLayout(LayoutKind.Sequential)]
  public struct PropVariantBlob { public ushort vt, r1, r2, r3; public uint size; public IntPtr data; }

  [StructLayout(LayoutKind.Sequential)]
  public struct ActivationParams { public int type; public uint targetPid; public int mode; }

  [ComImport, Guid("1CB9AD4C-DBFA-4c32-B178-C2F568A703B2"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  public interface IAudioClient {
    [PreserveSig] int Initialize(int shareMode, uint flags, long bufferDuration, long periodicity, IntPtr format, IntPtr session);
    [PreserveSig] int GetBufferSize(out uint frames);
    [PreserveSig] int GetStreamLatency(out long latency);
    [PreserveSig] int GetCurrentPadding(out uint padding);
    [PreserveSig] int IsFormatSupported(int shareMode, IntPtr format, out IntPtr closest);
    [PreserveSig] int GetMixFormat(out IntPtr format);
    [PreserveSig] int GetDevicePeriod(out long def, out long min);
    [PreserveSig] int Start();
    [PreserveSig] int Stop();
    [PreserveSig] int Reset();
    [PreserveSig] int SetEventHandle(IntPtr handle);
    [PreserveSig] int GetService(ref Guid iid, [MarshalAs(UnmanagedType.IUnknown)] out object service);
  }

  [ComImport, Guid("C8ADBD64-E71E-48a0-A4DE-185C395CD317"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  public interface IAudioCaptureClient {
    [PreserveSig] int GetBuffer(out IntPtr data, out uint frames, out uint flags, out ulong devicePos, out ulong qpcPos);
    [PreserveSig] int ReleaseBuffer(uint frames);
    [PreserveSig] int GetNextPacketSize(out uint frames);
  }

  [ComImport, Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  public interface IMMDeviceEnumerator {
    [PreserveSig] int EnumAudioEndpoints(int flow, int mask, out IntPtr devices);
    [PreserveSig] int GetDefaultAudioEndpoint(int flow, int role, out IMMDevice device);
  }

  [ComImport, Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  public interface IMMDevice {
    [PreserveSig] int Activate(ref Guid iid, int clsCtx, IntPtr activationParams, [MarshalAs(UnmanagedType.IUnknown)] out object iface);
  }

  [ComImport, Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")]
  public class MMDeviceEnumerator { }

  [ComImport, Guid("72A22D78-CDE4-431D-B8CC-843A71199B6D"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  public interface IActivateAudioInterfaceAsyncOperation {
    void GetActivateResult(out int hr, [MarshalAs(UnmanagedType.IUnknown)] out object iface);
  }

  [ComImport, Guid("41D949AB-9862-444A-80F6-C261334DA5EB"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  public interface IActivateAudioInterfaceCompletionHandler {
    void ActivateCompleted(IActivateAudioInterfaceAsyncOperation op);
  }

  [ComImport, Guid("94ea2b94-e9cc-49e0-c0ff-ee64ca8f5b90"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  public interface IAgileObject { }

  public class Completion : IActivateAudioInterfaceCompletionHandler, IAgileObject {
    public readonly ManualResetEvent Done = new ManualResetEvent(false);
    public int Hr = -1;
    public object Iface;
    public void ActivateCompleted(IActivateAudioInterfaceAsyncOperation op) {
      try { op.GetActivateResult(out Hr, out Iface); } catch (Exception) { Hr = -1; }
      Done.Set();
    }
  }

  public static class Loopback {
    [DllImport("Mmdevapi.dll", ExactSpelling = true, PreserveSig = true)]
    static extern int ActivateAudioInterfaceAsync([MarshalAs(UnmanagedType.LPWStr)] string path,
        [In, MarshalAs(UnmanagedType.LPStruct)] Guid iid, IntPtr activationParams,
        IActivateAudioInterfaceCompletionHandler handler, out IActivateAudioInterfaceAsyncOperation op);
    [DllImport("kernel32.dll")] static extern IntPtr CreateEvent(IntPtr attrs, bool manual, bool initial, string name);
    [DllImport("kernel32.dll")] static extern uint WaitForSingleObject(IntPtr handle, uint ms);

    const uint LOOPBACK = 0x00020000, EVENTCALLBACK = 0x00040000, AUTOCONVERTPCM = 0x80000000, SRC_DEFAULT_QUALITY = 0x08000000;
    const int RATE = 48000, BLOCK = 4;
    static Guid IID_IAudioClient = new Guid("1CB9AD4C-DBFA-4c32-B178-C2F568A703B2");
    static Guid IID_IAudioCaptureClient = new Guid("C8ADBD64-E71E-48a0-A4DE-185C395CD317");

    static IntPtr Format() {
      WaveFormatEx f = new WaveFormatEx();
      f.tag = 1; f.channels = 2; f.rate = RATE; f.bits = 16; f.blockAlign = BLOCK; f.bytesPerSec = RATE * BLOCK; f.cbSize = 0;
      IntPtr p = Marshal.AllocHGlobal(Marshal.SizeOf(typeof(WaveFormatEx)));
      Marshal.StructureToPtr(f, p, false);
      return p;
    }

    // Son de toutes les applis sauf l'arborescence du jeu (Windows 10 2004+ / 11).
    // include = true : seulement ce processus et ses enfants ; false : tout sauf eux.
    static IAudioClient ProcessLoopback(int pid, bool include, IntPtr evt) {
      if (pid <= 0) return null;
      ActivationParams ap = new ActivationParams();
      ap.type = 1; ap.targetPid = (uint) pid; ap.mode = include ? 0 : 1;
      IntPtr apPtr = Marshal.AllocHGlobal(Marshal.SizeOf(typeof(ActivationParams)));
      Marshal.StructureToPtr(ap, apPtr, false);
      PropVariantBlob pv = new PropVariantBlob();
      pv.vt = 65; pv.size = (uint) Marshal.SizeOf(typeof(ActivationParams)); pv.data = apPtr;
      IntPtr pvPtr = Marshal.AllocHGlobal(Marshal.SizeOf(typeof(PropVariantBlob)));
      Marshal.StructureToPtr(pv, pvPtr, false);
      Completion c = new Completion();
      IActivateAudioInterfaceAsyncOperation op;
      int hr = ActivateAudioInterfaceAsync("VAD\\Process_Loopback", IID_IAudioClient, pvPtr, c, out op);
      if (hr != 0) { Console.Error.WriteLine("process loopback: activation 0x" + hr.ToString("X8")); return null; }
      if (!c.Done.WaitOne(5000) || c.Hr != 0 || c.Iface == null) {
        Console.Error.WriteLine("process loopback: resultat 0x" + c.Hr.ToString("X8"));
        return null;
      }
      IAudioClient ac = (IAudioClient) c.Iface;
      hr = ac.Initialize(0, LOOPBACK | EVENTCALLBACK, 2000000, 0, Format(), IntPtr.Zero);
      if (hr != 0) { Console.Error.WriteLine("process loopback: Initialize 0x" + hr.ToString("X8")); return null; }
      hr = ac.SetEventHandle(evt);
      if (hr != 0) { Console.Error.WriteLine("process loopback: SetEventHandle 0x" + hr.ToString("X8")); return null; }
      return ac;
    }

    // Repli : tout le son de la sortie par défaut (le son du jeu compris).
    static IAudioClient SystemLoopback(IntPtr evt) {
      IMMDeviceEnumerator en = (IMMDeviceEnumerator) new MMDeviceEnumerator();
      IMMDevice dev;
      int hr = en.GetDefaultAudioEndpoint(0, 0, out dev);
      if (hr != 0) throw new Exception("pas de sortie audio (0x" + hr.ToString("X8") + ")");
      object o;
      Guid iid = IID_IAudioClient;
      hr = dev.Activate(ref iid, 23, IntPtr.Zero, out o);
      if (hr != 0) throw new Exception("Activate 0x" + hr.ToString("X8"));
      IAudioClient ac = (IAudioClient) o;
      hr = ac.Initialize(0, LOOPBACK | EVENTCALLBACK | AUTOCONVERTPCM | SRC_DEFAULT_QUALITY, 2000000, 0, Format(), IntPtr.Zero);
      if (hr != 0) throw new Exception("Initialize 0x" + hr.ToString("X8"));
      ac.SetEventHandle(evt);
      return ac;
    }

    sealed class Source {
      public IAudioClient Client;
      public IAudioCaptureClient Capture;
      public IntPtr Event;
      public short[] Buf = new short[RATE * 2 * 2]; // 2 s de file
      public int Head, Count;
      public void Push(IntPtr data, int frames, bool silent) {
        int n = frames * 2;
        short[] tmp = new short[n];
        if (!silent) Marshal.Copy(data, tmp, 0, n);
        for (int i = 0; i < n; i++) {
          if (Count == Buf.Length) { Head = (Head + 1) % Buf.Length; Count--; }
          Buf[(Head + Count) % Buf.Length] = tmp[i];
          Count++;
        }
        // Trop de retard (> 300 ms) : on rattrape.
        while (Count > RATE * 2 * 3 / 10) { Head = (Head + 2) % Buf.Length; Count -= 2; }
      }
      public int Pop() { if (Count == 0) return 0; int v = Buf[Head]; Head = (Head + 1) % Buf.Length; Count--; return v; }
    }

    static Source Open(IAudioClient ac, IntPtr evt) {
      object svc;
      Guid iid = IID_IAudioCaptureClient;
      int hr = ac.GetService(ref iid, out svc);
      if (hr != 0) throw new Exception("GetService 0x" + hr.ToString("X8"));
      Source s = new Source();
      s.Client = ac; s.Capture = (IAudioCaptureClient) svc; s.Event = evt;
      hr = ac.Start();
      if (hr != 0) throw new Exception("Start 0x" + hr.ToString("X8"));
      return s;
    }

    public static void Run(int gamePid, int[] appPids) {
      System.Collections.Generic.List<Source> sources = new System.Collections.Generic.List<Source>();
      int mode = 2;
      foreach (int ap in appPids) {
        try {
          IntPtr evt = CreateEvent(IntPtr.Zero, false, false, null);
          IAudioClient c = ProcessLoopback(ap, true, evt);
          if (c != null) sources.Add(Open(c, evt));
        } catch (Exception e) { Console.Error.WriteLine("appli " + ap + " : " + e.Message); }
      }
      if (sources.Count == 0) {
        IntPtr evt = CreateEvent(IntPtr.Zero, false, false, null);
        mode = 1;
        IAudioClient c = null;
        try { c = ProcessLoopback(gamePid, false, evt); } catch (Exception e) { Console.Error.WriteLine("process loopback: " + e.Message); }
        if (c == null) { mode = 0; c = SystemLoopback(evt); }
        sources.Add(Open(c, evt));
      }
      Console.Error.WriteLine("capture : mode " + mode + ", " + sources.Count + " source(s)");
      Stream o = Console.OpenStandardOutput();
      o.Write(new byte[] { (byte) 'M', (byte) 'C', (byte) 'P', (byte) 'L', (byte) mode }, 0, 5);
      o.Flush();
      Process game = null;
      try { if (gamePid > 0) game = Process.GetProcessById(gamePid); } catch (Exception) { }
      byte[] outBuf = new byte[RATE * BLOCK];
      Stopwatch clock = Stopwatch.StartNew();
      long written = 0;
      long lastCheck = 0;
      // Petit retard de départ pour laisser les sources se remplir avant de mélanger.
      long delay = RATE / 20;
      while (true) {
        WaitForSingleObject(sources[0].Event, 10);
        foreach (Source s in sources) {
          uint frames;
          while (s.Capture.GetNextPacketSize(out frames) == 0 && frames > 0) {
            IntPtr data; uint flags; ulong dp, qp;
            if (s.Capture.GetBuffer(out data, out frames, out flags, out dp, out qp) != 0) break;
            s.Push(data, (int) frames, (flags & 2) != 0);
            s.Capture.ReleaseBuffer(frames);
          }
        }
        // Sortie cadencée sur l'horloge : mélange des sources (silence si rien ne joue).
        long expected = clock.ElapsedMilliseconds * RATE / 1000 - delay;
        long todo = expected - written;
        if (todo > RATE) todo = RATE;
        if (todo > 0) {
          int n = 0;
          for (long f = 0; f < todo; f++) {
            for (int ch = 0; ch < 2; ch++) {
              int v = 0;
              foreach (Source s in sources) v += s.Pop();
              if (v > 32767) v = 32767; else if (v < -32768) v = -32768;
              outBuf[n++] = (byte) v; outBuf[n++] = (byte) (v >> 8);
            }
          }
          o.Write(outBuf, 0, n);
          o.Flush();
          written += todo;
        }
        long now = clock.ElapsedMilliseconds;
        if (now - lastCheck > 1000) {
          lastCheck = now;
          if (game != null && game.HasExited) break;
        }
      }
      foreach (Source s in sources) s.Client.Stop();
    }
  }
}
'@

# Processus de l'appli qui joue la musique (racines seulement : leurs enfants, comme les onglets d'un
# navigateur, sont inclus d'office). Jamais Discord, ni le jeu.
function Find-AppPids([string]$id) {
  $names = @()
  $l = $id.ToLowerInvariant()
  $known = @{ 'spotify'='spotify'; 'chrome'='chrome'; 'msedge'='msedge'; 'edge'='msedge'; 'firefox'='firefox'; 'opera'='opera';
              'brave'='brave'; 'vivaldi'='vivaldi'; 'deezer'='deezer'; 'vlc'='vlc'; 'zunemusic'='microsoft.media.player';
              'applemusic'='applemusic'; 'itunes'='itunes'; 'tidal'='tidal'; 'foobar2000'='foobar2000'; 'aimp'='aimp';
              'musicbee'='musicbee'; 'amazon'='amazon music'; 'youtube'='youtube music desktop app'; 'soundcloud'='soundcloud' }
  foreach ($k in $known.Keys) { if ($l.Contains($k)) { $names += $known[$k] } }
  if ($l.EndsWith('.exe')) { $names += [IO.Path]::GetFileNameWithoutExtension($l) }
  if ($l.Contains('!')) { $names += $l.Substring($l.LastIndexOf('!') + 1) }
  if ($names.Count -eq 0) {
    # Identifiant illisible (appli web, navigateur) : tous les lecteurs et navigateurs ouverts.
    $names = @($known.Values)
  }
  $names = $names | ForEach-Object { $_.ToLowerInvariant() } | Where-Object { $_ -and $_ -notmatch 'discord' } | Select-Object -Unique
  $procs = Get-CimInstance Win32_Process -Property ProcessId, ParentProcessId, Name
  $byPid = @{}
  foreach ($p in $procs) { $byPid[[int]$p.ProcessId] = $p }
  $out = @()
  foreach ($p in $procs) {
    $n = [IO.Path]::GetFileNameWithoutExtension([string]$p.Name).ToLowerInvariant()
    if ($names -notcontains $n -or [int]$p.ProcessId -eq $GamePid) { continue }
    $parent = $byPid[[int]$p.ParentProcessId]
    if ($parent -and [IO.Path]::GetFileNameWithoutExtension([string]$parent.Name).ToLowerInvariant() -eq $n) { continue }
    $out += [int]$p.ProcessId
  }
  return ,$out
}

try {
  $pids = @()
  if ($App) { try { $pids = Find-AppPids $App } catch { [Console]::Error.WriteLine("recherche de l'appli : " + $_.Exception.Message) } }
  [Console]::Error.WriteLine("appli '" + $App + "' : " + ($pids -join ','))
  [McPhone.Loopback]::Run($GamePid, [int[]]$pids)
} catch {
  [Console]::Error.WriteLine("capture impossible : " + $_.Exception.Message)
  exit 1
}
