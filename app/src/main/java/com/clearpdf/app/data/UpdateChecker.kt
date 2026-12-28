package com.clearpdf.app.data

import com.clearpdf.app.domain.GitHubReleaseParser
import com.clearpdf.app.domain.ReleaseInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

object UpdateChecker {
    private const val LATEST_RELEASE_API_URL =
        "https://api.github.com/repos/butterkookies/ClearPDF/releases/latest"
    private const val CONNECT_TIMEOUT_MS = 5_000
    private const val READ_TIMEOUT_MS = 5_000
    private const val MAX_RESPONSE_BYTES = 262_144

    suspend fun fetchLatestRelease(currentVersionName: String): ReleaseInfo? =
        withContext(Dispatchers.IO) {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(LATEST_RELEASE_API_URL).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    instanceFollowRedirects = true
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                    setRequestProperty("User-Agent", "ClearPDF-Android/$currentVersionName")
                }

                if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                    return@withContext null
                }

                val body = connection.inputStream.use { stream ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(4096)
                    var total = 0
                    while (total < MAX_RESPONSE_BYTES) {
                        val remaining = MAX_RESPONSE_BYTES - total
                        val read = stream.read(buffer, 0, minOf(buffer.size, remaining))
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        total += read
                    }
                    output.toString(Charsets.UTF_8.name())
                }

                GitHubReleaseParser.parseLatestRelease(body)
            } catch (_: Exception) {
                null
            } finally {
                connection?.disconnect()
            }
        }
}
