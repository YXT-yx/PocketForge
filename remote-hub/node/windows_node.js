#!/usr/bin/env node
/**
 * PocketForge Windows Desktop Node (Pure Node.js - Zero Python / Zero node-gyp!)
 * ==============================================================================
 * Connects OUTBOUND to your Cloud Relay Hub (no home public IP or port-forwarding needed).
 * Uses Windows built-in PowerShell + .NET System.Drawing & user32.dll for screen streaming,
 * screenshots, mouse click/scroll, Chinese clipboard typing, hotkeys, and PowerShell execution.
 *
 * Usage:
 *   npm install
 *   node windows_node.js --relay ws://YOUR_CLOUD_IP:8765 --token YOUR_SECRET_TOKEN --name home-pc
 */

const WebSocket = require("ws");
const { WebSocketServer } = WebSocket;
let werift = null;
try { werift = require("werift"); } catch {}
const { execFile, execFileSync, spawn } = require("child_process");
const fs = require("fs");
const os = require("os");
const path = require("path");

function findFfmpegPath() {
  const localBin = path.join(__dirname, "bin", "ffmpeg.exe");
  if (fs.existsSync(localBin)) return localBin;
  try {
    const out = execFileSync("where", ["ffmpeg"], { encoding: "utf8", stdio: ["ignore", "pipe", "ignore"] }).trim();
    const first = out.split(/\r?\n/)[0]?.trim();
    if (first && fs.existsSync(first)) return first;
  } catch {}
  const wingetRoot = path.join(os.homedir(), "AppData", "Local", "Microsoft", "WinGet", "Packages");
  try {
    if (fs.existsSync(wingetRoot)) {
      for (const dir of fs.readdirSync(wingetRoot)) {
        if (!dir.toLowerCase().includes("ffmpeg")) continue;
        const base = path.join(wingetRoot, dir);
        const stack = [base];
        while (stack.length > 0) {
          const cur = stack.pop();
          for (const entry of fs.readdirSync(cur, { withFileTypes: true })) {
            const full = path.join(cur, entry.name);
            if (entry.isDirectory()) stack.push(full);
            else if (entry.name.toLowerCase() === "ffmpeg.exe") return full;
          }
        }
      }
    }
  } catch {}
  return null;
}

function detectBestH264Encoder(ffmpegBin) {
  try {
    const encoders = execFileSync(ffmpegBin, ["-hide_banner", "-encoders"], { encoding: "utf8", timeout: 5000 });
    if (encoders.includes("h264_nvenc")) {
      // Quick probe whether NVIDIA NVENC actually initializes on this GPU
      try {
        execFileSync(ffmpegBin, ["-hide_banner", "-loglevel", "error", "-f", "lavfi", "-i", "color=c=black:s=256x256:d=0.05", "-c:v", "h264_nvenc", "-f", "null", "-"], { timeout: 6000 });
        return "h264_nvenc";
      } catch {}
    }
    if (encoders.includes("h264_qsv")) {
      try {
        execFileSync(ffmpegBin, ["-hide_banner", "-loglevel", "error", "-f", "lavfi", "-i", "color=c=black:s=256x256:d=0.05", "-c:v", "h264_qsv", "-f", "null", "-"], { timeout: 6000 });
        return "h264_qsv";
      } catch {}
    }
    if (encoders.includes("h264_amf")) {
      try {
        execFileSync(ffmpegBin, ["-hide_banner", "-loglevel", "error", "-f", "lavfi", "-i", "color=c=black:s=256x256:d=0.05", "-c:v", "h264_amf", "-f", "null", "-"], { timeout: 6000 });
        return "h264_amf";
      } catch {}
    }
  } catch {}
  return "libx264";
}

function queryPrimaryScreenSize() {
  try {
    const ps = `
Add-Type -AssemblyName System.Windows.Forms
Add-Type -TypeDefinition 'using System; using System.Runtime.InteropServices; public class PFDpiQ { [DllImport("user32.dll")] public static extern bool SetProcessDPIAware(); }'
[PFDpiQ]::SetProcessDPIAware() | Out-Null
$b = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds
Write-Output "$($b.Width)x$($b.Height)"
`;
    const encoded = Buffer.from(ps, "utf16le").toString("base64");
    const out = execFileSync("powershell.exe", ["-NoProfile", "-ExecutionPolicy", "Bypass", "-EncodedCommand", encoded], { encoding: "utf8", timeout: 6000 }).trim();
    const m = out.match(/(\d+)x(\d+)/);
    if (m) return { w: parseInt(m[1], 10), h: parseInt(m[2], 10) };
  } catch {}
  return { w: 1920, h: 1080 };
}

/**
 * Persistent <15ms Windows Input Worker (compiles Win32 user32.dll ONCE at startup).
 * Supports pixel-exact DPI-independent MOUSEEVENTF_ABSOLUTE clicks, drag down/move/up, and smooth scroll!
 */
class PersistentInputWorker {
  constructor() {
    this.proc = null;
  }

