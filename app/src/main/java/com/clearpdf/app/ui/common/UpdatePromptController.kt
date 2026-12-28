package com.clearpdf.app.ui.common

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.clearpdf.app.BuildConfig
import com.clearpdf.app.R
import com.clearpdf.app.data.RecentDocumentsStore
import com.clearpdf.app.data.UpdateChecker
import com.clearpdf.app.domain.GitHubReleaseParser
import com.google.android.material.dialog.MaterialAlertDialogBuilder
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
                .setPositiveButton(R.string.update_download) { _, _ ->
                    try {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(release.apkDownloadUrl))
                        activity.startActivity(intent)
                    } catch (_: Exception) {
                        Toast.makeText(activity, R.string.update_open_failed, Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton(R.string.update_later, null)
                .setNeutralButton(R.string.update_skip) { _, _ ->
                    store.setSkippedUpdateTag(release.tagName)
                }
                .show()
        }
    }
}
