#!/usr/bin/env python3
"""
PocketForge Remote Relay Hub (Linux Cloud Server)
=================================================
1. Acts as a secure WebSocket Relay between your Android PocketForge app and home PCs
   (home PCs connect OUTBOUND, so no router port-forwarding or home public IP is needed).
2. Also registers THIS Linux cloud server itself as a built-in controllable node (`cloud-linux`),
   supporting remote shell execution and file read/write.

Usage:
  pip install websockets
  python3 relay_server.py --host 0.0.0.0 --port 8765 --token YOUR_SECRET_TOKEN --name cloud-linux
"""

import argparse
import asyncio
import json
import os
import platform
import subprocess
import time
from typing import Dict, Set

import websockets
from websockets.server import WebSocketServerProtocol


class PocketForgeRelayHub:
    def __init__(self, token: str, self_node_id: str):
        self.token = token
        self.self_node_id = self_node_id
        self.controllers: Set[WebSocketServerProtocol] = set()
        self.nodes: Dict[str, dict] = {}  # node_id -> {ws, info}
        self.pending_rpc: Dict[str, WebSocketServerProtocol] = {}  # req_id -> controller_ws
        self.stream_subscribers: Dict[str, Set[WebSocketServerProtocol]] = {}  # node_id -> set(controller_ws)

    def build_node_list(self) -> list:
        result = [
            {
                "node_id": self.self_node_id,
                "name": f"云服务器 ({self.self_node_id})",
                "os": f"Linux ({platform.machine()})",
                "has_screen": False,
                "width": 0,
                "height": 0,
                "capabilities": ["shell_exec", "file_read", "file_write"],
                "online": True,
                "connected_at": int(time.time() * 1000),
            }
        ]
        for nid, entry in self.nodes.items():
            info = dict(entry["info"])
            info["node_id"] = nid
            info["online"] = True
            result.append(info)
        return result

    async def broadcast_nodes(self):
        payload = json.dumps({"type": "nodes_update", "nodes": self.build_node_list()}, ensure_ascii=False)
        dead = []
        for ws in list(self.controllers):
            try:
                await ws.send(payload)
            except Exception:
                dead.append(ws)
        for ws in dead:
            self.controllers.discard(ws)

    async def execute_local_cloud_rpc(self, action: str, params: dict) -> dict:
        if action == "shell_exec":
            cmd = str(params.get("command", "")).strip()
            timeout = min(int(params.get("timeout_sec", 30)), 120)
            if not cmd:
                return {"success": False, "output": "Missing command"}
            try:
                proc = await asyncio.create_subprocess_shell(
                    cmd,
                    stdout=asyncio.subprocess.PIPE,
                    stderr=asyncio.subprocess.STDOUT,
                )
                stdout, _ = await asyncio.wait_for(proc.communicate(), timeout=timeout)
                text = stdout.decode("utf-8", errors="replace")
                return {
                    "success": proc.returncode == 0,
                    "exit_code": proc.returncode,
                    "output": text[:16000],
                }
            except asyncio.TimeoutError:
                return {"success": False, "output": f"Command timed out after {timeout}s"}
            except Exception as e:
                return {"success": False, "output": f"Exec error: {e}"}

        if action == "file_read":
            path = str(params.get("path", "")).strip()
            if not path or not os.path.isfile(path):
                return {"success": False, "output": f"File not found: {path}"}
            try:
                with open(path, "r", encoding="utf-8", errors="replace") as f:
                    content = f.read(16000)
                return {"success": True, "output": content}
            except Exception as e:
                return {"success": False, "output": str(e)}

        if action == "file_write":
            path = str(params.get("path", "")).strip()
            content = str(params.get("content", ""))
            if not path:
                return {"success": False, "output": "Missing path"}
            try:
                os.makedirs(os.path.dirname(os.path.abspath(path)), exist_ok=True)
                with open(path, "w", encoding="utf-8") as f:
                    f.write(content)
                return {"success": True, "output": f"Wrote {len(content)} chars to {path}"}
            except Exception as e:
                return {"success": False, "output": str(e)}

        return {"success": False, "output": f"Unsupported action on Linux cloud node: {action}"}

    async def handle_connection(self, ws: WebSocketServerProtocol):
        role = None
        node_id = None
        try:
            raw_hello = await asyncio.wait_for(ws.recv(), timeout=15)
            hello = json.loads(raw_hello)
            if hello.get("type") != "auth" or hello.get("token") != self.token:
                await ws.send(json.dumps({"type": "auth_error", "message": "Invalid token"}))
                await ws.close(code=4001, reason="Unauthorized")
                return

            role = hello.get("role", "controller")
            if role == "node":
                node_id = str(hello.get("node_id") or f"node_{int(time.time()) % 10000}").strip()
                info = {
                    "name": hello.get("name") or node_id,
                    "os": hello.get("os") or "Desktop",
                    "has_screen": bool(hello.get("has_screen", True)),
                    "width": int(hello.get("width", 1920)),
                    "height": int(hello.get("height", 1080)),
                    "capabilities": hello.get("capabilities") or ["shell_exec", "screenshot", "click", "type", "hotkey", "scroll"],
                    "connected_at": int(time.time() * 1000),
                }
                self.nodes[node_id] = {"ws": ws, "info": info}
                await ws.send(json.dumps({"type": "auth_ok", "role": "node", "node_id": node_id}))
                print(f"[Relay] Node connected: {node_id} ({info['os']}, {info['width']}x{info['height']})")
                await self.broadcast_nodes()

                async for raw in ws:
                    msg = json.loads(raw)
                    mtype = msg.get("type")
                    if mtype == "rpc_result":
                        req_id = msg.get("req_id")
                        ctrl_ws = self.pending_rpc.pop(req_id, None)
                        if ctrl_ws is not None:
                            try:
                                await ctrl_ws.send(raw)
                            except Exception:
                                pass
                    elif mtype == "frame":
                        subs = self.stream_subscribers.get(node_id, set())
                        if subs:
                            dead = []
                            for cws in list(subs):
                                try:
                                    await cws.send(raw)
                                except Exception:
                                    dead.append(cws)
                            for cws in dead:
                                subs.discard(cws)
                    elif mtype == "ping":
                        await ws.send(json.dumps({"type": "pong"}))
            else:
                self.controllers.add(ws)
                await ws.send(json.dumps({"type": "auth_ok", "role": "controller", "nodes": self.build_node_list()}, ensure_ascii=False))
                print(f"[Relay] Controller connected (total={len(self.controllers)})")

                async for raw in ws:
                    msg = json.loads(raw)
                    mtype = msg.get("type")
                    if mtype == "list_nodes":
                        await ws.send(json.dumps({"type": "nodes_update", "nodes": self.build_node_list()}, ensure_ascii=False))
                    elif mtype == "rpc":
                        req_id = msg.get("req_id")
                        target = msg.get("node_id")
                        action = msg.get("action")
                        params = msg.get("params") or {}
                        if target == self.self_node_id:
                            res = await self.execute_local_cloud_rpc(action, params)
                            await ws.send(json.dumps({"type": "rpc_result", "req_id": req_id, **res}, ensure_ascii=False))
                        elif target in self.nodes:
                            self.pending_rpc[req_id] = ws
                            await self.nodes[target]["ws"].send(raw)
                        else:
                            await ws.send(json.dumps({
                                "type": "rpc_result",
                                "req_id": req_id,
                                "success": False,
                                "output": f"Target node offline or not found: {target}",
                            }, ensure_ascii=False))
                    elif mtype == "stream_subscribe":
                        target = msg.get("node_id")
                        fps = int(msg.get("fps", 4))
                        # Unsubscribe this controller from previous streams
                        for nid, subs in list(self.stream_subscribers.items()):
                            if ws in subs:
                                subs.discard(ws)
                                if not subs and nid in self.nodes:
                                    try:
                                        await self.nodes[nid]["ws"].send(json.dumps({"type": "stream_stop"}))
                                    except Exception:
                                        pass
                        if target and target in self.nodes:
                            self.stream_subscribers.setdefault(target, set()).add(ws)
                            await self.nodes[target]["ws"].send(json.dumps({"type": "stream_start", "fps": fps}))
                    elif mtype == "ping":
                        await ws.send(json.dumps({"type": "pong"}))
        except Exception as e:
            print(f"[Relay] Connection closed ({role}/{node_id}): {e}")
        finally:
            if role == "node" and node_id and node_id in self.nodes and self.nodes[node_id]["ws"] is ws:
                del self.nodes[node_id]
                self.stream_subscribers.pop(node_id, None)
                print(f"[Relay] Node disconnected: {node_id}")
                await self.broadcast_nodes()
            elif role == "controller":
                self.controllers.discard(ws)
                for nid, subs in list(self.stream_subscribers.items()):
                    if ws in subs:
                        subs.discard(ws)
                        if not subs and nid in self.nodes:
                            try:
                                await self.nodes[nid]["ws"].send(json.dumps({"type": "stream_stop"}))
                            except Exception:
                                pass


async def main():
    parser = argparse.ArgumentParser(description="PocketForge Cloud Relay Hub")
    parser.add_argument("--host", default="0.0.0.0")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--token", required=True, help="Shared secret token for auth")
    parser.add_argument("--name", default="cloud-linux", help="Node ID for this cloud server")
    args = parser.parse_args()

    hub = PocketForgeRelayHub(token=args.token, self_node_id=args.name)
    print(f"PocketForge Relay Hub listening on ws://{args.host}:{args.port} (self node: {args.name})")
    async with websockets.serve(hub.handle_connection, args.host, args.port, max_size=16 * 1024 * 1024):
        await asyncio.Future()


if __name__ == "__main__":
    asyncio.run(main())
