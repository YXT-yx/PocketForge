#!/usr/bin/env python3
"""
PocketForge Windows Desktop Node (Home PC)
==========================================
Connects OUTBOUND to your Linux Cloud Relay Hub (no home public IP or port-forwarding required).
Streams live compressed desktop frames to your phone's Virtual Screen on demand, and lets
PocketForge AI execute PowerShell, inspect screenshots, click, scroll, type, and press hotkeys.

Usage:
  pip install websockets mss pillow pyautogui
  python windows_node.py --relay ws://YOUR_CLOUD_IP:8765 --token YOUR_SECRET_TOKEN --name home-pc
"""

import argparse
import asyncio
import base64
import io
import json
import os
import platform
import subprocess
import time

import mss
import pyautogui
import websockets
from PIL import Image

pyautogui.FAILSAFE = False


class WindowsDesktopNode:
    def __init__(self, relay_url: str, token: str, node_id: str, display_name: str):
        self.relay_url = relay_url
        self.token = token
        self.node_id = node_id
        self.display_name = display_name
        self.streaming = False
        self.stream_fps = 4
        self.screen_w, self.screen_h = pyautogui.size()

    def capture_jpeg_b64(self, max_width: int = 1280, quality: int = 62) -> tuple[str, int, int]:
        with mss.mss() as sct:
            monitor = sct.monitors[1]
            raw = sct.grab(monitor)
            img = Image.frombytes("RGB", raw.size, raw.bgra, "raw", "BGRX")
            self.screen_w, self.screen_h = raw.width, raw.height
            if img.width > max_width:
                ratio = max_width / float(img.width)
                img = img.resize((max_width, int(img.height * ratio)), Image.Resampling.LANCZOS)
            buf = io.BytesIO()
            img.save(buf, format="JPEG", quality=quality, optimize=True)
            b64 = base64.b64encode(buf.getvalue()).decode("ascii")
            return b64, self.screen_w, self.screen_h

    async def execute_rpc(self, action: str, params: dict) -> dict:
        if action == "screenshot":
            try:
                b64, w, h = await asyncio.to_thread(self.capture_jpeg_b64, 1280, 70)
                return {"success": True, "image_b64": b64, "width": w, "height": h, "output": f"Captured {w}x{h} screenshot"}
            except Exception as e:
                return {"success": False, "output": f"Screenshot failed: {e}"}

        if action == "click":
            try:
                nx = float(params.get("x", 0.5))
                ny = float(params.get("y", 0.5))
                button = str(params.get("button", "left")).lower()
                clicks = int(params.get("clicks", 1))
                px = int(max(0.0, min(1.0, nx)) * self.screen_w)
                py = int(max(0.0, min(1.0, ny)) * self.screen_h)
                await asyncio.to_thread(pyautogui.click, x=px, y=py, clicks=clicks, button=button)
                return {"success": True, "output": f"Clicked ({px}, {py}) [{button} x{clicks}]"}
            except Exception as e:
                return {"success": False, "output": f"Click failed: {e}"}

        if action == "type":
            try:
                text = str(params.get("text", ""))
                press_enter = bool(params.get("press_enter", False))
                if text:
                    # Use clipboard paste for full Unicode/Chinese support on Windows
                    await asyncio.to_thread(self._paste_unicode_text, text)
                if press_enter:
                    await asyncio.to_thread(pyautogui.press, "enter")
                return {"success": True, "output": f"Typed {len(text)} chars"}
            except Exception as e:
                return {"success": False, "output": f"Type failed: {e}"}

        if action == "hotkey":
            try:
                keys = params.get("keys") or []
                if isinstance(keys, str):
                    keys = [k.strip() for k in keys.split("+") if k.strip()]
                if not keys:
                    return {"success": False, "output": "Missing keys"}
                await asyncio.to_thread(pyautogui.hotkey, *keys)
                return {"success": True, "output": f"Pressed hotkey: {'+'.join(keys)}"}
            except Exception as e:
                return {"success": False, "output": f"Hotkey failed: {e}"}

        if action == "scroll":
            try:
                amount = int(params.get("amount", -300))
                await asyncio.to_thread(pyautogui.scroll, amount)
                return {"success": True, "output": f"Scrolled {amount}"}
            except Exception as e:
                return {"success": False, "output": f"Scroll failed: {e}"}

        if action == "shell_exec":
            cmd = str(params.get("command", "")).strip()
            timeout = min(int(params.get("timeout_sec", 30)), 120)
            if not cmd:
                return {"success": False, "output": "Missing command"}
            try:
                proc = await asyncio.create_subprocess_exec(
                    "powershell", "-NoProfile", "-Command", cmd,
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
                return {"success": False, "output": f"PowerShell timed out after {timeout}s"}
            except Exception as e:
                return {"success": False, "output": f"PowerShell error: {e}"}

        return {"success": False, "output": f"Unsupported action: {action}"}

    @staticmethod
    def _paste_unicode_text(text: str):
        try:
            import tkinter as tk
            r = tk.Tk()
            r.withdraw()
            r.clipboard_clear()
            r.clipboard_append(text)
            r.update()
            r.destroy()
            pyautogui.hotkey("ctrl", "v")
        except Exception:
            pyautogui.write(text, interval=0.02)

    async def stream_loop(self, ws):
        while True:
            if self.streaming:
                try:
                    b64, w, h = await asyncio.to_thread(self.capture_jpeg_b64, 960, 52)
                    await ws.send(json.dumps({
                        "type": "frame",
                        "node_id": self.node_id,
                        "width": w,
                        "height": h,
                        "ts": int(time.time() * 1000),
                        "image_b64": b64,
                    }))
                except Exception as e:
                    print(f"[Node] Frame stream error: {e}")
                    self.streaming = False
                await asyncio.sleep(1.0 / max(1, min(self.stream_fps, 10)))
            else:
                await asyncio.sleep(0.25)

    async def run_forever(self):
        while True:
            try:
                print(f"[Node] Connecting to {self.relay_url} as '{self.node_id}'...")
                async with websockets.connect(self.relay_url, max_size=16 * 1024 * 1024, ping_interval=20) as ws:
                    await ws.send(json.dumps({
                        "type": "auth",
                        "role": "node",
                        "token": self.token,
                        "node_id": self.node_id,
                        "name": self.display_name,
                        "os": f"Windows {platform.release()}",
                        "has_screen": True,
                        "width": self.screen_w,
                        "height": self.screen_h,
                        "capabilities": ["shell_exec", "screenshot", "click", "type", "hotkey", "scroll"],
                    }, ensure_ascii=False))
                    auth_resp = json.loads(await asyncio.wait_for(ws.recv(), timeout=10))
                    if auth_resp.get("type") != "auth_ok":
                        print(f"[Node] Auth failed: {auth_resp}")
                        await asyncio.sleep(5)
                        continue

                    print(f"[Node] Online! Resolution={self.screen_w}x{self.screen_h}")
                    stream_task = asyncio.create_task(self.stream_loop(ws))
                    try:
                        async for raw in ws:
                            msg = json.loads(raw)
                            mtype = msg.get("type")
                            if mtype == "rpc":
                                req_id = msg.get("req_id")
                                res = await self.execute_rpc(msg.get("action"), msg.get("params") or {})
                                await ws.send(json.dumps({"type": "rpc_result", "req_id": req_id, **res}, ensure_ascii=False))
                            elif mtype == "stream_start":
                                self.stream_fps = int(msg.get("fps", 4))
                                self.streaming = True
                                print(f"[Node] Screen stream started ({self.stream_fps} fps)")
                            elif mtype == "stream_stop":
                                self.streaming = False
                                print("[Node] Screen stream paused (no active viewers)")
                    finally:
                        self.streaming = False
                        stream_task.cancel()
            except Exception as e:
                print(f"[Node] Disconnected: {e}. Reconnecting in 4s...")
                await asyncio.sleep(4)


def main():
    parser = argparse.ArgumentParser(description="PocketForge Windows Desktop Node")
    parser.add_argument("--relay", required=True, help="Relay WebSocket URL, e.g. ws://1.2.3.4:8765")
    parser.add_argument("--token", required=True, help="Shared secret token")
    parser.add_argument("--name", default="home-pc", help="Node ID")
    parser.add_argument("--label", default="家里电脑 (Windows)", help="Display name shown on phone")
    args = parser.parse_args()

    node = WindowsDesktopNode(args.relay, args.token, args.name, args.label)
    asyncio.run(node.run_forever())


if __name__ == "__main__":
    main()
