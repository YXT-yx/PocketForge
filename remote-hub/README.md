# PocketForge 多端设备互联中枢 (Remote Hub)

提供 **Node.js (`npm`，推荐，零 Python 依赖)** 与 **Python (`pip`)** 两套完全互通的实现：
- 家里 Windows 主机**主动出站**连你的 Linux 云服务器，无需家里公网 IP 或路由器端口映射；
- 手机端虚拟屏实时查看并点控家里电脑桌面；
- PocketForge AI 自动获得远程 PowerShell / Bash / 截屏 / 键鼠操控工具。

---

## 推荐方式：纯 Node.js（只需 `npm`，免 Python）

把 `remote-hub/node/` 文件夹分别放到 **Linux 云服务器** 和 **家里 Windows 主机**：

### 第 1 步：Linux 云服务器（启动中枢 + 注册云端节点）
```bash
cd remote-hub/node
npm install
node relay_server.js --port 8765 --token 你的自定义密钥 --name cloud-linux
```
*(云服务器安全组放行 TCP `8765` 端口；可用 `pm2 start relay_server.js -- --port 8765 --token ...` 后台常驻。)*

### 第 2 步：家里 Windows 主机（连接云中枢）
```powershell
cd remote-hub\node
npm install
node windows_node.js --relay ws://你的云服务器IP:8765 --token 你的自定义密钥 --name home-pc
```
*(自动调用 Windows 内置 PowerShell/.NET 截屏与键鼠控制，零 `node-gyp` 编译。)*

### 第 3 步：手机端 PocketForge
打开 **设置 → 多端设备互联**，填入 `ws://你的云服务器IP:8765` 和相同的密钥，点 **「保存并连接中枢」** 即可。
