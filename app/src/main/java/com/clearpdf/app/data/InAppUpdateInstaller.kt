package com.clearpdf.app.data

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import com.clearpdf.app.domain.GitHubReleaseParser
import com.clearpdf.app.domain.ReleaseInfo
import com.clearpdf.app.ui.common.UpdateInstallReceiver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

sealed class UpdateProgress {
    data class Downloading(val bytesRead: Long, val totalBytes: Long) : UpdateProgress()
    data object Committing : UpdateProgress()
    data class Failed(val message: String) : UpdateProgress()
}

object InAppUpdateInstaller {
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 20_000
    private const val MAX_REDIRECTS = 5
    private const val BUFFER_SIZE = 32 * 1024
    private const val PROGRESS_INTERVAL_MS = 100L
    private const val SESSION_APK_NAME = "ClearPDF.apk"

    suspend fun downloadAndInstall(
        context: Context,
        release: ReleaseInfo,
        currentVersionName: String,
        onProgress: (UpdateProgress) -> Unit
    ) = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val installer = appContext.packageManager.packageInstaller
        var sessionId = -1
        var session: PackageInstaller.Session? = null
        var connection: HttpURLConnection? = null

        try {
            connection = openTrustedConnection(release.apkDownloadUrl, currentVersionName)
            val contentLength = connection.contentLengthLong

            val params = PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL
            ).apply {
                setAppPackageName(appContext.packageName)
                setInstallReason(PackageManager.INSTALL_REASON_USER)
                if (contentLength > 0L) {
                    setSize(contentLength)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
            }

            sessionId = installer.createSession(params)
            val activeSession = installer.openSession(sessionId)
            session = activeSession

            val lengthForWrite = if (contentLength > 0L) contentLength else -1L
            activeSession.openWrite(SESSION_APK_NAME, 0, lengthForWrite).use { out ->
                connection.inputStream.use { input ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    var totalRead = 0L
                    var lastEmitMs = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        totalRead += read

                        val now = System.currentTimeMillis()
                        if (now - lastEmitMs >= PROGRESS_INTERVAL_MS || (contentLength > 0L && totalRead >= contentLength)) {
                            lastEmitMs = now
                            onProgress(UpdateProgress.Downloading(totalRead, contentLength))
                        }
                    }
                    activeSession.fsync(out)
                }
            }

            onProgress(UpdateProgress.Committing)

            val receiverIntent = Intent(appContext, UpdateInstallReceiver::class.java)
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pendingIntent = PendingIntent.getBroadcast(
                appContext,
                sessionId,
                receiverIntent,
                flags
            )
            activeSession.commit(pendingIntent.intentSender)
            activeSession.close()
            session = null
            sessionId = -1
        } catch (cancel: CancellationException) {
            cleanupSession(installer, session, sessionId)
            throw cancel
        } catch (ex: Exception) {
            cleanupSession(installer, session, sessionId)
            onProgress(UpdateProgress.Failed(ex.message ?: "Download failed"))
        } finally {
            connection?.disconnect()
        }
    }

    private fun openTrustedConnection(
        initialUrl: String,
        currentVersionName: String
    ): HttpURLConnection {
        var currentUrl = initialUrl
        for (hop in 0..MAX_REDIRECTS) {
            if (!GitHubReleaseParser.isTrustedGitHubUrl(currentUrl)) {
                throw SecurityException("Untrusted update URL")
            }

            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/octet-stream")
                setRequestProperty("User-Agent", "ClearPDF-Android/$currentVersionName")
            }

            val code = conn.responseCode
            if (code in setOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IllegalStateException("Redirect without Location header")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
                continue
            }

            if (code != HttpURLConnection.HTTP_OK) {
                conn.disconnect()
                throw IllegalStateException("HTTP $code")
            }
            return conn
        }
        throw IllegalStateException("Too many redirects")
    }

    private fun cleanupSession(
        installer: PackageInstaller,
        session: PackageInstaller.Session?,
        sessionId: Int
    ) {
        try {
            session?.abandon()
        } catch (_: Exception) {
        }
        try {
            session?.close()
        } catch (_: Exception) {
        }
        if (sessionId >= 0) {
            try {
                installer.abandonSession(sessionId)
            } catch (_: Exception) {
            }
        }
    }
}
