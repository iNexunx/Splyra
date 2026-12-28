package com.kulipai.splyra.runtime

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

data class PluginUpdateResult(
    val pluginId: String,
    val repo: String,
    val currentVersion: String,
    val latestVersion: String = "",
    val hasUpdate: Boolean = false,
    val releaseUrl: String = "",
    val downloadUrl: String = "",
    val assetName: String = "",
    val error: String = "",
)

object PluginUpdateChecker {
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val DOWNLOAD_READ_TIMEOUT_MS = 60_000
    private const val MAX_DOWNLOAD_BYTES = 96L * 1024L * 1024L
    private const val USER_AGENT = "Splyra-Android"

    private data class ParsedSemVer(
        val major: Int,
        val minor: Int,
        val patch: Int,
        val preRelease: String,
    )

    private fun parseSemVer(raw: String): ParsedSemVer? {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V").substringBefore('+')
        if (cleaned.isEmpty()) return null
        val core = cleaned.substringBefore('-')
        val pre = if ('-' in cleaned) cleaned.substringAfter('-') else ""
        val parts = core.split('.')
        if (parts.isEmpty() || parts.size > 3) return null
        val major = parts.getOrNull(0)?.toIntOrNull() ?: return null
        val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val patch = parts.getOrNull(2)?.toIntOrNull() ?: 0
        return ParsedSemVer(major, minor, patch, pre)
    }

    /**
     * Returns positive if [a] > [b], negative if [a] < [b], and 0 if equal.
     */
    fun compareSemVer(a: String, b: String): Int {
        val pa = parseSemVer(a)
        val pb = parseSemVer(b)
        if (pa == null && pb == null) return 0
        if (pa == null) return -1
        if (pb == null) return 1
        if (pa.major != pb.major) return pa.major.compareTo(pb.major)
        if (pa.minor != pb.minor) return pa.minor.compareTo(pb.minor)
        if (pa.patch != pb.patch) return pa.patch.compareTo(pb.patch)
        if (pa.preRelease == pb.preRelease) return 0
        if (pa.preRelease.isEmpty()) return 1
        if (pb.preRelease.isEmpty()) return -1
        return pa.preRelease.compareTo(pb.preRelease)
    }

    fun matchAssetPattern(fileName: String, pattern: String): Boolean {
        val pat = pattern.trim()
        if (pat.isEmpty()) return false
        val regexStr = buildString {
            append('^')
            for (ch in pat) {
                when (ch) {
                    '*' -> append(".*")
                    '?' -> append('.')
                    '.', '+', '^', '$', '(', ')', '[', ']', '{', '}', '|', '\\' -> {
                        append('\\')
                        append(ch)
                    }
                    else -> append(ch)
                }
            }
            append('$')
        }
        return Regex(regexStr, RegexOption.IGNORE_CASE).matches(fileName)
    }

    /**
     * Picks the best release asset `(name, url)` for the device ABI.
     */
    fun selectBestAsset(
        assets: List<Pair<String, String>>,
        assetPattern: String = "",
        preferredAbi: String = "arm64-v8a",
    ): Pair<String, String>? {
        val valid = assets.filter { (name, url) -> name.isNotBlank() && url.isNotBlank() }
        if (valid.isEmpty()) return null

        val pat = assetPattern.trim()
        if (pat.isNotEmpty()) {
            valid.firstOrNull { (name, _) -> matchAssetPattern(name, pat) }?.let { return it }
        }

        val abiLower = preferredAbi.lowercase(Locale.ROOT)
        valid.firstOrNull { (name, _) ->
            val low = name.lowercase(Locale.ROOT)
            low.endsWith(".zip") && low.contains(abiLower)
        }?.let { return it }

        valid.firstOrNull { (name, _) ->
            name.lowercase(Locale.ROOT).endsWith(".zip")
        }?.let { return it }

        valid.firstOrNull { (name, _) ->
            val low = name.lowercase(Locale.ROOT)
            low.endsWith(".so") && low.contains(abiLower)
        }?.let { return it }

        return valid.firstOrNull { (name, _) ->
            name.lowercase(Locale.ROOT).endsWith(".so")
        }
    }