  ensureStarted() {
    if (this.proc && !this.proc.killed) return;
    const psScript = `
$ErrorActionPreference = 'SilentlyContinue'
Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;
public class PFTouchInput {
  [DllImport("user32.dll")] public static extern bool SetProcessDPIAware();
  [DllImport("user32.dll")] public static extern void mouse_event(uint dwFlags, uint dx, uint dy, int dwData, UIntPtr dwExtraInfo);
}
"@
[PFTouchInput]::SetProcessDPIAware() | Out-Null
while ($true) {
  $line = [Console]::In.ReadLine()
  if ($null -eq $line) { break }
  $p = $line.Split(' ')
  $cmd = $p[0]
  if ($cmd -eq 'CLICK' -and $p.Length -ge 5) {
    $ax = [uint32]$p[1]; $ay = [uint32]$p[2]; $btn = $p[3]; $cnt = [int]$p[4]
    $down = if ($btn -eq 'right') { [uint32]0x0008 } else { [uint32]0x0002 }
    $up   = if ($btn -eq 'right') { [uint32]0x0010 } else { [uint32]0x0004 }
    [PFTouchInput]::mouse_event([uint32]0x8001, $ax, $ay, 0, [UIntPtr]::Zero)
    for ($i = 0; $i -lt $cnt; $i++) {
      [PFTouchInput]::mouse_event($down, $ax, $ay, 0, [UIntPtr]::Zero)
      Start-Sleep -Milliseconds 6
      [PFTouchInput]::mouse_event($up, $ax, $ay, 0, [UIntPtr]::Zero)
      if ($i -lt ($cnt - 1)) { Start-Sleep -Milliseconds 25 }
    }
  } elseif ($cmd -eq 'DOWN' -and $p.Length -ge 3) {
    $ax = [uint32]$p[1]; $ay = [uint32]$p[2]
    [PFTouchInput]::mouse_event([uint32]0x8001, $ax, $ay, 0, [UIntPtr]::Zero)
    [PFTouchInput]::mouse_event([uint32]0x0002, $ax, $ay, 0, [UIntPtr]::Zero)
  } elseif ($cmd -eq 'MOVE' -and $p.Length -ge 3) {
    $ax = [uint32]$p[1]; $ay = [uint32]$p[2]
    [PFTouchInput]::mouse_event([uint32]0x8001, $ax, $ay, 0, [UIntPtr]::Zero)
  } elseif ($cmd -eq 'UP' -and $p.Length -ge 3) {
    $ax = [uint32]$p[1]; $ay = [uint32]$p[2]
    [PFTouchInput]::mouse_event([uint32]0x8001, $ax, $ay, 0, [UIntPtr]::Zero)
    [PFTouchInput]::mouse_event([uint32]0x0004, $ax, $ay, 0, [UIntPtr]::Zero)
  } elseif ($cmd -eq 'REL' -and $p.Length -ge 3) {
    $dx = [int]$p[1]; $dy = [int]$p[2]
    [PFTouchInput]::mouse_event([uint32]0x0001, $dx, $dy, 0, [UIntPtr]::Zero)
  } elseif ($cmd -eq 'CURCLICK' -and $p.Length -ge 3) {
    $btn = $p[1]; $cnt = [int]$p[2]
    $down = if ($btn -eq 'right') { [uint32]0x0008 } elseif ($btn -eq 'middle') { [uint32]0x0020 } else { [uint32]0x0002 }
    $up   = if ($btn -eq 'right') { [uint32]0x0010 } elseif ($btn -eq 'middle') { [uint32]0x0040 } else { [uint32]0x0004 }
    for ($i = 0; $i -lt $cnt; $i++) {
      [PFTouchInput]::mouse_event($down, 0, 0, 0, [UIntPtr]::Zero)
      Start-Sleep -Milliseconds 6
      [PFTouchInput]::mouse_event($up, 0, 0, 0, [UIntPtr]::Zero)
      if ($i -lt ($cnt - 1)) { Start-Sleep -Milliseconds 25 }
    }
  } elseif ($cmd -eq 'SCROLL' -and $p.Length -ge 2) {
    $amt = [int]$p[1]
    if ($p.Length -ge 4) {
      $ax = [uint32]$p[2]; $ay = [uint32]$p[3]
      [PFTouchInput]::mouse_event([uint32]0x8001, $ax, $ay, 0, [UIntPtr]::Zero)
    }
    [PFTouchInput]::mouse_event([uint32]0x0800, 0, 0, $amt, [UIntPtr]::Zero)
  }
}
`;
    const encoded = Buffer.from(psScript, "utf16le").toString("base64");
    this.proc = spawn("powershell.exe", ["-NoProfile", "-ExecutionPolicy", "Bypass", "-EncodedCommand", encoded], {
      stdio: ["pipe", "ignore", "ignore"],
    });
    this.proc.on("exit", () => { this.proc = null; });
  }

  send(line) {
    this.ensureStarted();
    if (this.proc && !this.proc.killed) {
      this.proc.stdin.write(line + "\n");
    }
  }
}

const inputWorker = new PersistentInputWorker();
inputWorker.ensureStarted();

class H264HardwareStreamer {
  constructor(nodeId) {
    this.nodeId = nodeId;
    this.nodeIdBuf = Buffer.from(nodeId, "utf8");
    this.ffmpegBin = findFfmpegPath();
    this.encoder = this.ffmpegBin ? detectBestH264Encoder(this.ffmpegBin) : null;
    this.proc = null;
    this.buf = Buffer.alloc(0);
    this.spsPpsAcc = [];
    if (this.ffmpegBin) {
      console.log(`[Windows Node] H.264 60fps ready! ffmpeg=${this.ffmpegBin} encoder=${this.encoder}`);
    } else {
      console.log("[Windows Node] ffmpeg not found, will use HD JPEG fallback.");
    }
  }

  isAvailable() {
    return Boolean(this.ffmpegBin);
  }

  packBinaryNal(flags, nalBytes) {
    const header = Buffer.alloc(4 + this.nodeIdBuf.length);
    header[0] = 0x48; // 'H'
    header[1] = flags; // 1=SPS/PPS, 2=IDR, 0=P
    header.writeUInt16BE(this.nodeIdBuf.length, 2);
    this.nodeIdBuf.copy(header, 4);
    return Buffer.concat([header, nalBytes]);
  }

