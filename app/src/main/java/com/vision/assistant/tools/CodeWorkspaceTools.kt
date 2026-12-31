package com.vision.assistant.tools

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Local multi-file code & web project workspace with a built-in 127.0.0.1 HTTP preview server
 * and ZIP exporter for sharing / Downloads backup.
 */
class CodeWorkspaceTools(private val context: Context) {

    private val appContext = context.applicationContext
    private val projectsRoot = File(appContext.filesDir, "vision_projects").apply { mkdirs() }
    private val exportsDir = File(appContext.cacheDir, "exports").apply { mkdirs() }

    @Volatile
    private var previewServer: LocalWebServer? = null

    fun saveProjectFile(project: String, filePath: String, content: String): JsonObject {
        val projDir = resolveProjectDir(project, create = true)
            ?: return fail("invalid_project", "Provide a valid project name.")
        val target = resolveSafeChild(projDir, filePath)
            ?: return fail("invalid_path", "Provide a valid relative file path (e.g. index.html or src/app.js).")

        if (content.length > 400_000) {
            return fail("file_too_large", "Single file size limit is 400 KB.")
        }

        return runCatching {
            target.parentFile?.mkdirs()
            target.writeText(content, Charsets.UTF_8)
            val rel = target.relativeTo(projDir).path.replace('\\', '/')
            JsonObject().apply {
                addProperty("ok", true)
                addProperty("project", projDir.name)
                addProperty("file", rel)
                addProperty("bytes", target.length())
                addProperty("message", "Saved $rel in project '${projDir.name}' (${target.length()} bytes).")
            }
        }.getOrElse {
            fail("save_failed", it.message ?: "Could not save file.")
        }
    }

    fun readProjectFile(project: String, filePath: String): JsonObject {
        val projDir = resolveProjectDir(project, create = false)
            ?: return fail("project_not_found", "Project '$project' does not exist.")
        val target = resolveSafeChild(projDir, filePath)
            ?: return fail("invalid_path", "Invalid file path.")
        if (!target.exists() || !target.isFile) {
            return fail("file_not_found", "File '$filePath' not found in project '${projDir.name}'.")
        }
        return runCatching {
            val raw = target.readText(Charsets.UTF_8)
            JsonObject().apply {
                addProperty("ok", true)
                addProperty("project", projDir.name)
                addProperty("file", target.relativeTo(projDir).path.replace('\\', '/'))
                addProperty("truncated", raw.length > 8000)
                addProperty("content", raw.take(8000))
            }
        }.getOrElse {
            fail("read_failed", it.message ?: "Could not read file.")
        }
    }

    fun listProjects(project: String = ""): JsonObject {
        val clean = sanitizeSlug(project)
        if (clean.isNotEmpty()) {
            val projDir = File(projectsRoot, clean)
            if (!projDir.exists() || !projDir.isDirectory) {
                return fail("project_not_found", "Project '$clean' does not exist.")
            }
            val files = collectRelativeFiles(projDir)
            val arr = JsonArray()
            files.forEach { f ->
                arr.add(
                    JsonObject().apply {
                        addProperty("path", f.relativeTo(projDir).path.replace('\\', '/'))
                        addProperty("bytes", f.length())
                    }
                )
            }
            return JsonObject().apply {
                addProperty("ok", true)
                addProperty("project", clean)
                addProperty("file_count", files.size)
                add("files", arr)
            }
        }

        val dirs = projectsRoot.listFiles { f -> f.isDirectory }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        val arr = JsonArray()
        for (d in dirs) {
            val count = collectRelativeFiles(d).size
            arr.add(
                JsonObject().apply {
                    addProperty("project", d.name)
                    addProperty("file_count", count)
                }
            )
        }
        return JsonObject().apply {
            addProperty("ok", true)
            addProperty("project_count", dirs.size)
            add("projects", arr)
        }
    }

    fun previewWebProject(project: String, entryFile: String = "index.html"): JsonObject {
        val projDir = resolveProjectDir(project, create = false)
            ?: return fail("project_not_found", "Project '$project' does not exist.")
        val entry = entryFile.trim().ifEmpty { "index.html" }.trimStart('/')
        val target = resolveSafeChild(projDir, entry)
        if (target == null || !target.exists()) {
            return fail("entry_not_found", "Entry file '$entry' not found in '${projDir.name}'.")
        }

        return runCatching {
            previewServer?.stopServer()
            val server = LocalWebServer(projDir).apply { start() }
            previewServer = server
            val url = "http://127.0.0.1:${server.port}/$entry"
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
            JsonObject().apply {
                addProperty("ok", true)
                addProperty("project", projDir.name)
                addProperty("preview_url", url)
                addProperty("message", "Live preview opened in browser at $url")
            }
        }.getOrElse {
            fail("preview_failed", it.message ?: "Could not start local preview server.")
        }
    }

    fun exportProjectZip(project: String, share: Boolean = false): JsonObject {
        val projDir = resolveProjectDir(project, create = false)
            ?: return fail("project_not_found", "Project '$project' does not exist.")
        val files = collectRelativeFiles(projDir)
        if (files.isEmpty()) {
            return fail("empty_project", "Project '${projDir.name}' has no files to zip.")
        }

        val zipName = "${projDir.name}.zip"
        val zipFile = File(exportsDir, zipName)
        return runCatching {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zos ->
                for (f in files) {
                    val rel = f.relativeTo(projDir).path.replace('\\', '/')
                    zos.putNextEntry(ZipEntry(rel))
                    BufferedInputStream(FileInputStream(f)).use { input -> input.copyTo(zos) }
                    zos.closeEntry()
                }
            }
            val savedDownload = saveZipToDownloads(zipFile, zipName)

            if (share) {
                val shareUri = FileProvider.getUriForFile(
                    appContext,
                    "${appContext.packageName}.fileprovider",
                    zipFile
                )
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/zip"
                    putExtra(Intent.EXTRA_STREAM, shareUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val chooser = Intent.createChooser(shareIntent, "Share ${projDir.name}.zip").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(chooser)
            }

            JsonObject().apply {
                addProperty("ok", true)
                addProperty("project", projDir.name)
                addProperty("zip_file", zipName)
                addProperty("files_packed", files.size)
                addProperty("bytes", zipFile.length())
                addProperty("saved_to_downloads", savedDownload)
                addProperty("message", "Exported $zipName (${files.size} files) to Downloads/Vision.")
            }
        }.getOrElse {
            fail("zip_failed", it.message ?: "Could not create ZIP.")
        }
    }

