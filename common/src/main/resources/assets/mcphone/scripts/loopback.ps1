# MC Phone : capture du son du PC pour l'écoute de groupe (WASAPI).
# Arguments : pid du jeu, puis l'appli qui joue la musique (identifiant SMTC, ex. Spotify.exe ou SpotifyAB...!Spotify).
# Sortie standard binaire : "MCPL" + mode puis du PCM brut 48 kHz, 16 bits, stéréo, little-endian.
#   2 = seulement l'appli de musique, 3 = toutes les applis sauf le jeu et Discord,
#   1 = tout sauf le jeu (vieux Windows), 0 = tout le son du PC (vieux Windows).
# On capte chaque session audio de Windows une par une (process loopback « INCLUDE ») : celles de
# Discord (et clients alternatifs) et du jeu ne sont JAMAIS prises, quel que soit l'identifiant de l'appli.
# La liste est revue toutes les 2 s : une appli qui se met à jouer est ajoutée en route.
# S'arrête quand le jeu se ferme ou que la sortie est fermée.
param([int]$GamePid = 0, [string]$App = "")
$ErrorActionPreference = 'Stop'
if ($App -eq '-') { $App = '' }  # « pas d'appli connue » (un argument vide peut se perdre en route)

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
    [PreserveSig] int EnumAudioEndpoints(int flow, int mask, out IMMDeviceCollection devices);
    [PreserveSig] int GetDefaultAudioEndpoint(int flow, int role, out IMMDevice device);
  }

  [ComImport, Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  public interface IMMDevice {
    [PreserveSig] int Activate(ref Guid iid, int clsCtx, IntPtr activationParams, [MarshalAs(UnmanagedType.IUnknown)] out object iface);
  }

  [ComImport, Guid("0BD7A1BE-7A1A-44DB-8397-CC5392387B5E"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  public interface IMMDeviceCollection {
    [PreserveSig] int GetCount(out uint count);
    [PreserveSig] int Item(uint index, out IMMDevice device);
  }

  [ComImport, Guid("77AA99A0-1BD6-484F-8BC7-2C654C9A9B6F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  public interface IAudioSessionManager2 {
    [PreserveSig] int GetAudioSessionControl(IntPtr guid, uint flags, out IntPtr control);
    [PreserveSig] int GetSimpleAudioVolume(IntPtr guid, uint flags, out IntPtr volume);
    [PreserveSig] int GetSessionEnumerator(out IAudioSessionEnumerator sessions);
  }

  [ComImport, Guid("E2F5BB11-0570-40CA-ACDD-3AA01277DEE8"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  public interface IAudioSessionEnumerator {
    [PreserveSig] int GetCount(out int count);
    [PreserveSig] int GetSession(int index, [MarshalAs(UnmanagedType.IUnknown)] out object session);
  }

  [ComImport, Guid("bfb7ff88-7239-4fc9-8fa2-07c950be9c6d"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  public interface IAudioSessionControl2 {
    [PreserveSig] int GetState(out int state);
    [PreserveSig] int GetDisplayName(out IntPtr name);
    [PreserveSig] int SetDisplayName(IntPtr name, IntPtr ctx);
    [PreserveSig] int GetIconPath(out IntPtr path);
    [PreserveSig] int SetIconPath(IntPtr path, IntPtr ctx);
    [PreserveSig] int GetGroupingParam(out Guid param);
    [PreserveSig] int SetGroupingParam(IntPtr param, IntPtr ctx);
    [PreserveSig] int RegisterAudioSessionNotification(IntPtr client);
    [PreserveSig] int UnregisterAudioSessionNotification(IntPtr client);
    [PreserveSig] int GetSessionIdentifier(out IntPtr id);
    [PreserveSig] int GetSessionInstanceIdentifier(out IntPtr id);
    [PreserveSig] int GetProcessId(out uint pid);
    [PreserveSig] int IsSystemSoundsSession();
    [PreserveSig] int SetDuckingPreference(bool optOut);
  }

  [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
  public struct ProcessEntry {
    public uint size, usage, pid; public IntPtr heap; public uint module, threads, parent; public int priority; public uint flags;
    [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 260)] public string exe;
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
    [DllImport("kernel32.dll")] static extern bool CloseHandle(IntPtr handle);
    [DllImport("kernel32.dll")] static extern IntPtr CreateToolhelp32Snapshot(uint flags, uint pid);
    [DllImport("kernel32.dll", EntryPoint = "Process32FirstW", CharSet = CharSet.Unicode)] static extern bool Process32First(IntPtr snap, ref ProcessEntry e);
    [DllImport("kernel32.dll", EntryPoint = "Process32NextW", CharSet = CharSet.Unicode)] static extern bool Process32Next(IntPtr snap, ref ProcessEntry e);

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

    // ----- Processus : nom + parent (instantané ToolHelp) -----
    public sealed class Proc { public int Parent; public string Name; }

    static System.Collections.Generic.Dictionary<int, Proc> Processes() {
      System.Collections.Generic.Dictionary<int, Proc> m = new System.Collections.Generic.Dictionary<int, Proc>();
      IntPtr snap = CreateToolhelp32Snapshot(2, 0);
      if (snap == IntPtr.Zero || snap == new IntPtr(-1)) return m;
      try {
        ProcessEntry e = new ProcessEntry();
        e.size = (uint) Marshal.SizeOf(typeof(ProcessEntry));
        bool ok = Process32First(snap, ref e);
        while (ok) {
          Proc p = new Proc();
          p.Parent = (int) e.parent;
          string n = e.exe == null ? "" : e.exe.ToLowerInvariant();
          if (n.EndsWith(".exe")) n = n.Substring(0, n.Length - 4);
          p.Name = n;
          m[(int) e.pid] = p;
          ok = Process32Next(snap, ref e);
        }
      } finally { CloseHandle(snap); }
      return m;
    }

    /** Discord et ses clients alternatifs : jamais captés. */
    public static bool IsVoiceChat(string name) {
      if (name == null) return false;
      return name.Contains("discord") || name.Contains("vesktop") || name.Contains("legcord") || name.Contains("armcord")
          || name.Contains("webcord") || name.Contains("equibop");
    }

    // Remonte les parents (avec garde-fou : les pid sont réutilisés par Windows).
    static bool Descends(System.Collections.Generic.Dictionary<int, Proc> procs, int pid, int ancestor) {
      if (ancestor <= 0) return false;
      int cur = pid;
      for (int depth = 0; depth < 64 && cur > 0; depth++) {
        if (cur == ancestor) return true;
        Proc p;
        if (!procs.TryGetValue(cur, out p) || p.Parent == cur) return false;
        cur = p.Parent;
      }
      return false;
    }

    static bool MatchesApp(System.Collections.Generic.Dictionary<int, Proc> procs, int pid, string[] names) {
      int cur = pid;
      for (int depth = 0; depth < 64 && cur > 0; depth++) {
        Proc p;
        if (!procs.TryGetValue(cur, out p)) return false;
        if (IsVoiceChat(p.Name)) return false;
        foreach (string n in names) if (n.Length > 0 && p.Name == n) return true;
        if (p.Parent == cur) return false;
        cur = p.Parent;
      }
      return false;
    }

    // ----- Sessions audio de Windows (toutes les sorties actives) -----
    static System.Collections.Generic.List<int> SessionPids() {
      System.Collections.Generic.List<int> pids = new System.Collections.Generic.List<int>();
      IMMDeviceEnumerator en = (IMMDeviceEnumerator) new MMDeviceEnumerator();
      IMMDeviceCollection devs;
      if (en.EnumAudioEndpoints(0, 1, out devs) != 0 || devs == null) return pids;
      uint count;
      devs.GetCount(out count);
      Guid iid = new Guid("77AA99A0-1BD6-484F-8BC7-2C654C9A9B6F");
      for (uint i = 0; i < count; i++) {
        try {
          IMMDevice dev;
          if (devs.Item(i, out dev) != 0 || dev == null) continue;
          object o;
          if (dev.Activate(ref iid, 23, IntPtr.Zero, out o) != 0 || o == null) continue;
          IAudioSessionEnumerator se;
          if (((IAudioSessionManager2) o).GetSessionEnumerator(out se) != 0 || se == null) continue;
          int n;
          se.GetCount(out n);
          for (int k = 0; k < n; k++) {
            try {
              object so;
              if (se.GetSession(k, out so) != 0 || so == null) continue;
              IAudioSessionControl2 sc = (IAudioSessionControl2) so;
              if (sc.IsSystemSoundsSession() == 0) continue;
              uint pid;
              if (sc.GetProcessId(out pid) != 0 || pid == 0) continue;
              if (!pids.Contains((int) pid)) pids.Add((int) pid);
            } catch (Exception) { }
          }
        } catch (Exception) { }
      }
      return pids;
    }

    /** Les processus à capter : ceux de l'appli de musique s'ils jouent, sinon tous sauf le jeu et Discord. */
    static System.Collections.Generic.List<int> Wanted(int gamePid, string[] appNames, out bool onlyApp, out string why) {
      return Pick(Processes(), SessionPids(), gamePid, appNames, out onlyApp, out why);
    }

    public static System.Collections.Generic.List<int> Pick(System.Collections.Generic.Dictionary<int, Proc> procs,
        System.Collections.Generic.List<int> sessions, int gamePid, string[] appNames, out bool onlyApp, out string why) {
      System.Collections.Generic.List<int> all = new System.Collections.Generic.List<int>();
      System.Collections.Generic.List<int> app = new System.Collections.Generic.List<int>();
      System.Text.StringBuilder sb = new System.Text.StringBuilder();
      foreach (int pid in sessions) {
        Proc p;
        if (!procs.TryGetValue(pid, out p)) continue; // processus fermé
        string tag;
        if (pid == gamePid || Descends(procs, pid, gamePid)) tag = "jeu";
        else if (IsVoiceChat(p.Name) || (procs.ContainsKey(p.Parent) && IsVoiceChat(procs[p.Parent].Name))) tag = "ignore";
        else {
          all.Add(pid);
          if (MatchesApp(procs, pid, appNames)) { app.Add(pid); tag = "appli"; } else tag = "autre";
        }
        sb.Append(p.Name).Append('(').Append(pid).Append(")=").Append(tag).Append(' ');
      }
      why = sb.ToString();
      onlyApp = app.Count > 0;
      return onlyApp ? app : all;
    }

    sealed class Tap { public int Pid; public Source Src; }

    public static void Run(int gamePid, string[] appNames) {
      System.Collections.Generic.List<Tap> taps = new System.Collections.Generic.List<Tap>();
      Source fallback = null;
      int mode = appNames.Length > 0 ? 2 : 3;
      bool onlyApp; string why;
      System.Collections.Generic.List<int> want = new System.Collections.Generic.List<int>();
      try { want = Wanted(gamePid, appNames, out onlyApp, out why); Console.Error.WriteLine("sessions : " + why); }
      catch (Exception e) { Console.Error.WriteLine("sessions audio illisibles : " + e.Message); }
      int failed = Sync(taps, want);
      if (taps.Count == 0 && failed > 0) {
        // Process loopback refusé partout : Windows trop ancien (avant 10 2004). Ancien comportement.
        Console.Error.WriteLine("process loopback indisponible : repli (Discord peut s'entendre)");
        IntPtr evt = CreateEvent(IntPtr.Zero, false, false, null);
        mode = 1;
        IAudioClient c = null;
        try { c = ProcessLoopback(gamePid, false, evt); } catch (Exception e) { Console.Error.WriteLine("process loopback: " + e.Message); }
        if (c == null) { mode = 0; c = SystemLoopback(evt); }
        fallback = Open(c, evt);
      }
      Console.Error.WriteLine("capture : mode " + mode + ", " + taps.Count + " source(s)");
      Stream o = Console.OpenStandardOutput();
      o.Write(new byte[] { (byte) 'M', (byte) 'C', (byte) 'P', (byte) 'L', (byte) mode }, 0, 5);
      o.Flush();
      Process game = null;
      try { if (gamePid > 0) game = Process.GetProcessById(gamePid); } catch (Exception) { }
      byte[] outBuf = new byte[RATE * BLOCK];
      Stopwatch clock = Stopwatch.StartNew();
      long written = 0;
      long lastCheck = 0, lastScan = 0;
      string lastWhy = "";
      // Petit retard de départ pour laisser les sources se remplir avant de mélanger.
      long delay = RATE / 20;
      System.Collections.Generic.List<Source> sources = new System.Collections.Generic.List<Source>();
      while (true) {
        Thread.Sleep(5);
        sources.Clear();
        if (fallback != null) sources.Add(fallback);
        foreach (Tap t in taps) sources.Add(t.Src);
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
        if (fallback == null && now - lastScan > 2000) {
          lastScan = now;
          try {
            want = Wanted(gamePid, appNames, out onlyApp, out why);
            Sync(taps, want);
            if (why != lastWhy) { Console.Error.WriteLine("sessions : " + why); lastWhy = why; }
          } catch (Exception e) { Console.Error.WriteLine("sessions audio : " + e.Message); }
        }
      }
      foreach (Tap t in taps) t.Src.Client.Stop();
      if (fallback != null) fallback.Client.Stop();
    }

    // Ajoute les processus voulus qui manquent, retire ceux qui ne le sont plus. Renvoie le nombre d'échecs.
    static int Sync(System.Collections.Generic.List<Tap> taps, System.Collections.Generic.List<int> want) {
      for (int i = taps.Count - 1; i >= 0; i--) {
        if (want.Contains(taps[i].Pid)) continue;
        try { taps[i].Src.Client.Stop(); } catch (Exception) { }
        CloseHandle(taps[i].Src.Event);
        taps.RemoveAt(i);
      }
      int failed = 0;
      foreach (int pid in want) {
        bool have = false;
        foreach (Tap t in taps) if (t.Pid == pid) { have = true; break; }
        if (have) continue;
        IntPtr evt = CreateEvent(IntPtr.Zero, false, false, null);
        try {
          IAudioClient c = ProcessLoopback(pid, true, evt);
          if (c == null) { failed++; CloseHandle(evt); continue; }
          Tap t = new Tap();
          t.Pid = pid; t.Src = Open(c, evt);
          taps.Add(t);
        } catch (Exception e) { failed++; CloseHandle(evt); Console.Error.WriteLine("processus " + pid + " : " + e.Message); }
      }
      return failed;
    }
  }
}
'@

# Noms des processus de l'appli qui joue la musique (d'après l'identifiant SMTC). Le C# prend leurs sessions
# audio (et celles de leurs enfants, comme les onglets d'un navigateur). Jamais Discord, ni le jeu.
function Find-AppNames([string]$id) {
  $names = @()
  $l = $id.ToLowerInvariant()
  if (-not $l) { return ,@() }
  $known = @{ 'spotify'='spotify'; 'chrome'='chrome'; 'msedge'='msedge'; 'edge'='msedge'; 'firefox'='firefox'; 'opera'='opera';
              'brave'='brave'; 'vivaldi'='vivaldi'; 'deezer'='deezer'; 'vlc'='vlc'; 'zunemusic'='microsoft.media.player';
              'applemusic'='applemusic'; 'itunes'='itunes'; 'tidal'='tidal'; 'foobar2000'='foobar2000'; 'aimp'='aimp';
              'musicbee'='musicbee'; 'amazon'='amazon music'; 'youtube'='youtube music desktop app'; 'soundcloud'='soundcloud' }
  foreach ($k in $known.Keys) { if ($l.Contains($k)) { $names += $known[$k] } }
  if ($l.EndsWith('.exe')) { $names += [IO.Path]::GetFileNameWithoutExtension($l) }
  if ($l.Contains('!')) { $names += $l.Substring($l.LastIndexOf('!') + 1) }
  if ($names.Count -eq 0) {
    # Identifiant illisible (appli web, navigateur) : tous les lecteurs et navigateurs connus.
    $names = @($known.Values)
  }
  $names = @($names | ForEach-Object { $_.ToLowerInvariant() } | Where-Object { $_ -and -not [McPhone.Loopback]::IsVoiceChat($_) } | Select-Object -Unique)
  return ,$names
}

try {
  $names = @()
  try { $names = Find-AppNames $App } catch { [Console]::Error.WriteLine("recherche de l'appli : " + $_.Exception.Message) }
  [Console]::Error.WriteLine("appli '" + $App + "' : " + ($names -join ','))
  [McPhone.Loopback]::Run($GamePid, [string[]]$names)
} catch {
  [Console]::Error.WriteLine("capture impossible : " + $_.Exception.Message)
  exit 1
}