  start(ws, fps = 60, quality = "hd", forceGdi = false) {
    this.stop();
    if (!this.ffmpegBin) return false;
    const isNvenc = this.encoder === "h264_nvenc";
    const preset = quality === "smooth"
      ? { maxW: 1280, fps: isNvenc ? 60 : 30, bitrate: "1800k", maxrate: "2200k" }
      : quality === "ultra"
        ? { maxW: 1920, fps: isNvenc ? 60 : 45, bitrate: "4500k", maxrate: "5200k" }
        : { maxW: 1920, fps: isNvenc ? 60 : 30, bitrate: "2600k", maxrate: "3200k" };
    const targetFps = Math.max(24, Math.min(preset.fps, Number(fps || preset.fps)));
    const encArgs = isNvenc
      ? ["-c:v", "h264_nvenc", "-preset", "p1", "-tune", "ull", "-rc", "cbr", "-b:v", preset.bitrate, "-maxrate", preset.maxrate, "-bufsize", "1200k", "-g", String(targetFps), "-bf", "0", "-zerolatency", "1", "-forced-idr", "1", "-profile:v", "main"]
      : this.encoder === "h264_qsv"
        ? ["-c:v", "h264_qsv", "-preset", "veryfast", "-b:v", preset.bitrate, "-maxrate", preset.maxrate, "-bufsize", "1200k", "-g", String(targetFps), "-bf", "0"]
        : ["-c:v", "libx264", "-preset", "ultrafast", "-tune", "zerolatency", "-b:v", preset.bitrate, "-maxrate", preset.maxrate, "-bufsize", "1200k", "-g", String(targetFps), "-bf", "0", "-profile:v", "baseline", "-x264-params", `repeat-headers=1:annexb=1:keyint=${targetFps}:min-keyint=${targetFps}:scenecut=0:slices=1:sliced-threads=0`];

    // Use 100% GPU Zero-Copy DXGI Desktop Duplication (ddagrab d3d11 -> h264_nvenc) for locked 60fps <2ms capture!
    // No hwdownload, no CPU scaling, no PCIe roundtrip!
    const useDda = isNvenc && !forceGdi;
    const inputArgs = useDda
      ? [
          "-filter_complex",
          `ddagrab=framerate=${targetFps}:draw_mouse=1:dup_frames=1`,
        ]
      : [
          "-f", "gdigrab", "-framerate", String(targetFps), "-draw_mouse", "1",
          "-offset_x", "0", "-offset_y", "0", "-video_size", `${screenW}x${screenH}`,
          "-i", "desktop",
          "-vf", `scale='min(${preset.maxW},iw)':-2:flags=fast_bilinear,format=yuv420p`,
        ];

    const args = [
      "-hide_banner", "-loglevel", "error",
      ...inputArgs,
      ...encArgs,
      "-f", "h264", "pipe:1",
    ];

    console.log(`[H264] Starting ${this.encoder} (${useDda ? "DXGI ddagrab GPU zero-copy" : "gdigrab"}) @ ${targetFps}fps [${quality} ${preset.bitrate}]`);
    this.buf = Buffer.alloc(0);
    this.spsPpsAcc = [];
    this.sentFirstIdr = false;
    const myProc = spawn(this.ffmpegBin, args, { stdio: ["ignore", "pipe", "pipe"] });
    this.proc = myProc;
    const startedAt = Date.now();
    myProc.on("exit", (code) => {
      // Guard against stale exit events from previously stopped processes!
      if (this.proc !== myProc) return;
      this.proc = null;
      console.log(`[H264] Streamer stopped (code=${code})`);
      const stillNeeded = streaming || p2pManager.hasActivePeers() || lanDirectClients.size > 0;
      if (useDda && !this.sentFirstIdr && Date.now() - startedAt < 5000 && stillNeeded) {
        console.log("[H264] ddagrab zero-copy unavailable, falling back to gdigrab...");
        this.start(ws, fps, quality, true);
      }
    });

    myProc.stderr.on("data", (d) => {
      if (this.proc !== myProc) return;
      const msg = d.toString("utf8").trim();
      if (msg) console.error("[H264 stderr]", msg);
    });

    // Find next Annex-B start code (supports both 4-byte 00 00 00 01 and 3-byte 00 00 01)
    const findStartCode = (buffer, fromIdx) => {
      for (let i = fromIdx; i <= buffer.length - 3; i++) {
        if (buffer[i] === 0 && buffer[i + 1] === 0) {
          if (buffer[i + 2] === 1) return { idx: i, len: 3 };
          if (i <= buffer.length - 4 && buffer[i + 2] === 0 && buffer[i + 3] === 1) return { idx: i, len: 4 };
        }
      }
      return null;
    };
    const sc4 = Buffer.from([0x00, 0x00, 0x00, 0x01]);
    const emitNal = (flags, nalBuf) => {
      if ((flags & 0x01) !== 0) {
        this.lastSpsPps = nalBuf;
      }
      const isImportant = (flags & 0x03) !== 0;
      const packed = (lanDirectClients.size > 0 || (streaming && useH264Stream))
        ? this.packBinaryNal(flags, nalBuf)
        : null;
      // 1. Direct LAN clients (zero-hop Wi-Fi/LAN 100+ Mbps, immune to VPN!)
      if (packed && lanDirectClients.size > 0) {
        for (const lws of lanDirectClients) {
          if (lws.readyState !== 1) continue;
          if (!isImportant && lws.bufferedAmount > 524288) continue;
          lws.send(packed, { binary: true });
        }
      }
      // 2. WebRTC UDP P2P peers (direct LAN/5G hole-punching)
      if (typeof this.onP2pNal === "function") {
        this.onP2pNal(flags, nalBuf);
      }
      // 3. Cloud Relay fallback (ONLY when explicitly subscribed via relay)
      if (packed && streaming && useH264Stream && ws && ws.readyState === 1) {
        if (!isImportant && ws.bufferedAmount > 262144) return;
        ws.send(packed, { binary: true });
      }
    };

    myProc.stdout.on("data", (chunk) => {
      if (this.proc !== myProc) return;
      this.buf = Buffer.concat([this.buf, chunk]);
      const first = findStartCode(this.buf, 0);
      if (!first) return;
      if (first.idx > 0) this.buf = this.buf.subarray(first.idx);

      while (true) {
        const curSc = findStartCode(this.buf, 0);
        if (!curSc) break;
        const nextSc = findStartCode(this.buf, curSc.idx + curSc.len);
        if (!nextSc) break;
        const rawPayload = this.buf.subarray(curSc.idx + curSc.len, nextSc.idx);
        this.buf = this.buf.subarray(nextSc.idx);
        if (rawPayload.length < 1) continue;
        const nal = Buffer.concat([sc4, rawPayload]);
        const nalType = rawPayload[0] & 0x1f;
        if (nalType === 7 || nalType === 8) {
          this.spsPpsAcc.push(nal);
          if (nalType === 8) {
            const cfg = Buffer.concat(this.spsPpsAcc);
            this.spsPpsAcc = [];
            emitNal(0x01, cfg);
          }
        } else {
          if (this.spsPpsAcc.length > 0) {
            const cfg = Buffer.concat(this.spsPpsAcc);
            this.spsPpsAcc = [];
            emitNal(0x01, cfg);
          }
          const isIdr = nalType === 5;
          if (isIdr && !this.sentFirstIdr) {
            this.sentFirstIdr = true;
            console.log(`[H264] First IDR keyframe streamed (${nal.length} bytes)!`);
          }
          emitNal(isIdr ? 0x02 : 0x00, nal);
        }
      }
    });
    return true;
  }

  stop() {
    if (this.proc) {
      try { this.proc.kill("SIGKILL"); } catch {}
      this.proc = null;
    }
    this.buf = Buffer.alloc(0);
    this.spsPpsAcc = [];
  }
}

function parseArgs(argv) {
  const args = { relay: "", token: "", name: "home-pc", label: "家里电脑 (Windows)" };
  for (let i = 2; i < argv.length; i++) {
    const k = argv[i];
    const v = argv[i + 1];
    if (k === "--relay" && v) { args.relay = v; i++; }
    else if (k === "--token" && v) { args.token = v; i++; }
    else if (k === "--name" && v) { args.name = v; i++; }
    else if (k === "--label" && v) { args.label = v; i++; }
  }
  if (!args.relay || !args.token) {
    console.error("Usage: node windows_node.js --relay ws://YOUR_CLOUD_IP:8765 --token YOUR_TOKEN --name home-pc");
    process.exit(1);
  }
  return args;
}

const cfg = parseArgs(process.argv);
let streaming = false;
let streamFps = 10;
const detectedPrimary = queryPrimaryScreenSize();
let screenW = detectedPrimary.w;
let screenH = detectedPrimary.h;
let activeWs = null;
console.log(`[Windows Node] Primary Monitor detected: ${screenW}x${screenH}`);

// Persistent zero-overhead PowerShell capture daemon (compiles DPI helper ONCE, captures at 10~15 FPS!)
class PersistentScreenStreamer {
  constructor() {
    this.proc = null;
    this.buffer = "";
    this.pendingCapture = null;
  }