    private fun httpGetText(url: String): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", USER_AGENT)
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            code to body
        } finally {
            conn.disconnect()
        }
    }

    fun checkGitHubRelease(
        pluginId: String,
        repo: String,
        currentVersion: String,
        assetPattern: String = "",
        preferredAbi: String = PluginManager.primaryAbi(),
    ): PluginUpdateResult {
        val cleanRepo = repo.trim().removePrefix("https://github.com/").removePrefix("http://github.com/").trimEnd('/')
        if (cleanRepo.isEmpty() || '/' !in cleanRepo) {
            return PluginUpdateResult(
                pluginId = pluginId,
                repo = repo,
                currentVersion = currentVersion,
                error = "Invalid GitHub repository: $repo",
            )
        }

        return try {
            var (code, body) = httpGetText("https://api.github.com/repos/$cleanRepo/releases/latest")
            val releaseObj: JSONObject = when {
                code in 200..299 -> JSONObject(body)
                code == 404 -> {
                    val (listCode, listBody) = httpGetText("https://api.github.com/repos/$cleanRepo/releases?per_page=1")
                    if (listCode !in 200..299) {
                        return PluginUpdateResult(
                            pluginId = pluginId,
                            repo = cleanRepo,
                            currentVersion = currentVersion,
                            error = "GitHub HTTP $listCode",
                        )
                    }
                    val arr = JSONArray(listBody)
                    if (arr.length() == 0) {
                        return PluginUpdateResult(
                            pluginId = pluginId,
                            repo = cleanRepo,
                            currentVersion = currentVersion,
                            error = "No releases published",
                        )
                    }
                    arr.getJSONObject(0)
                }
                else -> {
                    return PluginUpdateResult(
                        pluginId = pluginId,
                        repo = cleanRepo,
                        currentVersion = currentVersion,
                        error = "GitHub HTTP $code",
                    )
                }
            }

            val tagName = releaseObj.optString("tag_name", "").trim()
            val latestVersion = tagName.removePrefix("v").removePrefix("V")
            val releaseUrl = releaseObj.optString("html_url", "https://github.com/$cleanRepo/releases")
            val assetsArr = releaseObj.optJSONArray("assets") ?: JSONArray()
            val assets = ArrayList<Pair<String, String>>(assetsArr.length())
            for (i in 0 until assetsArr.length()) {
                val a = assetsArr.optJSONObject(i) ?: continue
                val name = a.optString("name", "").trim()
                val url = a.optString("browser_download_url", "").trim()
                if (name.isNotEmpty() && url.isNotEmpty()) {
                    assets.add(name to url)
                }
            }
            val best = selectBestAsset(assets, assetPattern, preferredAbi)
            val hasUpdate = latestVersion.isNotBlank() &&
                (currentVersion.isBlank() || compareSemVer(latestVersion, currentVersion) > 0)

            PluginUpdateResult(
                pluginId = pluginId,
                repo = cleanRepo,
                currentVersion = currentVersion,
                latestVersion = latestVersion,
                hasUpdate = hasUpdate,
                releaseUrl = releaseUrl,
                downloadUrl = best?.second.orEmpty(),
                assetName = best?.first.orEmpty(),
            )
        } catch (t: Throwable) {
            PluginUpdateResult(
                pluginId = pluginId,
                repo = cleanRepo,
                currentVersion = currentVersion,
                error = t.message ?: t.javaClass.simpleName,
            )
        }
    }

    fun downloadAndInstallUpdate(
        context: Context,
        downloadUrl: String,
        assetName: String,
    ): Result<PluginInfo> = runCatching {
        require(downloadUrl.startsWith("https://") || downloadUrl.startsWith("http://")) {
            "Unsupported download URL"
        }
        val cacheDir = File(context.cacheDir, "plugin_updates").apply { mkdirs() }
        val safeName = assetName.ifBlank { "plugin_update.zip" }
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        val tmpFile = File(cacheDir, "${System.currentTimeMillis()}_$safeName")

        try {
            val conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = DOWNLOAD_READ_TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", USER_AGENT)
            }
            try {
                val code = conn.responseCode
                check(code in 200..299) { "Download failed (HTTP $code)" }
                var total = 0L
                conn.inputStream.use { input ->
                    FileOutputStream(tmpFile).use { fos ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            total += n
                            check(total <= MAX_DOWNLOAD_BYTES) { "Plugin download exceeds 96 MiB limit" }
                            fos.write(buf, 0, n)
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }
            PluginManager.importPluginFromFile(context, tmpFile).getOrThrow()
        } finally {
            tmpFile.delete()
        }
    }
}
