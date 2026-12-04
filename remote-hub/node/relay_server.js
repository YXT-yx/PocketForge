#!/usr/bin/env node
/**
 * PocketForge Cloud Relay Hub (Node.js - Linux Cloud Server)
 * ==========================================================
 * Zero Python needed. Only requires `npm install` (`ws`).
 *
 * Usage:
 *   npm install
 *   node relay_server.js --port 8765 --token YOUR_SECRET_TOKEN --name cloud-linux
 */

const { WebSocketServer } = require("ws");
const { exec } = require("child_process");
const fs = require("fs");
const os = require("os");
const path = require("path");

function parseArgs(argv) {
  const args = { host: "0.0.0.0", port: 8765, token: "", name: "cloud-linux" };
  for (let i = 2; i < argv.length; i++) {
    const k = argv[i];
    const v = argv[i + 1];
    if (k === "--host" && v) { args.host = v; i++; }
    else if (k === "--port" && v) { args.port = parseInt(v, 10) || 8765; i++; }
    else if (k === "--token" && v) { args.token = v; i++; }
    else if (k === "--name" && v) { args.name = v; i++; }
  }
  if (!args.token) {
    console.error("Error: --token is required. Example: node relay_server.js --port 8765 --token mysecret");
    process.exit(1);
  }
  return args;
}

const cfg = parseArgs(process.argv);
const controllers = new Set();
const nodes = new Map(); // node_id -> { ws, info }
const pendingRpc = new Map(); // req_id -> controllerWs
const streamSubscribers = new Map(); // node_id -> Set<controllerWs>
const h264ConfigCache = new Map(); // node_id -> Buffer (latest SPS/PPS binary packet)

function buildNodeList() {
  const list = [
    {
      node_id: cfg.name,
      name: `云服务器 (${cfg.name})`,
      os: `${os.type()} (${os.arch()})`,
      has_screen: false,
      width: 0,
      height: 0,
      capabilities: ["shell_exec", "file_read", "file_write"],
      online: true,
      connected_at: Date.now(),
    },
  ];
  for (const [nid, entry] of nodes.entries()) {
    list.push({ ...entry.info, node_id: nid, online: true });
  }
  return list;
}

function broadcastNodes() {
  const payload = JSON.stringify({ type: "nodes_update", nodes: buildNodeList() });
  for (const ws of controllers) {
    if (ws.readyState === 1) ws.send(payload);
  }
}

function execLocalCloudRpc(action, params) {
  return new Promise((resolve) => {
    if (action === "shell_exec") {
      const cmd = String(params.command || "").trim();
      const timeoutMs = Math.min(Number(params.timeout_sec || 30), 120) * 1000;
      if (!cmd) return resolve({ success: false, output: "Missing command" });
      exec(cmd, { timeout: timeoutMs, maxBuffer: 4 * 1024 * 1024 }, (err, stdout, stderr) => {
        const text = `${stdout || ""}${stderr ? "\n" + stderr : ""}`.slice(0, 16000);
        resolve({ success: !err, exit_code: err ? err.code || 1 : 0, output: text || (err ? err.message : "OK") });
      });
      return;
    }
    if (action === "file_read") {
      const p = String(params.path || "").trim();
      try {
        const text = fs.readFileSync(p, "utf8").slice(0, 16000);
        return resolve({ success: true, output: text });
      } catch (e) {
        return resolve({ success: false, output: String(e.message || e) });
      }
    }
    if (action === "file_write") {
      const p = String(params.path || "").trim();
      const content = String(params.content || "");
      try {
        fs.mkdirSync(path.dirname(path.resolve(p)), { recursive: true });
        fs.writeFileSync(p, content, "utf8");
        return resolve({ success: true, output: `Wrote ${content.length} chars to ${p}` });
      } catch (e) {
        return resolve({ success: false, output: String(e.message || e) });
      }
    }
    resolve({ success: false, output: `Unsupported action on cloud node: ${action}` });
  });
}

function unsubscribeController(ws) {
  for (const [nid, subs] of streamSubscribers.entries()) {
    if (subs.has(ws)) {
      subs.delete(ws);
      if (subs.size === 0 && nodes.has(nid)) {
        const nws = nodes.get(nid).ws;
        if (nws.readyState === 1) nws.send(JSON.stringify({ type: "stream_stop" }));
      }
    }
  }
}