  ensureStarted() {
    if (this.proc && !this.proc.killed) return;
    const psScript = `
$ErrorActionPreference = 'SilentlyContinue'
Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing
Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;
public class PFDpiOnce { [DllImport("user32.dll")] public static extern bool SetProcessDPIAware(); }
"@
[PFDpiOnce]::SetProcessDPIAware() | Out-Null
$codec = [System.Drawing.Imaging.ImageCodecInfo]::GetImageEncoders() | Where-Object { $_.MimeType -eq 'image/jpeg' } | Select-Object -First 1

while ($true) {
  $line = [Console]::In.ReadLine()
  if ($null -eq $line) { break }
  $parts = $line.Split(' ')
  $maxW = if ($parts.Length -ge 2) { [int]$parts[1] } else { 960 }
  $qual = if ($parts.Length -ge 3) { [long]$parts[2] } else { 52 }
  try {
    $bounds = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds
    $bmp = New-Object System.Drawing.Bitmap($bounds.Width, $bounds.Height)
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.CopyFromScreen($bounds.Location, [System.Drawing.Point]::Empty, $bounds.Size)
    $g.Dispose()
    $targetW = $bounds.Width
    $targetH = $bounds.Height
    if ($targetW -gt $maxW) {
      $ratio = $maxW / [double]$targetW
      $targetW = $maxW
      $targetH = [int]($targetH * $ratio)
      $resized = New-Object System.Drawing.Bitmap($targetW, $targetH)
      $rg = [System.Drawing.Graphics]::FromImage($resized)
      $rg.CompositingQuality = [System.Drawing.Drawing2D.CompositingQuality]::HighSpeed
      $rg.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::Low
      $rg.DrawImage($bmp, 0, 0, $targetW, $targetH)
      $rg.Dispose()
      $bmp.Dispose()
      $bmp = $resized
    }
    $ms = New-Object System.IO.MemoryStream
    $ep = New-Object System.Drawing.Imaging.EncoderParameters(1)
    $ep.Param[0] = New-Object System.Drawing.Imaging.EncoderParameter([System.Drawing.Imaging.Encoder]::Quality, $qual)
    $bmp.Save($ms, $codec, $ep)
    $bmp.Dispose()
    $b64 = [Convert]::ToBase64String($ms.ToArray())
    $ms.Dispose()
    [Console]::Out.WriteLine("FRAME|$($bounds.Width)|$($bounds.Height)|$b64")
    [Console]::Out.Flush()
  } catch {
    [Console]::Out.WriteLine("ERR|$($_.Exception.Message)")
    [Console]::Out.Flush()
  }
}
`;
    const encoded = Buffer.from(psScript, "utf16le").toString("base64");
    this.proc = spawn("powershell.exe", ["-NoProfile", "-ExecutionPolicy", "Bypass", "-EncodedCommand", encoded], {
      stdio: ["pipe", "pipe", "pipe"],
    });
    this.proc.stdout.setEncoding("utf8");
    this.proc.stdout.on("data", (chunk) => {
      this.buffer += chunk;
      let nl;
      while ((nl = this.buffer.indexOf("\n")) !== -1) {
        const line = this.buffer.slice(0, nl).trim();
        this.buffer = this.buffer.slice(nl + 1);
        if (!line) continue;
        const cb = this.pendingCapture;
        this.pendingCapture = null;
        if (!cb) continue;
        if (line.startsWith("FRAME|")) {
          const p1 = line.indexOf("|", 6);
          const p2 = line.indexOf("|", p1 + 1);
          const w = parseInt(line.slice(6, p1), 10) || 1920;
          const h = parseInt(line.slice(p1 + 1, p2), 10) || 1080;
          const b64 = line.slice(p2 + 1);
          screenW = w;
          screenH = h;
          cb.resolve({ b64, width: w, height: h });
        } else {
          cb.reject(new Error(line));
        }
      }
    });
    this.proc.on("exit", () => {
      this.proc = null;
      if (this.pendingCapture) {
        this.pendingCapture.reject(new Error("Capture worker exited"));
        this.pendingCapture = null;
      }
    });
  }

  capture(maxWidth = 960, quality = 50) {
    this.ensureStarted();
    if (this.pendingCapture) return Promise.reject(new Error("Capture busy"));
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        if (this.pendingCapture) {
          this.pendingCapture = null;
          reject(new Error("Capture timeout"));
        }
      }, 6000);
      this.pendingCapture = {
        resolve: (v) => { clearTimeout(timer); resolve(v); },
        reject: (e) => { clearTimeout(timer); reject(e); },
      };
      this.proc.stdin.write(`CAP ${maxWidth} ${quality}\n`);
    });
  }
}

const screenStreamer = new PersistentScreenStreamer();
const h264Streamer = new H264HardwareStreamer(cfg.name);
let useH264Stream = false;
screenStreamer.ensureStarted();

// Direct LAN High-Speed WebSocket Server (:8766) — 0ms cloud hop, 100+ Mbps, 100% immune to VPN!
const LAN_DIRECT_PORT = 8766;
const lanDirectClients = new Set();

function collectRealLanUrls() {
  const urls = [];
  const ifaces = os.networkInterfaces();
  for (const [name, addrs] of Object.entries(ifaces)) {
    const low = name.toLowerCase();
    // Skip VPN / VirtualBox / WSL / Docker / Loopback virtual adapters
    if (low.includes("vpn") || low.includes("tun") || low.includes("tap") ||
        low.includes("virtual") || low.includes("vmware") || low.includes("vbox") ||
        low.includes("wsl") || low.includes("docker") || low.includes("loopback") ||
        low.includes("vethernet")) {
      continue;
    }
    for (const a of addrs || []) {
      if (a.family !== "IPv4" || a.internal) continue;
      if (a.address.startsWith("169.254.") || a.address.startsWith("192.168.56.") || a.address.startsWith("172.")) continue;
      urls.push(`ws://${a.address}:${LAN_DIRECT_PORT}`);
    }
  }
  return urls;
}

const lanDirectUrls = collectRealLanUrls();
try {
  const lanWss = new WebSocketServer({ host: "0.0.0.0", port: LAN_DIRECT_PORT, maxPayload: 8 * 1024 * 1024 });
  console.log(`[LAN Direct] Listening on port ${LAN_DIRECT_PORT} (${lanDirectUrls.join(", ") || "no LAN IP"})`);
  lanWss.on("connection", (lws) => {
    let authed = false;
    const t = setTimeout(() => { if (!authed) lws.close(4001, "Auth timeout"); }, 5000);
    lws.on("message", async (rawBuf) => {
      let msg;
      try { msg = JSON.parse(rawBuf.toString("utf8")); } catch { return; }
      if (!authed) {
        clearTimeout(t);
        if (msg.type !== "auth" || msg.token !== cfg.token) {
          lws.close(4001, "Unauthorized");
          return;
        }
        authed = true;
        lanDirectClients.add(lws);
        const q = String(msg.quality || "hd");
        lws.send(JSON.stringify({ type: "lan_ok", node_id: cfg.name, width: screenW, height: screenH }));
        console.log(`[LAN Direct] Client connected! (total=${lanDirectClients.size}, quality=${q})`);
        if (h264Streamer.isAvailable()) {
          if (!h264Streamer.proc) {
            h264Streamer.start(activeWs, 60, q);
          } else if (h264Streamer.lastSpsPps) {
            lws.send(h264Streamer.packBinaryNal(0x01, h264Streamer.lastSpsPps), { binary: true });
          }
        }
        return;
      }
      if (msg.action === "quality" && msg.quality) {
        if (h264Streamer.isAvailable()) h264Streamer.start(activeWs, 60, String(msg.quality));
      } else if (msg.action === "keyframe") {
        if (h264Streamer.lastSpsPps) {
          lws.send(h264Streamer.packBinaryNal(0x01, h264Streamer.lastSpsPps), { binary: true });
        }
        if (!h264Streamer.proc && h264Streamer.isAvailable()) h264Streamer.start(activeWs, 60, "hd");
      } else if (msg.action) {
        await executeRpc(msg.action, msg.params || {});
      }
    });
    lws.on("close", () => {
      clearTimeout(t);
      lanDirectClients.delete(lws);
      console.log(`[LAN Direct] Client disconnected (remaining=${lanDirectClients.size})`);
      if (!streaming && !p2pManager.hasActivePeers() && lanDirectClients.size === 0) {
        h264Streamer.stop();
      }
    });
  });
} catch (e) {
  console.error("[LAN Direct] Failed to bind port:", e.message);
}

