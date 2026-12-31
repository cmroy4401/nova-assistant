package com.vision.assistant.tools

import android.util.Base64
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.vision.assistant.data.VisionPreferences
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Direct GitHub REST API v3 agent using the user's encrypted GitHub Personal Access Token.
 * Supports creating repos, pushing single files or entire Vision projects, enabling GitHub Pages,
 * and checking GitHub Actions build / Pages live status.
 */
class GitHubAgentTools(
    private val prefs: VisionPreferences,
    private val workspaceTools: CodeWorkspaceTools
) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    fun createRepo(
        name: String,
        description: String = "",
        isPrivate: Boolean = false,
        enablePages: Boolean = false,
        userConfirmed: Boolean = false
    ): JsonObject {
        val token = prefs.getGithubToken()
            ?: return fail("missing_github_token", "Ask the user to save their GitHub Personal Access Token in Settings > github token.")
        val repoSlug = name.trim().replace(Regex("""[^A-Za-z0-9_.-]+"""), "-").trim('-')
        if (repoSlug.isEmpty()) return fail("invalid_repo_name", "Provide a valid repository name.")
        if (!userConfirmed) {
            return fail(
                "needs_confirmation",
                "Ask the user to confirm creating GitHub repo '$repoSlug' (${if (isPrivate) "private" else "public"}) before passing user_confirmed=true."
            )
        }

        val bodyObj = JsonObject().apply {
            addProperty("name", repoSlug)
            if (description.isNotBlank()) addProperty("description", description.trim())
            addProperty("private", isPrivate)
            addProperty("auto_init", true)
        }
        val req = requestBuilder(token, "$API_BASE/user/repos")
            .post(bodyObj.toString().toRequestBody(JSON_MEDIA))
            .build()

        return runCatching {
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return fail("github_api_${resp.code}", extractGithubError(raw, "Failed to create repo."))
                }
                val json = JsonParser.parseString(raw).asJsonObject
                val fullName = json.get("full_name")?.asString.orEmpty()
                val htmlUrl = json.get("html_url")?.asString.orEmpty()
                val defaultBranch = json.get("default_branch")?.asString ?: "main"

                var pagesUrl = ""
                if (enablePages && fullName.isNotEmpty()) {
                    pagesUrl = enableGithubPages(token, fullName, defaultBranch).orEmpty()
                }
                JsonObject().apply {
                    addProperty("ok", true)
                    addProperty("repo", fullName)
                    addProperty("url", htmlUrl)
                    addProperty("default_branch", defaultBranch)
                    if (pagesUrl.isNotEmpty()) addProperty("pages_url", pagesUrl)
                    addProperty("message", "Created GitHub repo $fullName ($htmlUrl).")
                }
            }
        }.getOrElse {
            fail("github_network_error", it.message ?: "GitHub request failed.")
        }
    }

    fun pushFile(
        repo: String,
        filePath: String,
        content: String,
        commitMessage: String = "Update via Vision",
        branch: String = "",
        userConfirmed: Boolean = false
    ): JsonObject {
        val token = prefs.getGithubToken()
            ?: return fail("missing_github_token", "Ask the user to save their GitHub Personal Access Token in Settings > github token.")
        val fullRepo = resolveFullRepo(token, repo)
            ?: return fail("invalid_repo", "Provide 'owner/repo' or repo name after saving GitHub token.")
        val cleanPath = filePath.trim().trimStart('/')
        if (cleanPath.isEmpty()) return fail("invalid_path", "Provide target file path in repo.")
        if (!userConfirmed) {
            return fail(
                "needs_confirmation",
                "Ask the user to confirm pushing '$cleanPath' to GitHub repo '$fullRepo' before passing user_confirmed=true."
            )
        }

        return runCatching {
            val res = putContentFile(
                token = token,
                fullRepo = fullRepo,
                path = cleanPath,
                bytes = content.toByteArray(Charsets.UTF_8),
                message = commitMessage.ifBlank { "Update $cleanPath via Vision" },
                branch = branch.trim()
            )
            if (res.first) {
                JsonObject().apply {
                    addProperty("ok", true)
                    addProperty("repo", fullRepo)
                    addProperty("file", cleanPath)
                    addProperty("commit_sha", res.second)
                    addProperty("message", "Pushed $cleanPath to $fullRepo.")
                }
            } else {
                fail("push_failed", res.second)
            }
        }.getOrElse {
            fail("github_network_error", it.message ?: "GitHub push failed.")
        }
    }

    fun pushProject(
        project: String,
        repo: String,
        commitMessage: String = "Deploy project via Vision",
        branch: String = "",
        enablePages: Boolean = false,
        userConfirmed: Boolean = false
    ): JsonObject {
        val token = prefs.getGithubToken()
            ?: return fail("missing_github_token", "Ask the user to save their GitHub Personal Access Token in Settings > github token.")
        val projectData = workspaceTools.readAllProjectFiles(project)
            ?: return fail("project_not_found", "Local project '$project' has no files. Save files first with save_project_file.")
        val fullRepo = resolveFullRepo(token, repo.ifBlank { projectData.first })
            ?: return fail("invalid_repo", "Could not resolve GitHub repository '$repo'.")
        if (!userConfirmed) {
            return fail(
                "needs_confirmation",
                "Ask the user to confirm pushing ${projectData.second.size} files from '${projectData.first}' to '$fullRepo' before passing user_confirmed=true."
            )
        }

        var pushed = 0
        val errors = mutableListOf<String>()
        for ((relPath, bytes) in projectData.second) {
            val okPair = runCatching {
                putContentFile(
                    token = token,
                    fullRepo = fullRepo,
                    path = relPath,
                    bytes = bytes,
                    message = "${commitMessage.ifBlank { "Deploy via Vision" }} ($relPath)",
                    branch = branch.trim()
                )
            }.getOrElse { false to (it.message ?: "error") }
            if (okPair.first) {
                pushed++
            } else {
                errors.add("$relPath: ${okPair.second}")
            }
        }

        var pagesUrl = ""
        if (enablePages && pushed > 0) {
            val targetBranch = branch.trim().ifEmpty { fetchDefaultBranch(token, fullRepo) ?: "main" }
            pagesUrl = enableGithubPages(token, fullRepo, targetBranch).orEmpty()
        }

        return JsonObject().apply {
            addProperty("ok", pushed > 0)
            addProperty("repo", fullRepo)
            addProperty("files_pushed", pushed)
            addProperty("total_files", projectData.second.size)
            if (pagesUrl.isNotEmpty()) addProperty("pages_url", pagesUrl)
            if (errors.isNotEmpty()) addProperty("errors", errors.joinToString("; ").take(300))
            addProperty(
                "message",
                "Pushed $pushed/${projectData.second.size} files from '${projectData.first}' to $fullRepo." +
                    if (pagesUrl.isNotEmpty()) " Pages URL: $pagesUrl" else ""
            )
        }
    }

    fun checkStatus(repo: String): JsonObject {
        val token = prefs.getGithubToken()
            ?: return fail("missing_github_token", "Ask the user to save their GitHub Personal Access Token in Settings > github token.")
        val fullRepo = resolveFullRepo(token, repo)
            ?: return fail("invalid_repo", "Provide repo name or owner/repo.")

        return runCatching {
            val runsReq = requestBuilder(token, "$API_BASE/repos/$fullRepo/actions/runs?per_page=3").get().build()
            val runsArr = JsonArray()
            client.newCall(runsReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val obj = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                    val list = obj.getAsJsonArray("workflow_runs")
                    if (list != null) {
                        for (i in 0 until minOf(list.size(), 3)) {
                            val r = list[i].asJsonObject
                            runsArr.add(
                                JsonObject().apply {
                                    addProperty("name", r.get("name")?.asString.orEmpty())
                                    addProperty("status", r.get("status")?.asString.orEmpty())
                                    addProperty("conclusion", r.get("conclusion")?.takeIf { !it.isJsonNull }?.asString ?: "pending")
                                    addProperty("html_url", r.get("html_url")?.asString.orEmpty())
                                }
                            )
                        }
                    }
                }
            }

            var pagesUrl = ""
            var pagesStatus = ""
            val pagesReq = requestBuilder(token, "$API_BASE/repos/$fullRepo/pages").get().build()
            client.newCall(pagesReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val pObj = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                    pagesUrl = pObj.get("html_url")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                    pagesStatus = pObj.get("status")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                }
            }

            JsonObject().apply {
                addProperty("ok", true)
                addProperty("repo", fullRepo)
                add("recent_runs", runsArr)
                if (pagesUrl.isNotEmpty()) addProperty("pages_url", pagesUrl)
                if (pagesStatus.isNotEmpty()) addProperty("pages_status", pagesStatus)
            }
        }.getOrElse {
            fail("github_status_error", it.message ?: "Failed to check GitHub status.")
        }
    }

    private fun resolveFullRepo(token: String, rawRepo: String): String? {
        val clean = rawRepo.trim().trim('/')
        if (clean.isEmpty()) return null
        if (clean.contains('/')) return clean
        val user = fetchLogin(token) ?: return null
        return "$user/$clean"
    }

    private fun fetchLogin(token: String): String? {
        val req = requestBuilder(token, "$API_BASE/user").get().build()
        return runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val obj = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                obj.get("login")?.asString?.trim()?.ifEmpty { null }
            }
        }.getOrNull()
    }

    private fun fetchDefaultBranch(token: String, fullRepo: String): String? {
        val req = requestBuilder(token, "$API_BASE/repos/$fullRepo").get().build()
        return runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                    .get("default_branch")?.asString
            }
        }.getOrNull()
    }

    private fun putContentFile(
        token: String,
        fullRepo: String,
        path: String,
        bytes: ByteArray,
        message: String,
        branch: String
    ): Pair<Boolean, String> {
        val branchQuery = if (branch.isNotEmpty()) "?ref=$branch" else ""
        val existingSha = runCatching {
            val getReq = requestBuilder(token, "$API_BASE/repos/$fullRepo/contents/$path$branchQuery").get().build()
            client.newCall(getReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                        .get("sha")?.takeIf { !it.isJsonNull }?.asString
                } else null
            }
        }.getOrNull()

        val encoded = Base64.encodeToString(bytes, Base64.NO_WRAP)
        val body = JsonObject().apply {
            addProperty("message", message)
            addProperty("content", encoded)
            if (!existingSha.isNullOrBlank()) addProperty("sha", existingSha)
            if (branch.isNotEmpty()) addProperty("branch", branch)
        }
        val putReq = requestBuilder(token, "$API_BASE/repos/$fullRepo/contents/$path")
            .put(body.toString().toRequestBody(JSON_MEDIA))
            .build()
        client.newCall(putReq).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            return if (resp.isSuccessful) {
                val sha = runCatching {
                    JsonParser.parseString(raw).asJsonObject
                        .getAsJsonObject("commit")?.get("sha")?.asString.orEmpty()
                }.getOrDefault("")
                true to sha
            } else {
                false to extractGithubError(raw, "HTTP ${resp.code}")
            }
        }
    }

    private fun enableGithubPages(token: String, fullRepo: String, branch: String): String? {
        val payload = JsonObject().apply {
            add("source", JsonObject().apply {
                addProperty("branch", branch)
                addProperty("path", "/")
            })
        }
        val req = requestBuilder(token, "$API_BASE/repos/$fullRepo/pages")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        return runCatching {
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful || resp.code == 409) {
                    val owner = fullRepo.substringBefore('/')
                    val name = fullRepo.substringAfter('/')
                    "https://$owner.github.io/$name/"
                } else null
            }
        }.getOrNull()
    }

    private fun extractGithubError(raw: String, fallback: String): String {
        return runCatching {
            JsonParser.parseString(raw).asJsonObject.get("message")?.asString?.ifBlank { fallback } ?: fallback
        }.getOrDefault(fallback)
    }

    private fun requestBuilder(token: String, url: String): Request.Builder =
        Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("Authorization", "Bearer $token")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "VisionAssistant/1.0")

    private fun fail(error: String, hint: String): JsonObject = JsonObject().apply {
        addProperty("ok", false)
        addProperty("error", error)
        addProperty("hint", hint)
    }

    companion object {
        private const val API_BASE = "https://api.github.com"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        fun testTokenSync(token: String): String? {
            val cleaned = token.trim()
            if (cleaned.isEmpty()) return null
            val client = OkHttpClient.Builder()
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(6, TimeUnit.SECONDS)
                .build()
            val req = Request.Builder()
                .url("$API_BASE/user")
                .header("Accept", "application/vnd.github+json")
                .header("Authorization", "Bearer $cleaned")
                .header("User-Agent", "VisionAssistant/1.0")
                .get()
                .build()
            return runCatching {
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return null
                    JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                        .get("login")?.asString
                }
            }.getOrNull()
        }
    }
}
