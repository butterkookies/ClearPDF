package com.clearpdf.app.ui.common

import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.clearpdf.app.BuildConfig
import com.clearpdf.app.R
import com.clearpdf.app.data.InAppUpdateInstaller
import com.clearpdf.app.data.RecentDocumentsStore
import com.clearpdf.app.data.UpdateChecker
import com.clearpdf.app.data.UpdateProgress
import com.clearpdf.app.domain.GitHubReleaseParser
import com.clearpdf.app.domain.ReleaseInfo
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

object UpdatePromptController {
    private val checkedThisSession = AtomicBoolean(false)

    fun checkOncePerSession(activity: AppCompatActivity, store: RecentDocumentsStore) {
        if (!checkedThisSession.compareAndSet(false, true)) return

        activity.lifecycleScope.launch {
            val release = UpdateChecker.fetchLatestRelease(BuildConfig.VERSION_NAME) ?: return@launch
            val skippedTag = store.getSkippedUpdateTag()
            if (!GitHubReleaseParser.isUpdateAvailable(BuildConfig.VERSION_NAME, release, skippedTag)) {
                return@launch
            }
            if (activity.isFinishing || activity.isDestroyed) return@launch

            showAvailableDialog(activity, store, release)
        }
    }

    private fun showAvailableDialog(
        activity: AppCompatActivity,
        store: RecentDocumentsStore,
        release: ReleaseInfo
    ) {
        val message = buildString {
            append(activity.getString(R.string.update_current_version, "v${BuildConfig.VERSION_NAME}"))
            if (release.releaseNotes.isNotBlank()) {
                append("\n\n")
                append(release.releaseNotes)
            }
        }

        MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.update_available_title, release.tagName))
            .setMessage(message)
            .setPositiveButton(R.string.update_now) { _, _ ->
                startDirectUpdateOrAskPermission(activity, release)
            }
            .setNegativeButton(R.string.update_later, null)
            .setNeutralButton(R.string.update_skip) { _, _ ->
                store.setSkippedUpdateTag(release.tagName)
            }
            .show()
    }

    private fun startDirectUpdateOrAskPermission(
        activity: AppCompatActivity,
        release: ReleaseInfo
    ) {
        if (!activity.packageManager.canRequestPackageInstalls()) {
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.update_permission_title)
                .setMessage(R.string.update_permission_message)
                .setPositiveButton(R.string.update_open_settings) { _, _ ->
                    try {
                        val settingsIntent = Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${activity.packageName}")
                        )
                        activity.startActivity(settingsIntent)
                    } catch (_: Exception) {
                        openInBrowser(activity, release.apkDownloadUrl)
                    }
                }
                .setNegativeButton(R.string.update_open_in_browser) { _, _ ->
                    openInBrowser(activity, release.apkDownloadUrl)
                }
                .setNeutralButton(R.string.cancel, null)
                .show()
            return
        }

        launchInAppDownload(activity, release)
    }

    private fun launchInAppDownload(
        activity: AppCompatActivity,
        release: ReleaseInfo
    ) {
        val density = activity.resources.displayMetrics.density
        val padH = (24 * density).toInt()
        val padV = (14 * density).toInt()

        val statusView = TextView(activity).apply {
            text = activity.getString(R.string.update_staging)
            textSize = 14f
        }
        val progressBar = LinearProgressIndicator(activity).apply {
            isIndeterminate = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (14 * density).toInt()
            }
        }
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padH, padV, padH, padV / 2)
            addView(statusView)
            addView(progressBar)
        }

        var job: Job? = null
        val dialog: AlertDialog = MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.update_downloading_title, release.tagName))
            .setView(container)
            .setCancelable(false)
            .setNegativeButton(R.string.cancel) { _, _ ->
                job?.cancel()
                UpdateInstallReceiver.setStatusListener(null)
            }
            .create()

        dialog.show()

        UpdateInstallReceiver.setStatusListener { status, message ->
            activity.runOnUiThread {
                when (status) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        statusView.text = activity.getString(R.string.update_installing)
                    }
                    PackageInstaller.STATUS_SUCCESS -> {
                        UpdateInstallReceiver.setStatusListener(null)
                        if (dialog.isShowing) dialog.dismiss()
                    }
                    PackageInstaller.STATUS_FAILURE_ABORTED -> {
                        UpdateInstallReceiver.setStatusListener(null)
                        if (dialog.isShowing) dialog.dismiss()
                    }
                    else -> {
                        UpdateInstallReceiver.setStatusListener(null)
                        if (dialog.isShowing) dialog.dismiss()
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            val detail = message?.takeIf { it.isNotBlank() } ?: "status $status"
                            showFailureDialog(
                                activity,
                                release,
                                activity.getString(R.string.update_install_failed, detail)
                            )
                        }
                    }
                }
            }
        }

        job = activity.lifecycleScope.launch {
            InAppUpdateInstaller.downloadAndInstall(
                context = activity,
                release = release,
                currentVersionName = BuildConfig.VERSION_NAME
            ) { progress ->
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    when (progress) {
                        is UpdateProgress.Downloading -> {
                            val readText = GitHubReleaseParser.formatDownloadSize(progress.bytesRead)
                            if (progress.totalBytes > 0L) {
                                val pct = ((progress.bytesRead * 100L) / progress.totalBytes)
                                    .toInt()
                                    .coerceIn(0, 100)
                                val totalText = GitHubReleaseParser.formatDownloadSize(progress.totalBytes)
                                progressBar.isIndeterminate = false
                                progressBar.setProgressCompat(pct, true)
                                statusView.text = activity.getString(
                                    R.string.update_downloading_progress,
                                    pct,
                                    readText,
                                    totalText
                                )
                            } else {
                                progressBar.isIndeterminate = true
                                statusView.text = activity.getString(
                                    R.string.update_downloading_indeterminate,
                                    readText
                                )
                            }
                        }
                        UpdateProgress.Committing -> {
                            progressBar.isIndeterminate = true
                            statusView.text = activity.getString(R.string.update_installing)
                        }
                        is UpdateProgress.Failed -> {
                            UpdateInstallReceiver.setStatusListener(null)
                            if (dialog.isShowing) dialog.dismiss()
                            showFailureDialog(
                                activity,
                                release,
                                activity.getString(R.string.update_download_failed)
                            )
                        }
                    }
                }
            }
        }
    }

    private fun showFailureDialog(
        activity: AppCompatActivity,
        release: ReleaseInfo,
        message: String
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.update_downloading_title, release.tagName))
            .setMessage(message)
            .setPositiveButton(R.string.update_open_in_browser) { _, _ ->
                openInBrowser(activity, release.apkDownloadUrl)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun openInBrowser(activity: AppCompatActivity, url: String) {
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            Toast.makeText(activity, R.string.update_open_failed, Toast.LENGTH_SHORT).show()
        }
    }
}