// WebRTC UDP P2P Manager (Direct LAN + 4G/5G STUN hole-punching, 0 video bandwidth through Cloud Relay!)
const P2P_CHUNK_MAX = 32000;
const P2P_ICE_SERVERS = [
  { urls: "stun:stun.miwifi.com:3478" },
  { urls: "stun:stun.qq.com:3478" },
  { urls: "stun:stun.l.google.com:19302" },
  { urls: "stun:stun1.l.google.com:19302" },
];

class WebRtcP2pManager {
  constructor() {
    this.peers = new Map(); // ctrlId -> { pc, videoDc, controlDc, msgSeq, quality }
    h264Streamer.onP2pNal = (flags, nalBuf) => this.broadcastNal(flags, nalBuf);
  }

  isAvailable() {
    return Boolean(werift && werift.RTCPeerConnection);
  }

  hasActivePeers() {
    for (const p of this.peers.values()) {
      if (p.videoDc && p.videoDc.readyState === "open") return true;
    }
    return false;
  }

  sendChunkedNal(peer, flags, nalBuf) {
    const dc = peer.videoDc;
    if (!dc || dc.readyState !== "open") return false;
    const isImportant = (flags & 0x03) !== 0;
    if (!isImportant && (dc.bufferedAmount || 0) > 262144) return true; // drop P-frame under congestion
    const total = Math.max(1, Math.ceil(nalBuf.length / P2P_CHUNK_MAX));
    const msgId = (peer.msgSeq = (peer.msgSeq + 1) & 0xffff);
    for (let i = 0; i < total; i++) {
      const start = i * P2P_CHUNK_MAX;
      const end = Math.min(nalBuf.length, start + P2P_CHUNK_MAX);
      const slice = nalBuf.subarray(start, end);
      const pkt = Buffer.allocUnsafe(8 + slice.length);
      pkt[0] = 0x50; // 'P' = P2P H.264 chunk
      pkt[1] = flags;
      pkt.writeUInt16BE(msgId, 2);
      pkt.writeUInt16BE(i, 4);
      pkt.writeUInt16BE(total, 6);
      slice.copy(pkt, 8);
      try { dc.send(pkt); } catch { return false; }
    }
    return true;
  }

  broadcastNal(flags, nalBuf) {
    let anySent = false;
    for (const peer of this.peers.values()) {
      if (this.sendChunkedNal(peer, flags, nalBuf)) anySent = true;
    }
    return anySent;
  }

  async handleOffer(ws, ctrlId, sdp, quality = "hd") {
    if (!this.isAvailable()) {
      if (ws.readyState === 1) {
        ws.send(JSON.stringify({ type: "rtc_close", ctrl_id: ctrlId, reason: "werift_unavailable" }));
      }
      return;
    }
    this.closePeer(ctrlId);
    console.log(`[WebRTC P2P] Handling offer from ${ctrlId} (quality=${quality})`);
    const pc = new werift.RTCPeerConnection({
      iceUseIpv4: true,
      iceUseIpv6: false,
      iceServers: P2P_ICE_SERVERS,
    });
    const peer = { pc, videoDc: null, controlDc: null, msgSeq: 0, quality, remoteDescReady: false, pendingIce: [] };
    this.peers.set(ctrlId, peer);

    pc.onIceCandidate.subscribe((cand) => {
      if (!cand || !cand.candidate) return;
      // Filter out VPN / VirtualBox / WSL virtual host IPs so remote peer punches real LAN or public srflx!
      const cStr = cand.candidate;
      if (cStr.includes("typ host") && (cStr.includes(" 192.168.56.") || cStr.includes(" 172.") || cStr.includes(" 10.20."))) {
        return;
      }
      if (ws.readyState === 1) {
        ws.send(JSON.stringify({
          type: "rtc_ice",
          ctrl_id: ctrlId,
          candidate: cand.candidate,
          sdpMid: cand.sdpMid || "0",
          sdpMLineIndex: cand.sdpMLineIndex ?? 0,
        }));
      }
    });

    pc.connectionStateChange.subscribe((state) => {
      console.log(`[WebRTC P2P] ${ctrlId} state=${state}`);
      if (state === "failed" || state === "closed" || state === "disconnected") {
        this.closePeer(ctrlId);
      }
    });

    pc.onDataChannel.subscribe((dc) => {
      const label = dc.label || "";
      console.log(`[WebRTC P2P] DataChannel received: '${label}' for ${ctrlId}`);
      if (label === "video") {
        peer.videoDc = dc;
        const onVideoOpen = () => {
          console.log(`[WebRTC P2P] Video DataChannel OPEN for ${ctrlId}! Direct UDP P2P active!`);
          if (h264Streamer.isAvailable()) {
            if (!h264Streamer.proc) {
              h264Streamer.start(ws, 60, peer.quality || "hd");
            } else if (h264Streamer.lastSpsPps) {
              this.sendChunkedNal(peer, 0x01, h264Streamer.lastSpsPps);
            }
          }
        };
        if (dc.readyState === "open") onVideoOpen();
        else dc.stateChanged.subscribe((s) => { if (s === "open") onVideoOpen(); });
      } else if (label === "control") {
        peer.controlDc = dc;
        dc.onMessage.subscribe(async (raw) => {
          try {
            const text = Buffer.isBuffer(raw) ? raw.toString("utf8") : String(raw);
            const cmd = JSON.parse(text);
            if (cmd.action === "quality" && cmd.quality) {
              peer.quality = String(cmd.quality);
              if (h264Streamer.isAvailable()) {
                h264Streamer.start(ws, 60, peer.quality);
              }
              return;
            }
            if (cmd.action === "keyframe") {
              if (h264Streamer.lastSpsPps) {
                this.sendChunkedNal(peer, 0x01, h264Streamer.lastSpsPps);
              }
              if (!h264Streamer.proc && h264Streamer.isAvailable()) {
                h264Streamer.start(ws, 60, peer.quality || "hd");
              }
              return;
            }
            if (cmd.action) {
              await executeRpc(cmd.action, cmd.params || {});
            }
          } catch (e) {
            console.error("[WebRTC P2P] Control msg error:", e.message);
          }
        });
      }
    });

    try {
      await pc.setRemoteDescription({ type: "offer", sdp });
      peer.remoteDescReady = true;
      // Flush any ICE candidates that arrived before setRemoteDescription completed!
      if (peer.pendingIce.length > 0) {
        const queued = peer.pendingIce.splice(0, peer.pendingIce.length);
        for (const ic of queued) {
          try {
            await pc.addIceCandidate({
              candidate: ic.candidate,
              sdpMid: ic.sdpMid || "0",
              sdpMLineIndex: ic.sdpMLineIndex ?? 0,
            });
          } catch (ie) {
            console.error("[WebRTC P2P] Queued ICE error:", ie.message);
          }
        }
      }
      const answer = await pc.createAnswer();
      await pc.setLocalDescription(answer);
      if (ws.readyState === 1) {
        ws.send(JSON.stringify({
          type: "rtc_answer",
          ctrl_id: ctrlId,
          sdp: pc.localDescription.sdp,
          sdpType: pc.localDescription.type || "answer",
        }));
      }
    } catch (e) {
      console.error("[WebRTC P2P] Offer handling failed:", e.message);
      this.closePeer(ctrlId);
    }
  }

