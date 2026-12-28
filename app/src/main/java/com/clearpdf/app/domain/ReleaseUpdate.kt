package com.clearpdf.app.domain

import org.json.JSONObject
import java.net.URI
import java.util.Locale

data class AppVersion(
    val major: Int,
    val minor: Int,
    val patch: Int
) : Comparable<AppVersion> {

    override fun compareTo(other: AppVersion): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        return patch.compareTo(other.patch)
    }

    override fun toString(): String = "$major.$minor.$patch"

    companion object {
        fun parse(raw: String?): AppVersion? {
            if (raw.isNullOrBlank()) return null
            var cleaned = raw.trim()
            if (cleaned.startsWith("v", ignoreCase = true)) {
                cleaned = cleaned.substring(1)
            }
            // Strip optional prerelease (-rc1) or build metadata (+build.1) suffix.
            cleaned = cleaned.substringBefore('-').substringBefore('+').trim()
            if (cleaned.isEmpty()) return null

            val parts = cleaned.split('.')
            if (parts.isEmpty() || parts.size > 3) return null

            val numbers = IntArray(3)
            for (i in parts.indices) {
                val part = parts[i]
                if (part.isEmpty() || !part.all { it.isDigit() }) return null
                val parsed = part.toIntOrNull() ?: return null
                if (parsed < 0) return null
                numbers[i] = parsed
            }
            return AppVersion(numbers[0], numbers[1], numbers[2])
        }
    }
}

data class ReleaseInfo(
    val tagName: String,
    val version: AppVersion,
    val releaseNotes: String,
    val apkDownloadUrl: String,
    val releasePageUrl: String
)

object GitHubReleaseParser {
    private const val MAX_NOTES_LENGTH = 600

    fun parseLatestRelease(json: String?): ReleaseInfo? {
        if (json.isNullOrBlank()) return null
        return try {
            val obj = JSONObject(json)
            if (obj.optBoolean("draft", false) || obj.optBoolean("prerelease", false)) {
                return null
            }

            val tagName = obj.optString("tag_name").trim()
            val version = AppVersion.parse(tagName) ?: return null

            val htmlUrl = obj.optString("html_url").trim()
            if (!isTrustedGitHubUrl(htmlUrl)) return null

            val rawBody = obj.optString("body").trim()
            val notes = if (rawBody.length > MAX_NOTES_LENGTH) {
                rawBody.take(MAX_NOTES_LENGTH).trimEnd() + "…"
            } else {
                rawBody
            }

            var apkUrl: String? = null
            val assets = obj.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name")
                    val downloadUrl = asset.optString("browser_download_url").trim()
                    if (name.endsWith(".apk", ignoreCase = true) && isTrustedGitHubUrl(downloadUrl)) {
                        apkUrl = downloadUrl
                        break
                    }
                }
            }

            ReleaseInfo(
                tagName = tagName,
                version = version,
                releaseNotes = notes,
                apkDownloadUrl = apkUrl ?: htmlUrl,
                releasePageUrl = htmlUrl
            )
        } catch (_: Exception) {
            null
        }
    }

    fun isTrustedGitHubUrl(url: String?): Boolean {
        if (url.isNullOrBlank() || !url.startsWith("https://", ignoreCase = true)) return false
        return try {
            val uri = URI(url)
            val scheme = uri.scheme?.lowercase() ?: return false
            val host = uri.host?.lowercase() ?: return false
            if (scheme != "https") return false
            host == "github.com" || host.endsWith(".githubusercontent.com")
        } catch (_: Exception) {
            false
        }
    }

    fun formatDownloadSize(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe < 1024L -> "$safe B"
            safe < 1024L * 1024L -> String.format(Locale.US, "%.0f KB", safe / 1024.0)
            else -> String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
        }
    }

    fun isUpdateAvailable(
        currentVersionName: String,
        latest: ReleaseInfo,
        skippedTag: String?
    ): Boolean {
        if (!skippedTag.isNullOrBlank() && skippedTag == latest.tagName) {
            return false
        }
        val currentVersion = AppVersion.parse(currentVersionName) ?: return false
        return latest.version > currentVersion
    }
}
