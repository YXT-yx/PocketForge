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
const { execFile, execFileSync, spawn } = require("child_process");
const fs = require("fs");
const os = require("os");
const path = require("path");

function findFfmpegPath() {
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

  start(ws, fps = 30) {
    this.stop();
    if (!this.ffmpegBin) return false;
    // Steady 30fps @ 2.2Mbps CBR prevents cloud-relay bandwidth saturation & P-frame drop flicker
    const targetFps = Math.max(24, Math.min(30, Number(fps || 30)));
    const encArgs = this.encoder === "h264_nvenc"
      ? ["-c:v", "h264_nvenc", "-preset", "p1", "-tune", "ull", "-rc", "cbr", "-b:v", "2200k", "-maxrate", "2500k", "-bufsize", "1200k", "-g", String(targetFps), "-bf", "0", "-zerolatency", "1", "-profile:v", "baseline"]
      : this.encoder === "h264_qsv"
        ? ["-c:v", "h264_qsv", "-preset", "veryfast", "-b:v", "2200k", "-maxrate", "2500k", "-bufsize", "1200k", "-g", String(targetFps), "-bf", "0"]
        : ["-c:v", "libx264", "-preset", "ultrafast", "-tune", "zerolatency", "-b:v", "2200k", "-maxrate", "2500k", "-bufsize", "1200k", "-g", String(targetFps), "-bf", "0", "-profile:v", "baseline", "-x264-params", `repeat-headers=1:annexb=1:keyint=${targetFps}:min-keyint=${targetFps}:scenecut=0:slices=1:sliced-threads=0`];

    const args = [
      "-hide_banner", "-loglevel", "error",
      "-f", "gdigrab", "-framerate", String(targetFps), "-draw_mouse", "1", "-i", "desktop",
      "-vf", "scale='min(1920,iw)':-2:flags=fast_bilinear,format=yuv420p",
      ...encArgs,
      "-f", "h264", "pipe:1",
    ];

    console.log(`[H264] Starting ${this.encoder} @ ${targetFps}fps -> binary WebSocket`);
    this.buf = Buffer.alloc(0);
    this.spsPpsAcc = [];
    this.sentFirstIdr = false;
    this.proc = spawn(this.ffmpegBin, args, { stdio: ["ignore", "pipe", "pipe"] });

    this.proc.stderr.on("data", (d) => {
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

    this.proc.stdout.on("data", (chunk) => {
      if (!ws || ws.readyState !== 1) return;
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
            ws.send(this.packBinaryNal(0x01, cfg), { binary: true });
          }
        } else {
          if (this.spsPpsAcc.length > 0) {
            const cfg = Buffer.concat(this.spsPpsAcc);
            this.spsPpsAcc = [];
            ws.send(this.packBinaryNal(0x01, cfg), { binary: true });
          }
          const isIdr = nalType === 5;
          if (isIdr && !this.sentFirstIdr) {
            this.sentFirstIdr = true;
            console.log(`[H264] First IDR keyframe streamed (${nal.length} bytes)!`);
          }
          if (!isIdr && ws.bufferedAmount > 262144) continue;
          ws.send(this.packBinaryNal(isIdr ? 0x02 : 0x00, nal), { binary: true });
        }
      }
    });

    this.proc.on("exit", (code) => {
      console.log(`[H264] Streamer stopped (code=${code})`);
      this.proc = null;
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
let screenW = 1920;
let screenH = 1080;
let activeWs = null;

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
    // MOUSEEVENTF_ABSOLUTE (0..65535) is 100% immune to 2K/4K resolution & Windows DPI scaling!
    const absX = Math.round(nx * 65535);
    const absY = Math.round(ny * 65535);
    const downFlag = button === "right" ? "0x0008" : "0x0002";
    const upFlag = button === "right" ? "0x0010" : "0x0004";
    const ps = `
Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;
public class PFMouseAbs {
  [DllImport("user32.dll")] public static extern void mouse_event(uint dwFlags, uint dx, uint dy, int dwData, UIntPtr dwExtraInfo);
}
"@
[PFMouseAbs]::mouse_event(0x8001, ${absX}, ${absY}, 0, [UIntPtr]::Zero)
Start-Sleep -Milliseconds 15
for ($i = 0; $i -lt ${clicks}; $i++) {
  [PFMouseAbs]::mouse_event(${downFlag}, 0, 0, 0, [UIntPtr]::Zero)
  Start-Sleep -Milliseconds 30
  [PFMouseAbs]::mouse_event(${upFlag}, 0, 0, 0, [UIntPtr]::Zero)
  Start-Sleep -Milliseconds 50
}
`;
    const res = await runPowerShell(ps, 8000);
    return { success: res.ok, output: res.ok ? `Clicked (${(nx * 100).toFixed(1)}%, ${(ny * 100).toFixed(1)}%) [${button} x${clicks}]` : res.stderr || res.err };
  }

  if (action === "scroll") {
    const amount = Number(params.amount || -360);
    const ps = `
Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;
public class PFScroll {
  [DllImport("user32.dll")] public static extern void mouse_event(uint dwFlags, uint dx, uint dy, int dwData, UIntPtr dwExtraInfo);
}
"@
[PFScroll]::mouse_event(0x0800, 0, 0, ${amount}, [UIntPtr]::Zero)
`;
    const res = await runPowerShell(ps, 8000);
    return { success: res.ok, output: res.ok ? `Scrolled ${amount}` : res.stderr || res.err };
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
      capabilities: ["shell_exec", "screenshot", "click", "type", "hotkey", "scroll"],
    }));
  });

  ws.on("message", async (rawBuf) => {
    let msg;
    try { msg = JSON.parse(rawBuf.toString("utf8")); } catch { return; }

    if (msg.type === "auth_ok") {
      console.log(`[Windows Node] Online! Ready (H264=${h264Streamer.isAvailable() ? h264Streamer.encoder : "fallback-JPEG"}).`);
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
      streaming = true;
      if (wantCodec === "h264" && h264Streamer.isAvailable()) {
        useH264Stream = h264Streamer.start(ws, Number(msg.fps || 60));
      } else {
        useH264Stream = false;
        streamFps = Math.max(8, Math.min(12, Number(msg.fps || 10)));
        console.log(`[Windows Node] HD JPEG stream started (${streamFps} fps)`);
      }
    } else if (msg.type === "stream_stop") {
      streaming = false;
      useH264Stream = false;
      h264Streamer.stop();
      console.log("[Windows Node] Screen stream paused");
    }
  });

  ws.on("close", () => {
    streaming = false;
    useH264Stream = false;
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