  async handleIce(ctrlId, msg) {
    const peer = this.peers.get(ctrlId);
    if (!peer || !peer.pc) return;
    if (!peer.remoteDescReady) {
      peer.pendingIce.push(msg);
      return;
    }
    try {
      await peer.pc.addIceCandidate({
        candidate: msg.candidate,
        sdpMid: msg.sdpMid || "0",
        sdpMLineIndex: msg.sdpMLineIndex ?? 0,
      });
    } catch (e) {
      console.error("[WebRTC P2P] addIceCandidate error:", e.message);
    }
  }

  closePeer(ctrlId) {
    const peer = this.peers.get(ctrlId);
    if (!peer) return;
    this.peers.delete(ctrlId);
    try { peer.videoDc?.close(); } catch {}
    try { peer.controlDc?.close(); } catch {}
    try { peer.pc?.close(); } catch {}
    console.log(`[WebRTC P2P] Peer closed: ${ctrlId}`);
    if (!streaming && this.peers.size === 0) {
      h264Streamer.stop();
    }
  }

  closeAll() {
    for (const cid of Array.from(this.peers.keys())) {
      this.closePeer(cid);
    }
  }
}

const p2pManager = new WebRtcP2pManager();

async function captureDesktopJpegB64(maxWidth = 1024, quality = 55) {
  return screenStreamer.capture(maxWidth, quality);
}

function runPowerShell(script, timeoutMs = 30000) {
  return new Promise((resolve) => {
    const encoded = Buffer.from(script, "utf16le").toString("base64");
    execFile(
      "powershell.exe",
      ["-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-EncodedCommand", encoded],
      { timeout: timeoutMs, maxBuffer: 12 * 1024 * 1024 },
      (err, stdout, stderr) => {
        resolve({
          ok: !err,
          stdout: (stdout || "").trim(),
          stderr: (stderr || "").trim(),
          err: err ? err.message : "",
        });
      }
    );
  });
}

