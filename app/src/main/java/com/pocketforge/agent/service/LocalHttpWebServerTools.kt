package com.pocketforge.agent.service

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import com.pocketforge.core.common.RiskLevel
import com.pocketforge.core.common.SubAgentRole
import com.pocketforge.core.common.WorkspaceManager
import com.pocketforge.core.runtime.AgentTool
import com.pocketforge.core.runtime.ToolExecutionContext
import com.pocketforge.core.runtime.ToolOutput
import com.pocketforge.core.runtime.buildToolSchema
import com.pocketforge.core.runtime.optBoolean
import com.pocketforge.core.runtime.optInt
import com.pocketforge.core.runtime.optString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Pure-Kotlin Built-In Local HTTP/1.1 Web Server for Loom.
 * Allows the AI Agent to write HTML5 / CSS / JS / Three.js 3D animations / interactive web apps
 * and serve them instantly on `http://127.0.0.1:PORT` (and LAN Wi-Fi IP) with full CORS & MIME support —
 * NO Linux container and NO APK compilation required!
 */
object LocalHttpWebServerManager {

    private data class RunningServer(
        val port: Int,
        val rootDir: File,
        val entryFile: String,
        val serverSocket: ServerSocket,
        val acceptJob: Job
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val servers = ConcurrentHashMap<Int, RunningServer>()

    private fun guessMime(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
        "html", "htm" -> "text/html; charset=utf-8"
        "css" -> "text/css; charset=utf-8"
        "js", "mjs" -> "application/javascript; charset=utf-8"
        "json" -> "application/json; charset=utf-8"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "ico" -> "image/x-icon"
        "wasm" -> "application/wasm"
        "glb" -> "model/gltf-binary"
        "gltf" -> "model/gltf+json"
        "mp4" -> "video/mp4"
        "mp3" -> "audio/mpeg"
        "woff2" -> "font/woff2"
        "txt", "md", "csv" -> "text/plain; charset=utf-8"
        else -> "application/octet-stream"
    }

    private fun getLanIp(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
            ?.hostAddress
    }.getOrNull()

    fun startServer(rootDir: File, entryFile: String = "index.html", preferredPort: Int = 0): Pair<Int, String> {
        val port = if (preferredPort in 1025..65535 && !servers.containsKey(preferredPort)) {
            preferredPort
        } else {
            (18080..18120).firstOrNull { p ->
                !servers.containsKey(p) && runCatching { ServerSocket(p).close(); true }.getOrDefault(false)
            } ?: 0
        }
        val serverSocket = ServerSocket(port)
        val actualPort = serverSocket.localPort
        val canonicalRoot = rootDir.canonicalFile

        val acceptJob = scope.launch {
            while (isActive && !serverSocket.isClosed) {
                val client = runCatching { serverSocket.accept() }.getOrNull() ?: break
                launch { handleClient(client, canonicalRoot, entryFile) }
            }
        }

        servers[actualPort]?.let { stopServer(actualPort) }
        servers[actualPort] = RunningServer(actualPort, canonicalRoot, entryFile, serverSocket, acceptJob)

        val localUrl = "http://127.0.0.1:$actualPort/${entryFile.trimStart('/')}"
        val lanIp = getLanIp()
        val lanNote = if (lanIp != null) " | 局域网访问：`http://$lanIp:$actualPort/${entryFile.trimStart('/')}`" else ""
        return actualPort to "$localUrl$lanNote"
    }

    fun stopServer(port: Int): Boolean {
        val running = servers.remove(port) ?: return false
        running.acceptJob.cancel()
        runCatching { running.serverSocket.close() }
        return true
    }

    fun stopAll(): Int {
        val count = servers.size
        servers.keys.toList().forEach { stopServer(it) }
        return count
    }

    fun listActive(): List<Triple<Int, File, String>> =
        servers.values.map { Triple(it.port, it.rootDir, "http://127.0.0.1:${it.port}/${it.entryFile.trimStart('/')}") }

    private fun handleClient(socket: Socket, canonicalRoot: File, defaultEntry: String) {
        socket.use { s ->
            s.soTimeout = 6000
            val input = BufferedInputStream(s.getInputStream())
            val out = BufferedOutputStream(s.getOutputStream())
            val reqLine = readLineAscii(input) ?: return
            val parts = reqLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val rawTarget = parts[1].substringBefore('?')
            val decodedPath = runCatching { URLDecoder.decode(rawTarget, "UTF-8") }.getOrDefault(rawTarget)

            // Drain remaining request headers
            while (true) {
                val h = readLineAscii(input) ?: break
                if (h.isEmpty()) break
            }

            if (method == "OPTIONS") {
                val resp = "HTTP/1.1 204 No Content\r\nAccess-Control-Allow-Origin: *\r\nAccess-Control-Allow-Methods: GET, HEAD, OPTIONS\r\nAccess-Control-Allow-Headers: *\r\nConnection: close\r\n\r\n"
                out.write(resp.toByteArray(Charsets.US_ASCII))
                out.flush()
                return
            }

            val relPath = decodedPath.trimStart('/').ifBlank { defaultEntry.trimStart('/') }
            val candidate = File(canonicalRoot, relPath).canonicalFile
            if (!candidate.path.startsWith(canonicalRoot.path) || !candidate.exists()) {
                val body = "404 Not Found: $relPath".toByteArray(Charsets.UTF_8)
                val hdr = "HTTP/1.1 404 Not Found\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: ${body.size}\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n"
                out.write(hdr.toByteArray(Charsets.US_ASCII))
                out.write(body)
                out.flush()
                return
            }

            val targetFile = if (candidate.isDirectory) File(candidate, defaultEntry) else candidate
            if (!targetFile.exists() || !targetFile.isFile) {
                val body = "404 Not Found".toByteArray(Charsets.UTF_8)
                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                out.write(body)
                out.flush()
                return
            }

            val bytes = targetFile.readBytes()
            val mime = guessMime(targetFile.name)
            val hdr = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: $mime\r\n")
                append("Content-Length: ${bytes.size}\r\n")
                append("Access-Control-Allow-Origin: *\r\n")
                append("Cache-Control: no-cache\r\n")
                append("Connection: close\r\n\r\n")
            }
            out.write(hdr.toByteArray(Charsets.US_ASCII))
            if (method != "HEAD") {
                out.write(bytes)
            }
            out.flush()
        }
    }

