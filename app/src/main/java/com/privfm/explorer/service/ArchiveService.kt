// SPDX-License-Identifier: GPL-3.0-or-later
package com.privfm.explorer.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.privfm.explorer.R
import com.privfm.explorer.fs.ArchiveUtil
import com.privfm.explorer.fs.ClipboardHolder
import com.privfm.explorer.fs.PrivilegedFileSystem
import com.privfm.explorer.shell.ShellManager
import com.privfm.explorer.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 圧縮/展開のような時間のかかる操作をフォアグラウンドサービスとして実行する。
 * Activityがバックグラウンドに回っても処理がOSに殺されないようにし、
 * 進捗を通知で示す(POST_NOTIFICATIONS / FOREGROUND_SERVICE 権限を利用)。
 * 完了後はブロードキャストで呼び出し元に結果を通知する。
 *
 * 複数ジョブは直列に実行する。並行実行すると通知の取り合いや、
 * 圧縮対象の差し替わりが起きるため。プロセスが殺された場合は
 * ジョブも失われる(再起動後の自動再開はしない)。
 */
class ArchiveService : Service() {

    private val job = Job()
    private val scope = CoroutineScope(Dispatchers.IO + job)
    private val mutex = Mutex()
    private val activeJobs = AtomicInteger(0)
    private val cancelFlags = mutableListOf<AtomicBoolean>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            synchronized(cancelFlags) { cancelFlags.forEach { it.set(true) } }
            return START_NOT_STICKY
        }
        ensureChannel()
        startForeground(NOTIFICATION_ID, buildNotification("処理を実行しています…", ongoing = true))

        val action = intent?.getStringExtra(EXTRA_ACTION)
        val runAsPackage = intent?.getStringExtra(EXTRA_RUN_AS_PACKAGE)
        val sourcePath = intent?.getStringExtra(EXTRA_SOURCE_PATH)
        val destPath = intent?.getStringExtra(EXTRA_DEST_PATH)
        val refreshPath = intent?.getStringExtra(EXTRA_REFRESH_PATH)
        val level = intent?.getIntExtra(EXTRA_LEVEL, -1) ?: -1
        val deleteAfter = intent?.getBooleanExtra(EXTRA_DELETE_AFTER, false) ?: false
        val password = intent?.getStringExtra(EXTRA_PASSWORD)
        val encryption = ArchiveUtil.Encryption.entries.find {
            it.name == intent?.getStringExtra(EXTRA_ENCRYPTION)
        } ?: ArchiveUtil.Encryption.NONE
        val splitBytes = intent?.getLongExtra(EXTRA_SPLIT_BYTES, 0L) ?: 0L
        val formatName = intent?.getStringExtra(EXTRA_FORMAT)
        val onlyEntry = intent?.getStringExtra(EXTRA_ONLY_ENTRY)
        val sevenZMethod = intent?.getStringExtra(EXTRA_SEVEN_Z_METHOD) ?: "LZMA2"
        val charsetName = intent?.getStringExtra(EXTRA_CHARSET) ?: "UTF-8"
        val cancelFlag = AtomicBoolean(false)
        synchronized(cancelFlags) { cancelFlags += cancelFlag }
        // 圧縮対象は開始時点で取り出して空にする(後続ジョブとの差し替わり防止)
        val entries = if (action == ACTION_COMPRESS) ClipboardHolder.takeArchiveTargets() else emptyList()
        activeJobs.incrementAndGet()

        scope.launch {
            val result: Result<Unit> = try {
                mutex.withLock {
                    runJob(
                        action, runAsPackage, sourcePath, destPath, entries, level, deleteAfter,
                        password, encryption, splitBytes, formatName, onlyEntry, cancelFlag,
                        sevenZMethod, charsetName
                    )
                }
            } catch (e: Throwable) {
                // OutOfMemoryError等でも前景サービスを残さず失敗として通知する
                Result.failure(IllegalStateException(e.message ?: e.javaClass.simpleName))
            }

            val resultIntent = Intent(BROADCAST_ACTION).apply {
                setPackage(packageName)
                putExtra(EXTRA_SUCCESS, result.isSuccess)
                putExtra(EXTRA_MESSAGE, result.exceptionOrNull()?.message)
                putExtra(EXTRA_REFRESH_PATH, refreshPath)
            }
            sendBroadcast(resultIntent)

            synchronized(cancelFlags) { cancelFlags -= cancelFlag }
            val remaining = activeJobs.decrementAndGet()
            val nm = getSystemService(NotificationManager::class.java)
            if (remaining <= 0) {
                nm.notify(
                    NOTIFICATION_ID,
                    buildNotification(
                        if (result.isSuccess) "完了しました"
                        else "失敗しました: ${result.exceptionOrNull()?.message}",
                        ongoing = false
                    )
                )
                stopForeground(STOP_FOREGROUND_DETACH)
                stopSelf(startId)
            } else {
                nm.notify(
                    NOTIFICATION_ID,
                    buildNotification("処理を実行しています…(残り${remaining}件)", ongoing = true)
                )
            }
        }
        return START_NOT_STICKY
    }

    private fun runJob(
        action: String?,
        runAsPackage: String?,
        sourcePath: String?,
        destPath: String?,
        entries: List<com.privfm.explorer.fs.FileEntry>,
        level: Int = -1,
        deleteAfter: Boolean = false,
        password: String? = null,
        encryption: ArchiveUtil.Encryption = ArchiveUtil.Encryption.NONE,
        splitBytes: Long = 0L,
        formatName: String? = null,
        onlyEntry: String? = null,
        cancelFlag: AtomicBoolean = AtomicBoolean(false),
        sevenZMethod: String = "LZMA2",
        charsetName: String = "UTF-8"
    ): Result<Unit> {
        if (destPath.isNullOrBlank()) {
            return Result.failure(IllegalArgumentException("出力先が指定されていません"))
        }
        val fs = PrivilegedFileSystem(ShellManager.current(), runAsPackage)
        val nm = getSystemService(NotificationManager::class.java)
        var lastNotifyMillis = 0L
        val progress = ArchiveUtil.Progress { done, total, label ->
            val now = System.currentTimeMillis()
            if (now - lastNotifyMillis >= 100L) {
                lastNotifyMillis = now
                val text = if (total > 0) {
                    "処理中 $done/$total: $label"
                } else {
                    "処理中 ${done}件: $label"
                }
                nm.notify(
                    NOTIFICATION_ID,
                    buildNotification(text, ongoing = true, progressDone = done, progressTotal = total)
                )
            }
        }
        return when (action) {
            ACTION_COMPRESS -> {
                if (entries.isEmpty()) {
                    Result.failure(IllegalArgumentException("圧縮対象がありません(プロセス再起動で失われた可能性があります)"))
                } else {
                    val format = ArchiveUtil.Format.entries.find { it.name == formatName }
                        ?: ArchiveUtil.detectFormat(destPath) ?: ArchiveUtil.Format.ZIP
                    val result = ArchiveUtil.compress(
                        fs, entries, destPath, format, progress,
                        ArchiveUtil.CompressOptions(
                            level = level,
                            password = password,
                            encryption = encryption,
                            splitBytes = splitBytes,
                            sevenZMethod = sevenZMethod,
                            charsetName = charsetName,
                            isCancelled = { cancelFlag.get() }
                        )
                    )
                    if (result.isSuccess && deleteAfter) {
                        val failed = entries.filter {
                            fs.delete(it.path, recursive = it.isDirectory).isFailure
                        }
                        if (failed.isNotEmpty()) {
                            Result.failure(
                                IllegalStateException("圧縮は完了しましたが元ファイル${failed.size}件を削除できませんでした")
                            )
                        } else result
                    } else result
                }
            }
            ACTION_EXTRACT -> {
                if (sourcePath.isNullOrBlank()) {
                    Result.failure(IllegalArgumentException("展開元が指定されていません"))
                } else {
                    ArchiveUtil.extract(
                        fs, sourcePath, destPath, progress = progress,
                        password = password,
                        isCancelled = { cancelFlag.get() },
                        onlyEntry = onlyEntry
                    )
                }
            }
            else -> Result.failure(IllegalArgumentException("不明な操作: $action"))
        }
    }

    override fun onDestroy() {
        job.cancel()
        super.onDestroy()
    }

    private fun buildNotification(
        text: String,
        ongoing: Boolean,
        progressDone: Int = 0,
        progressTotal: Int = 0
    ): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("PrivFileManager")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_file)
            .setContentIntent(contentIntent)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        if (ongoing) {
            val cancelIntent = PendingIntent.getService(
                this, 1,
                Intent(this, ArchiveService::class.java).setAction(ACTION_CANCEL),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, "キャンセル", cancelIntent)
            if (progressTotal > 0) {
                builder.setProgress(progressTotal, progressDone, false)
            } else {
                builder.setProgress(0, 0, true)
            }
        }
        return builder.build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "ファイル操作", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
    }

    companion object {
        const val ACTION_COMPRESS = "compress"
        const val ACTION_EXTRACT = "extract"
        const val ACTION_CANCEL = "com.privfm.explorer.ARCHIVE_CANCEL"

        const val EXTRA_ACTION = "extra_action"
        const val EXTRA_RUN_AS_PACKAGE = "extra_run_as_package"
        const val EXTRA_SOURCE_PATH = "extra_source_path"
        const val EXTRA_DEST_PATH = "extra_dest_path"
        const val EXTRA_REFRESH_PATH = "extra_refresh_path"
        const val EXTRA_LEVEL = "extra_level"
        const val EXTRA_DELETE_AFTER = "extra_delete_after"
        const val EXTRA_PASSWORD = "extra_password"
        const val EXTRA_ENCRYPTION = "extra_encryption"
        const val EXTRA_SPLIT_BYTES = "extra_split_bytes"
        const val EXTRA_FORMAT = "extra_format"
        const val EXTRA_ONLY_ENTRY = "extra_only_entry"
        const val EXTRA_SEVEN_Z_METHOD = "extra_seven_z_method"
        const val EXTRA_CHARSET = "extra_charset"

        const val EXTRA_SUCCESS = "extra_success"
        const val EXTRA_MESSAGE = "extra_message"
        const val BROADCAST_ACTION = "com.privfm.explorer.ARCHIVE_RESULT"

        private const val CHANNEL_ID = "archive_ops"
        private const val NOTIFICATION_ID = 42
    }
}