async function executeRpc(action, params) {
  if (action === "screenshot") {
    try {
      const cap = await captureDesktopJpegB64(1280, 68);
      return { success: true, image_b64: cap.b64, width: cap.width, height: cap.height, output: `Captured ${cap.width}x${cap.height}` };
    } catch (e) {
      return { success: false, output: String(e.message || e) };
    }
  }

  if (action === "click") {
    const nx = Math.max(0, Math.min(1, Number(params.x ?? 0.5)));
    const ny = Math.max(0, Math.min(1, Number(params.y ?? 0.5)));
    const button = String(params.button || "left").toLowerCase();
    const clicks = Math.max(1, Math.min(3, Number(params.clicks || 1)));
    const absX = Math.round(nx * 65535);
    const absY = Math.round(ny * 65535);
    inputWorker.send(`CLICK ${absX} ${absY} ${button} ${clicks}`);
    return { success: true, output: `Clicked (${(nx * 100).toFixed(1)}%, ${(ny * 100).toFixed(1)}%) [${button} x${clicks}]` };
  }

  if (action === "mouse_down") {
    const nx = Math.max(0, Math.min(1, Number(params.x ?? 0.5)));
    const ny = Math.max(0, Math.min(1, Number(params.y ?? 0.5)));
    inputWorker.send(`DOWN ${Math.round(nx * 65535)} ${Math.round(ny * 65535)}`);
    return { success: true, output: "mouse_down" };
  }

  if (action === "mouse_move") {
    const nx = Math.max(0, Math.min(1, Number(params.x ?? 0.5)));
    const ny = Math.max(0, Math.min(1, Number(params.y ?? 0.5)));
    inputWorker.send(`MOVE ${Math.round(nx * 65535)} ${Math.round(ny * 65535)}`);
    return { success: true, output: "mouse_move" };
  }

  if (action === "mouse_up") {
    const nx = Math.max(0, Math.min(1, Number(params.x ?? 0.5)));
    const ny = Math.max(0, Math.min(1, Number(params.y ?? 0.5)));
    inputWorker.send(`UP ${Math.round(nx * 65535)} ${Math.round(ny * 65535)}`);
    return { success: true, output: "mouse_up" };
  }

  if (action === "mouse_move_rel") {
    const dx = Math.round(Number(params.dx || 0));
    const dy = Math.round(Number(params.dy || 0));
    if (dx !== 0 || dy !== 0) inputWorker.send(`REL ${dx} ${dy}`);
    return { success: true, output: "mouse_move_rel" };
  }

  if (action === "mouse_click_cur") {
    const button = String(params.button || "left").toLowerCase();
    const clicks = Math.max(1, Math.min(3, Number(params.clicks || 1)));
    inputWorker.send(`CURCLICK ${button} ${clicks}`);
    return { success: true, output: "mouse_click_cur" };
  }

  if (action === "scroll") {
    const amount = Number(params.amount || -360);
    if (params.x !== undefined && params.y !== undefined) {
      const absX = Math.round(Math.max(0, Math.min(1, Number(params.x))) * 65535);
      const absY = Math.round(Math.max(0, Math.min(1, Number(params.y))) * 65535);
      inputWorker.send(`SCROLL ${Math.round(amount)} ${absX} ${absY}`);
    } else {
      inputWorker.send(`SCROLL ${Math.round(amount)}`);
    }
    return { success: true, output: `Scrolled ${amount}` };
  }

  if (action === "type") {
    const text = String(params.text || "");
    const pressEnter = Boolean(params.press_enter);
    const b64Text = Buffer.from(text, "utf8").toString("base64");
    const ps = `
Add-Type -AssemblyName System.Windows.Forms
$txt = [System.Text.Encoding]::UTF8.GetString([Convert]::FromBase64String('${b64Text}'))
if ($txt.Length -gt 0) {
  [System.Windows.Forms.Clipboard]::SetText($txt)
  Start-Sleep -Milliseconds 40
  [System.Windows.Forms.SendKeys]::SendWait('^v')
}
${pressEnter ? "Start-Sleep -Milliseconds 50; [System.Windows.Forms.SendKeys]::SendWait('{ENTER}')" : ""}
`;
    const res = await runPowerShell(ps, 8000);
    return { success: res.ok, output: res.ok ? `Typed ${text.length} chars` : res.stderr || res.err };
  }

  if (action === "hotkey") {
    let keys = params.keys || [];
    if (typeof keys === "string") keys = keys.split("+").map((k) => k.trim()).filter(Boolean);
    const sendStr = mapKeysToSendKeys(keys);
    const ps = `
Add-Type -AssemblyName System.Windows.Forms
[System.Windows.Forms.SendKeys]::SendWait('${sendStr.replace(/'/g, "''")}')
`;
    const res = await runPowerShell(ps, 8000);
    return { success: res.ok, output: res.ok ? `Pressed hotkey: ${keys.join("+")}` : res.stderr || res.err };
  }

  if (action === "shell_exec") {
    const cmd = String(params.command || "").trim();
    const timeoutMs = Math.min(Number(params.timeout_sec || 30), 120) * 1000;
    if (!cmd) return { success: false, output: "Missing command" };
    const res = await runPowerShell(cmd, timeoutMs);
    const out = `${res.stdout}${res.stderr ? "\n" + res.stderr : ""}`.slice(0, 16000);
    return { success: res.ok, output: out || (res.ok ? "OK" : res.err) };
  }

  if (action === "file_read") {
    const filePath = String(params.path || "").trim();
    if (!filePath) return { success: false, output: "Missing path" };
    try {
      const resolved = path.resolve(filePath);
      if (!fs.existsSync(resolved) || !fs.statSync(resolved).isFile()) {
        return { success: false, output: `File not found: ${resolved}` };
      }
      const lines = fs.readFileSync(resolved, "utf8").split(/\r?\n/);
      const start = Math.max(1, Number(params.start_line || 1));
      const end = Math.min(lines.length, Number(params.end_line || (start + 199)));
      const slice = [];
      for (let i = start; i <= end; i++) {
        slice.push(`${i} | ${lines[i - 1]}`);
      }
      const header = `[${resolved}] lines ${start}-${end} of ${lines.length}\n`;
      return { success: true, output: (header + slice.join("\n")).slice(0, 24000) };
    } catch (e) {
      return { success: false, output: `file_read error: ${e.message}` };
    }
  }

  if (action === "file_edit") {
    const filePath = String(params.path || "").trim();
    const target = String(params.target ?? "");
    const replacement = String(params.replacement ?? "");
    const replaceAll = Boolean(params.replace_all);
    if (!filePath || !target) return { success: false, output: "Missing path or target" };
    try {
      const resolved = path.resolve(filePath);
      if (!fs.existsSync(resolved) || !fs.statSync(resolved).isFile()) {
        return { success: false, output: `File not found: ${resolved}` };
      }
      const raw = fs.readFileSync(resolved, "utf8");
      const usesCrlf = raw.includes("\r\n");
      const normRaw = raw.replace(/\r\n/g, "\n");
      const normTarget = target.replace(/\r\n/g, "\n");
      const normRepl = replacement.replace(/\r\n/g, "\n");
      let count = 0;
      let idx = 0;
      let firstIdx = -1;
      while (true) {
        const pos = normRaw.indexOf(normTarget, idx);
        if (pos < 0) break;
        if (firstIdx < 0) firstIdx = pos;
        count++;
        idx = pos + normTarget.length;
      }
      if (count === 0) {
        return { success: false, output: `Target not found in ${resolved}. Use remote_file_read first to inspect exact lines.` };
      }
      if (count > 1 && !replaceAll) {
        return { success: false, output: `Target matched ${count} times in ${resolved}. Provide more context lines or pass replace_all=true.` };
      }
      let next = replaceAll
        ? normRaw.split(normTarget).join(normRepl)
        : normRaw.slice(0, firstIdx) + normRepl + normRaw.slice(firstIdx + normTarget.length);
      if (usesCrlf) next = next.replace(/\n/g, "\r\n");
      fs.writeFileSync(resolved, next, "utf8");
      const startLine = normRaw.slice(0, firstIdx).split("\n").length;
      const delta = normRepl.split("\n").length - normTarget.split("\n").length;
      return { success: true, output: `Edited ${resolved} (line ${startLine}, ${count} match(es), ${delta >= 0 ? "+" : ""}${delta} lines)` };
    } catch (e) {
      return { success: false, output: `file_edit error: ${e.message}` };
    }
  }

  if (action === "file_write") {
    const filePath = String(params.path || "").trim();
    const content = String(params.content ?? "");
    if (!filePath) return { success: false, output: "Missing path" };
    try {
      const resolved = path.resolve(filePath);
      fs.mkdirSync(path.dirname(resolved), { recursive: true });
      fs.writeFileSync(resolved, content, "utf8");
      return { success: true, output: `Written ${resolved} (${content.length} chars)` };
    } catch (e) {
      return { success: false, output: `file_write error: ${e.message}` };
    }
  }

  if (action === "file_delete") {
    const filePath = String(params.path || "").trim();
    const permanent = Boolean(params.permanent);
    if (!filePath) return { success: false, output: "Missing path" };
    try {
      const resolved = path.resolve(filePath);
      if (!fs.existsSync(resolved)) {
        return { success: false, output: `Path not found: ${resolved}` };
      }
      if (!permanent) {
        const trashDir = path.join(path.dirname(resolved), "_pf_trash");
        fs.mkdirSync(trashDir, { recursive: true });
        const dest = path.join(trashDir, `${Date.now()}_${path.basename(resolved)}`);
        fs.renameSync(resolved, dest);
        return { success: true, output: `Moved to trash: ${resolved} -> ${dest}` };
      }
      fs.rmSync(resolved, { recursive: true, force: true });
      return { success: true, output: `Permanently deleted: ${resolved}` };
    } catch (e) {
      return { success: false, output: `file_delete error: ${e.message}` };
    }
  }

  if (action === "grep_search") {
    const rootPath = String(params.path || ".").trim();
    const query = String(params.query || "");
    const useRegex = Boolean(params.regex);
    const maxResults = Math.max(1, Math.min(100, Number(params.max_results || 40)));
    if (!query) return { success: false, output: "Missing query" };
    try {
      const resolvedRoot = path.resolve(rootPath);
      if (!fs.existsSync(resolvedRoot)) return { success: false, output: `Path not found: ${resolvedRoot}` };
      const re = useRegex ? new RegExp(query, "i") : null;
      const qLow = query.toLowerCase();
      const skipDirs = new Set([".git", "node_modules", "build", ".gradle", "bin", "dist", "out", ".idea"]);
      const binExts = new Set([".png", ".jpg", ".jpeg", ".webp", ".apk", ".jar", ".so", ".dll", ".exe", ".zip", ".pdf", ".mp4", ".mp3"]);
      const hits = [];
      const walk = (dir) => {
        if (hits.length >= maxResults) return;
        let entries;
        try { entries = fs.readdirSync(dir, { withFileTypes: true }); } catch { return; }
        for (const ent of entries) {
          if (hits.length >= maxResults) return;
          const full = path.join(dir, ent.name);
          if (ent.isDirectory()) {
            if (!skipDirs.has(ent.name)) walk(full);
          } else if (ent.isFile()) {
            const ext = path.extname(ent.name).toLowerCase();
            if (binExts.has(ext)) continue;
            try {
              const st = fs.statSync(full);
              if (st.size > 1500000) continue;
              const lines = fs.readFileSync(full, "utf8").split(/\r?\n/);
              const rel = path.relative(resolvedRoot, full).replace(/\\/g, "/");
              for (let i = 0; i < lines.length; i++) {
                const l = lines[i];
                const ok = re ? re.test(l) : l.toLowerCase().includes(qLow);
                if (ok) {
                  hits.push(`${rel}:${i + 1} | ${l.trim().slice(0, 160)}`);
                  if (hits.length >= maxResults) break;
                }
              }
            } catch {}
          }
        }
      };
      if (fs.statSync(resolvedRoot).isFile()) {
        const lines = fs.readFileSync(resolvedRoot, "utf8").split(/\r?\n/);
        for (let i = 0; i < lines.length && hits.length < maxResults; i++) {
          const l = lines[i];
          if (re ? re.test(l) : l.toLowerCase().includes(qLow)) {
            hits.push(`${path.basename(resolvedRoot)}:${i + 1} | ${l.trim().slice(0, 160)}`);
          }
        }
      } else {
        walk(resolvedRoot);
      }
      if (hits.length === 0) return { success: true, output: `No matches for '${query}' under ${resolvedRoot}` };
      return { success: true, output: `Found ${hits.length} match(es):\n` + hits.join("\n") };
    } catch (e) {
      return { success: false, output: `grep_search error: ${e.message}` };
    }
  }

  return { success: false, output: `Unsupported action: ${action}` };
}