    private fun readLineAscii(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
            if (sb.length > 4096) break
        }
        return sb.toString()
    }
}

object LocalHttpWebServerTools {

    fun createAll(appContext: Context, workspace: WorkspaceManager): List<AgentTool> = listOf(
        object : AgentTool {
            override val name = "local_web_server_start"
            override val category = "Local Web Runtime"
            override val description = "启动内置纯原生本地 HTTP 服务器（http://127.0.0.1:端口，支持 CORS / ES Module / Three.js 3D 动画 / Canvas 交互网页），无需构建 APK 即可直接在手机浏览器实时预览。"
            override val riskLevel = RiskLevel.SAFE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR, SubAgentRole.APK_BUILDER, SubAgentRole.DEEP_RESEARCHER)
            override val parametersSchema = buildToolSchema {
                stringParam("root_path", "要托管的目录或单个 HTML 文件路径（支持工作区相对路径或 /sdcard/ 绝对路径），留空默认当前会话工作区根目录")
                stringParam("entry_file", "入口 HTML 文件名，默认 index.html")
                intParam("port", "可选指定端口（默认自动分配 18080+）")
                booleanParam("auto_open", "启动后是否自动在手机浏览器中打开实时预览，默认 true")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val rawPath = args.optString("root_path").trim()
                val rawEntry = args.optString("entry_file", "index.html").ifBlank { "index.html" }
                val port = args.optInt("port", 0)
                val autoOpen = args.optBoolean("auto_open", true)

                val sessionDir = workspace.sessionRoot(context.sessionId)
                val resolved = when {
                    rawPath.isBlank() -> sessionDir
                    rawPath.startsWith("/sdcard/") -> File(Environment.getExternalStorageDirectory(), rawPath.removePrefix("/sdcard/"))
                    rawPath.startsWith("/") -> File(rawPath)
                    else -> {
                        val inSession = File(sessionDir, rawPath)
                        if (inSession.exists()) inSession else File(workspace.rootDir, rawPath)
                    }
                }
                if (!resolved.exists()) {
                    return ToolOutput(false, "路径不存在：${resolved.absolutePath}。请先用 workspace_write_file 写出 HTML 文件再启动服务。")
                }
                val (serveDir, entryName) = if (resolved.isFile) {
                    resolved.parentFile!! to resolved.name
                } else {
                    resolved to rawEntry
                }
                val entryFileObj = File(serveDir, entryName)
                if (!entryFileObj.exists()) {
                    return ToolOutput(false, "目录 `${serveDir.absolutePath}` 中找不到入口文件 `$entryName`。")
                }

                return runCatching {
                    val (actualPort, urlInfo) = LocalHttpWebServerManager.startServer(serveDir, entryName, port)
                    val directUrl = "http://127.0.0.1:$actualPort/${entryName.trimStart('/')}"
                    if (autoOpen) {
                        runCatching {
                            appContext.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(directUrl))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                    ToolOutput(
                        true,
                        "本地 HTTP 网页服务已启动（端口 $actualPort）：\n- 本机实时预览：$urlInfo\n- 托管目录：`${serveDir.absolutePath}`\n${if (autoOpen) "- 已自动拉起手机浏览器打开预览。" else ""}",
                        generatedFilePath = entryFileObj.absolutePath
                    )
                }.getOrElse { ToolOutput(false, "启动本地 HTTP 服务失败：${it.message}") }
            }
        },

        object : AgentTool {
            override val name = "local_web_server_stop"
            override val category = "Local Web Runtime"
            override val description = "停止指定的本地 HTTP 服务器（或全部停止）。"
            override val riskLevel = RiskLevel.SAFE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR)
            override val parametersSchema = buildToolSchema {
                intParam("port", "要停止的端口号；不填或填 0 表示停止全部")
            }

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val port = args.optInt("port", 0)
                return if (port <= 0) {
                    val n = LocalHttpWebServerManager.stopAll()
                    ToolOutput(true, "已停止全部本地 HTTP 服务（共 $n 个）。")
                } else {
                    val ok = LocalHttpWebServerManager.stopServer(port)
                    ToolOutput(ok, if (ok) "已停止端口 $port 的本地 HTTP 服务。" else "未找到运行在端口 $port 的服务。")
                }
            }
        },

        object : AgentTool {
            override val name = "local_web_server_list"
            override val category = "Local Web Runtime"
            override val description = "列出当前正在运行的全部本地 HTTP 网页服务与预览地址。"
            override val riskLevel = RiskLevel.SAFE
            override val allowedRoles = setOf(SubAgentRole.LEAD_ORCHESTRATOR)
            override val parametersSchema = buildToolSchema {}

            override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
                val active = LocalHttpWebServerManager.listActive()
                if (active.isEmpty()) return ToolOutput(true, "当前没有运行中的本地 HTTP 网页服务。")
                val out = buildString {
                    appendLine("### 运行中的本地 HTTP 服务 (${active.size} 个)")
                    active.forEach { (p, dir, url) ->
                        appendLine("- 端口 `$p`：$url  （目录 `${dir.absolutePath}`）")
                    }
                }
                return ToolOutput(true, out)
            }
        }
    )
}