const wss = new WebSocketServer({ host: cfg.host, port: cfg.port, maxPayload: 16 * 1024 * 1024 });
console.log(`[PocketForge Relay] Listening on ws://${cfg.host}:${cfg.port} (cloud node: ${cfg.name})`);

let nextCtrlSeq = 1;
const controllerById = new Map(); // ctrlId -> ws
const controllerRtcNode = new Map(); // ctrlId -> nodeId

wss.on("connection", (ws) => {
  let authed = false;
  let role = null;
  let nodeId = null;
  let ctrlId = null;

  const authTimer = setTimeout(() => {
    if (!authed) ws.close(4001, "Auth timeout");
  }, 15000);

  ws.on("message", async (rawBuf, isBinary) => {
    // Fast-path: Zero-copy Binary H.264 NAL forwarding from Windows Node -> Subscribed Android Controllers
    // Packet format: [0x48 ('H'), flags(1B: 1=SPS/PPS, 2=IDR, 0=P), nodeIdLen(2B BE), nodeId(UTF-8), raw H.264 Annex-B bytes]
    if (isBinary) {
      if (!authed || role !== "node" || !nodeId) return;
      const buf = Buffer.isBuffer(rawBuf) ? rawBuf : Buffer.from(rawBuf);
      if (buf.length < 6 || buf[0] !== 0x48) return;
      const flags = buf[1];
      if ((flags & 0x01) !== 0) {
        h264ConfigCache.set(nodeId, buf);
      }
      const subs = streamSubscribers.get(nodeId);
      if (!subs || subs.size === 0) return;
      const isImportant = (flags & 0x03) !== 0; // SPS/PPS or IDR keyframe
      for (const cws of subs) {
        if (cws.readyState !== 1) continue;
        // Backpressure drop: skip P-frames if controller socket buffer > 256KB so latency NEVER builds up!
        if (!isImportant && cws.bufferedAmount > 262144) continue;
        cws.send(buf, { binary: true });
      }
      return;
    }

    const raw = rawBuf.toString("utf8");
    let msg;
    try { msg = JSON.parse(raw); } catch { return; }

    if (!authed) {
      clearTimeout(authTimer);
      if (msg.type !== "auth" || msg.token !== cfg.token) {
        ws.send(JSON.stringify({ type: "auth_error", message: "Invalid token" }));
        ws.close(4001, "Unauthorized");
        return;
      }
      authed = true;
      role = msg.role || "controller";
      if (role === "node") {
        nodeId = String(msg.node_id || `node_${Date.now() % 10000}`).trim();
        const info = {
          name: msg.name || nodeId,
          os: msg.os || "Windows",
          has_screen: msg.has_screen !== false,
          width: Number(msg.width || 1920),
          height: Number(msg.height || 1080),
          capabilities: msg.capabilities || ["shell_exec", "screenshot", "click", "type", "hotkey", "scroll"],
          lan_urls: Array.isArray(msg.lan_urls) ? msg.lan_urls : [],
          connected_at: Date.now(),
        };
        nodes.set(nodeId, { ws, info });
        ws.send(JSON.stringify({ type: "auth_ok", role: "node", node_id: nodeId }));
        console.log(`[Relay] Node online: ${nodeId} (${info.os}, ${info.width}x${info.height})`);
        broadcastNodes();
      } else {
        ctrlId = `ctrl_${nextCtrlSeq++}`;
        controllers.add(ws);
        controllerById.set(ctrlId, ws);
        ws.send(JSON.stringify({ type: "auth_ok", role: "controller", ctrl_id: ctrlId, nodes: buildNodeList() }));
        console.log(`[Relay] Controller connected: ${ctrlId} (total=${controllers.size})`);
      }
      return;
    }

    if (role === "node") {
      if (msg.type === "rpc_result" && msg.req_id) {
        const ctrl = pendingRpc.get(msg.req_id);
        pendingRpc.delete(msg.req_id);
        if (ctrl && ctrl.readyState === 1) ctrl.send(raw);
      } else if (msg.type === "frame") {
        const subs = streamSubscribers.get(nodeId);
        if (subs) {
          for (const cws of subs) {
            if (cws.readyState === 1) cws.send(raw);
          }
        }
      } else if (msg.type === "rtc_answer" || msg.type === "rtc_ice" || msg.type === "rtc_close") {
        const targetCtrl = controllerById.get(msg.ctrl_id);
        if (targetCtrl && targetCtrl.readyState === 1) {
          targetCtrl.send(JSON.stringify({ ...msg, node_id: nodeId }));
        }
      } else if (msg.type === "ping") {
        ws.send(JSON.stringify({ type: "pong" }));
      }
      return;
    }

    // Controller messages
    if (msg.type === "list_nodes") {
      ws.send(JSON.stringify({ type: "nodes_update", nodes: buildNodeList() }));
    } else if (msg.type === "rpc") {
      const target = msg.node_id;
      const reqId = msg.req_id;
      if (target === cfg.name) {
        const res = await execLocalCloudRpc(msg.action, msg.params || {});
        if (ws.readyState === 1) ws.send(JSON.stringify({ type: "rpc_result", req_id: reqId, ...res }));
      } else if (nodes.has(target)) {
        pendingRpc.set(reqId, ws);
        nodes.get(target).ws.send(raw);
      } else {
        ws.send(JSON.stringify({ type: "rpc_result", req_id: reqId, success: false, output: `Node offline: ${target}` }));
      }
    } else if (msg.type === "stream_subscribe") {
      const target = msg.node_id;
      const fps = Number(msg.fps || 60);
      const codec = String(msg.codec || "h264");
      const quality = String(msg.quality || "hd");
      const forceRestart = Boolean(msg.force_restart);
      const alreadyStreamingTarget = target && streamSubscribers.get(target)?.has(ws);
      if (alreadyStreamingTarget && !forceRestart) {
        const cachedCfg = h264ConfigCache.get(target);
        if (codec === "h264" && cachedCfg && ws.readyState === 1) {
          ws.send(cachedCfg, { binary: true });
        }
        return;
      }
      unsubscribeController(ws);
      if (target && nodes.has(target)) {
        if (!streamSubscribers.has(target)) streamSubscribers.set(target, new Set());
        const wasEmpty = streamSubscribers.get(target).size === 0;
        streamSubscribers.get(target).add(ws);
        const cachedCfg = h264ConfigCache.get(target);
        if (codec === "h264" && cachedCfg && !forceRestart && ws.readyState === 1) {
          ws.send(cachedCfg, { binary: true });
        }
        if (wasEmpty || forceRestart) {
          nodes.get(target).ws.send(JSON.stringify({ type: "stream_start", fps, codec, quality }));
        }
      }
    } else if (msg.type === "rtc_offer" || msg.type === "rtc_ice" || msg.type === "rtc_close") {
      const target = msg.node_id;
      if (target && nodes.has(target)) {
        if (msg.type === "rtc_offer") {
          controllerRtcNode.set(ctrlId, target);
        } else if (msg.type === "rtc_close") {
          controllerRtcNode.delete(ctrlId);
        }
        const nws = nodes.get(target).ws;
        if (nws.readyState === 1) {
          nws.send(JSON.stringify({ ...msg, ctrl_id: ctrlId }));
        }
      } else if (msg.type === "rtc_offer") {
        ws.send(JSON.stringify({ type: "rtc_close", node_id: target, reason: "node_offline" }));
      }
    } else if (msg.type === "ping") {
      ws.send(JSON.stringify({ type: "pong" }));
    }
  });

  ws.on("close", () => {
    clearTimeout(authTimer);
    if (role === "node" && nodeId && nodes.get(nodeId)?.ws === ws) {
      nodes.delete(nodeId);
      streamSubscribers.delete(nodeId);
      console.log(`[Relay] Node offline: ${nodeId}`);
      broadcastNodes();
    } else if (role === "controller") {
      controllers.delete(ws);
      if (ctrlId) {
        controllerById.delete(ctrlId);
        const rtcTarget = controllerRtcNode.get(ctrlId);
        controllerRtcNode.delete(ctrlId);
        if (rtcTarget && nodes.has(rtcTarget)) {
          const nws = nodes.get(rtcTarget).ws;
          if (nws.readyState === 1) {
            nws.send(JSON.stringify({ type: "rtc_close", ctrl_id: ctrlId }));
          }
        }
      }
      unsubscribeController(ws);
    }
  });
});