function mapKeysToSendKeys(keys) {
  const mods = { ctrl: "^", control: "^", alt: "%", shift: "+" };
  const special = {
    enter: "{ENTER}", return: "{ENTER}", esc: "{ESC}", escape: "{ESC}",
    tab: "{TAB}", backspace: "{BS}", delete: "{DEL}", up: "{UP}",
    down: "{DOWN}", left: "{LEFT}", right: "{RIGHT}", home: "{HOME}", end: "{END}",
  };
  let prefix = "";
  let main = "";
  for (const raw of keys) {
    const k = String(raw).toLowerCase();
    if (mods[k]) prefix += mods[k];
    else if (special[k]) main += special[k];
    else main += k;
  }
  return prefix + main;
}

function connectLoop() {
  console.log(`[Windows Node] Connecting to ${cfg.relay} as '${cfg.name}'...`);
  const ws = new WebSocket(cfg.relay, { maxPayload: 16 * 1024 * 1024 });
  let streamTimer = null;

  ws.on("open", () => {
    ws.send(JSON.stringify({
      type: "auth",
      role: "node",
      token: cfg.token,
      node_id: cfg.name,
      name: cfg.label,
      os: `Windows ${os.release()}`,
      has_screen: true,
      width: screenW,
      height: screenH,
      capabilities: ["shell_exec", "screenshot", "click", "type", "hotkey", "scroll", "file_read", "file_write", "file_edit", "file_delete", "grep_search"],
      lan_urls: lanDirectUrls,
    }));
  });

  ws.on("message", async (rawBuf) => {
    let msg;
    try { msg = JSON.parse(rawBuf.toString("utf8")); } catch { return; }

    if (msg.type === "auth_ok") {
      console.log(`[Windows Node] Online! Ready (H264=${h264Streamer.isAvailable() ? h264Streamer.encoder : "fallback-JPEG"}, P2P=${p2pManager.isAvailable() ? "WebRTC-UDP" : "relay-only"}).`);
      const pumpFrames = async () => {
        while (ws.readyState === 1) {
          if (streaming && !useH264Stream) {
            if (ws.bufferedAmount > 98304) {
              await new Promise((r) => setTimeout(r, 80));
              continue;
            }
            const t0 = Date.now();
            try {
              const cap = await screenStreamer.capture(1440, 72);
              if (ws.readyState === 1 && streaming && !useH264Stream) {
                ws.send(JSON.stringify({
                  type: "frame",
                  node_id: cfg.name,
                  width: cap.width,
                  height: cap.height,
                  ts: Date.now(),
                  image_b64: cap.b64,
                }));
              }
            } catch (e) {
              if (e.message !== "Capture busy") {
                console.error("[Windows Node] Stream error:", e.message);
              }
            }
            const elapsed = Date.now() - t0;
            const targetInterval = Math.max(80, Math.round(1000 / Math.min(streamFps, 12)));
            await new Promise((r) => setTimeout(r, Math.max(15, targetInterval - elapsed)));
          } else {
            await new Promise((r) => setTimeout(r, 180));
          }
        }
      };
      pumpFrames();
    } else if (msg.type === "auth_error") {
      console.error("[Windows Node] Auth failed:", msg.message);
    } else if (msg.type === "rpc") {
      const res = await executeRpc(msg.action, msg.params || {});
      if (ws.readyState === 1) {
        ws.send(JSON.stringify({ type: "rpc_result", req_id: msg.req_id, ...res }));
      }
    } else if (msg.type === "stream_start") {
      const wantCodec = String(msg.codec || "h264").toLowerCase();
      const quality = String(msg.quality || "hd").toLowerCase();
      streaming = true;
      if (wantCodec === "h264" && h264Streamer.isAvailable()) {
        useH264Stream = h264Streamer.start(ws, Number(msg.fps || 60), quality);
      } else {
        useH264Stream = false;
        streamFps = Math.max(8, Math.min(12, Number(msg.fps || 10)));
        console.log(`[Windows Node] HD JPEG stream started (${streamFps} fps)`);
      }
    } else if (msg.type === "stream_stop") {
      streaming = false;
      useH264Stream = false;
      if (!p2pManager.hasActivePeers()) {
        h264Streamer.stop();
      }
      console.log("[Windows Node] Relay screen stream paused");
    } else if (msg.type === "rtc_offer" && msg.ctrl_id && msg.sdp) {
      p2pManager.handleOffer(ws, msg.ctrl_id, msg.sdp, String(msg.quality || "hd"));
    } else if (msg.type === "rtc_ice" && msg.ctrl_id && msg.candidate) {
      p2pManager.handleIce(msg.ctrl_id, msg);
    } else if (msg.type === "rtc_close" && msg.ctrl_id) {
      p2pManager.closePeer(msg.ctrl_id);
    }
  });

  ws.on("close", () => {
    streaming = false;
    useH264Stream = false;
    p2pManager.closeAll();
    h264Streamer.stop();
    if (streamTimer) clearInterval(streamTimer);
    console.log("[Windows Node] Disconnected. Reconnecting in 4s...");
    setTimeout(connectLoop, 4000);
  });

  ws.on("error", (err) => {
    console.error("[Windows Node] Error:", err.message);
  });
}

connectLoop();
