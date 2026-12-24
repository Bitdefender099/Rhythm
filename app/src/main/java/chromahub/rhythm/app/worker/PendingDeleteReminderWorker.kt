/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.worker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import chromahub.rhythm.app.activities.MainActivity
import chromahub.rhythm.app.shared.data.repository.DislikeDeleteRepository

class PendingDeleteReminderWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val repository = DislikeDeleteRepository.getInstance(applicationContext)
        val pendingCount = repository.pendingDeleteQueue.value.size
        val reminderDue = repository.shouldShowMonthlyReminder()
        if (pendingCount == 0 || !reminderDue) return Result.success()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Pending delete reminders", NotificationManager.IMPORTANCE_LOW)
            )
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return Result.success()
        }

        val openQueue = Intent(applicationContext, MainActivity::class.java).apply {
            action = ACTION_OPEN_PENDING_DELETE_QUEUE
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        val contentIntent = PendingIntent.getActivity(
            applicationContext,
            REQUEST_CODE,
            openQueue,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notifications = NotificationManagerCompat.from(applicationContext)
        if (!notifications.areNotificationsEnabled()) return Result.success()

        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Tracks waiting for deletion")
            .setContentText("$pendingCount track(s) are in your pending-delete queue.")
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        return try {
            notifications.notify(NOTIFICATION_ID, notification)
            Result.success()
        } catch (_: SecurityException) {
            Result.success()
        }
    }

    companion object {
        const val WORK_NAME = "pending_delete_queue_reminder"
        const val ACTION_OPEN_PENDING_DELETE_QUEUE = "chromahub.rhythm.app.action.OPEN_PENDING_DELETE_QUEUE"
        private const val CHANNEL_ID = "pending_delete_reminders"
        private const val NOTIFICATION_ID = 4107
        private const val REQUEST_CODE = 4107
    }
}