    internal fun deleteProject(project: String): Boolean {
        val dir = resolveProjectDir(project, create = false) ?: return false
        return dir.deleteRecursively()
    }

    internal fun listProjectSummaries(): List<Pair<String, Int>> {
        val dirs = projectsRoot.listFiles { f -> f.isDirectory }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        return dirs.map { it.name to collectRelativeFiles(it).size }
    }

    internal fun readAllProjectFiles(project: String): Pair<String, List<Pair<String, ByteArray>>>? {
        val projDir = resolveProjectDir(project, create = false) ?: return null
        val files = collectRelativeFiles(projDir)
        if (files.isEmpty()) return null
        val list = files.map { f ->
            val rel = f.relativeTo(projDir).path.replace('\\', '/')
            rel to f.readBytes()
        }
        return projDir.name to list
    }

    private fun resolveProjectDir(raw: String, create: Boolean): File? {
        val slug = sanitizeSlug(raw)
        if (slug.isEmpty()) return null
        val dir = File(projectsRoot, slug)
        if (create && !dir.exists()) {
            dir.mkdirs()
        }
        return if (dir.exists() && dir.isDirectory) dir else null
    }

    private fun sanitizeSlug(raw: String): String {
        return raw.trim()
            .lowercase()
            .replace(Regex("""[^a-z0-9_-]+"""), "-")
            .trim('-')
            .take(50)
    }

    private fun resolveSafeChild(baseDir: File, rawPath: String): File? {
        val clean = rawPath.trim().replace('\\', '/').trimStart('/')
        if (clean.isEmpty() || clean.contains("..")) return null
        val candidate = File(baseDir, clean)
        val baseCanon = baseDir.canonicalPath
        val candCanon = candidate.canonicalPath
        if (candCanon != baseCanon && !candCanon.startsWith(baseCanon + File.separator)) {
            return null
        }
        return candidate
    }

    private fun collectRelativeFiles(dir: File): List<File> {
        return dir.walkTopDown()
            .filter { it.isFile }
            .sortedBy { it.path }
            .toList()
    }

    private fun saveZipToDownloads(srcZip: File, displayName: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val cr = appContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, displayName)
            put(MediaStore.Downloads.MIME_TYPE, "application/zip")
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Vision")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
        return runCatching {
            FileInputStream(srcZip).use { input ->
                cr.openOutputStream(uri)?.use { out -> input.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            cr.update(uri, values, null, null)
            true
        }.getOrDefault(false)
    }

    private fun fail(error: String, hint: String): JsonObject = JsonObject().apply {
        addProperty("ok", false)
        addProperty("error", error)
        addProperty("hint", hint)
    }

    private class LocalWebServer(private val rootDir: File) {
        private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = serverSocket.localPort
        @Volatile
        private var running = false

        fun start() {
            running = true
            Thread({
                while (running && !serverSocket.isClosed) {
                    val client = runCatching { serverSocket.accept() }.getOrNull() ?: break
                    Thread { handleClient(client) }.apply { isDaemon = true }.start()
                }
            }, "VisionPreviewHttp").apply { isDaemon = true }.start()
        }

        fun stopServer() {
            running = false
            runCatching { serverSocket.close() }
        }

        private fun handleClient(socket: Socket) {
            socket.use { s ->
                val reader = s.getInputStream().bufferedReader(Charsets.UTF_8)
                val requestLine = reader.readLine() ?: return
                val rawTarget = requestLine.split(" ").getOrNull(1)?.substringBefore("?") ?: "/"
                val decoded = runCatching { URLDecoder.decode(rawTarget, "UTF-8") }.getOrDefault(rawTarget)
                val rel = decoded.trimStart('/').ifEmpty { "index.html" }
                val target = File(rootDir, rel)
                val out = s.getOutputStream()

                if (rel.contains("..") || !target.canonicalPath.startsWith(rootDir.canonicalPath) || !target.exists() || !target.isFile) {
                    val body = "404 Not Found".toByteArray(Charsets.UTF_8)
                    val header = "HTTP/1.1 404 Not Found\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                    out.write(header.toByteArray(Charsets.US_ASCII))
                    out.write(body)
                    out.flush()
                    return
                }

                val mime = mimeForExtension(target.extension.lowercase())
                val bytes = target.readBytes()
                val header = "HTTP/1.1 200 OK\r\nContent-Type: $mime\r\nContent-Length: ${bytes.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
                out.write(header.toByteArray(Charsets.US_ASCII))
                out.write(bytes)
                out.flush()
            }
        }

        private fun mimeForExtension(ext: String): String = when (ext) {
            "html", "htm" -> "text/html; charset=utf-8"
            "css" -> "text/css; charset=utf-8"
            "js", "mjs" -> "application/javascript; charset=utf-8"
            "json" -> "application/json; charset=utf-8"
            "svg" -> "image/svg+xml"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "txt", "md" -> "text/plain; charset=utf-8"
            else -> "application/octet-stream"
        }
    }
}
