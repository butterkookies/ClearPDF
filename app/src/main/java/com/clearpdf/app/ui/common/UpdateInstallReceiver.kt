package com.clearpdf.app.ui.common

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.widget.Toast
import androidx.core.content.IntentCompat
import com.clearpdf.app.R
import java.lang.ref.WeakReference

class UpdateInstallReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return
        val status = intent.getIntExtra(
            PackageInstaller.EXTRA_STATUS,
            PackageInstaller.STATUS_FAILURE
        )
        val statusMessage = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)

        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirmIntent = IntentCompat.getParcelableExtra(
                intent,
                Intent.EXTRA_INTENT,
                Intent::class.java
            )
            if (confirmIntent != null) {
                try {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(confirmIntent)
                } catch (_: Exception) {
                }
            }
        }

        val listener = statusListenerRef?.get()
        if (listener != null) {
            listener(status, statusMessage)
        } else if (
            status != PackageInstaller.STATUS_SUCCESS &&
            status != PackageInstaller.STATUS_FAILURE_ABORTED &&
            status != PackageInstaller.STATUS_PENDING_USER_ACTION
        ) {
            val detail = statusMessage?.takeIf { it.isNotBlank() } ?: "status $status"
            Toast.makeText(
                context,
                context.getString(R.string.update_install_failed, detail),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    companion object {
        @Volatile
        private var statusListenerRef: WeakReference<((status: Int, message: String?) -> Unit)>? = null

        fun setStatusListener(listener: ((status: Int, message: String?) -> Unit)?) {
            statusListenerRef = listener?.let { WeakReference(it) }
        }
    }
}
