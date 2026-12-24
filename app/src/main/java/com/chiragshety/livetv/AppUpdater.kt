package com.chiragshety.livetv

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal class AppUpdater(
    private val activity: AppCompatActivity,
    private val scope: CoroutineScope
) {
    private val app = activity.applicationContext
    private var resumed = false
    private var prompt: AlertDialog? = null
    private var ready: Pair<Release, File>? = null
    private var awaitingPermission = false
    private var busy = false

    fun start() {
        scope.launch {
            delay(2200) // Keep the existing launch animation unobstructed.
            while (true) {
                if (resumed && ready == null && !busy) {
                    try {
                        ready = withContext(Dispatchers.IO) { UpdateFeed.check(app) }
                        showIfReady()
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        // A missing release, a failed check or an offline TV must not block playback.
                    }
                }
                delay(6L * 60 * 60 * 1000)
            }
        }
    }

    fun resume() {
        resumed = true
        if (awaitingPermission) {
            awaitingPermission = false
            if (canInstall()) install() else {
                ready = null
                Toast.makeText(app, R.string.permission_denied, Toast.LENGTH_LONG).show()
            }
        } else showIfReady()
    }

    fun pause() { resumed = false }

    fun close() {
        prompt?.dismiss()
        prompt = null
    }

    private fun canInstall() = Build.VERSION.SDK_INT < 26 ||
        app.packageManager.canRequestPackageInstalls()

    private fun showIfReady() {
        val release = ready?.first ?: return
        if (!resumed || busy || prompt != null || activity.isFinishing || activity.isDestroyed) return
        prompt = AlertDialog.Builder(activity)
            .setTitle(R.string.update_ready)
            .setMessage(activity.getString(R.string.update_version, release.name))
            .setPositiveButton(R.string.install_update) { _, _ ->
                try {
                    if (canInstall()) install() else {
                        awaitingPermission = true
                        activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + app.packageName)))
                    }
                } catch (_: Exception) {
                    awaitingPermission = false
                    ready = null
                    Toast.makeText(app, R.string.install_failed, Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton(R.string.later) { _, _ -> ready = null }
            .setOnCancelListener { ready = null }
            .setOnDismissListener { prompt = null }
            .show()
    }

    private fun install() {
        val (release, file) = ready ?: return
        ready = null
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    UpdateFeed.verify(app, file, release)
                    val installer = app.packageManager.packageInstaller
                    val params = PackageInstaller.SessionParams(
                        PackageInstaller.SessionParams.MODE_FULL_INSTALL
                    ).apply {
                        setAppPackageName(app.packageName)
                        setSize(release.size)
                        if (Build.VERSION.SDK_INT >= 31) {
                            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
                        }
                    }
                    val id = installer.createSession(params)
                    try {
                        installer.openSession(id).use { session ->
                            session.openWrite("base.apk", 0, release.size).use { target ->
                                file.inputStream().use { it.copyTo(target) }
                                session.fsync(target)
                            }
                            // PackageInstaller adds its status and confirmation intent to this callback.
                            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                            val result = PendingIntent.getBroadcast(app, id,
                                Intent(app, InstallResult::class.java), flags)
                            session.commit(result.intentSender)
                        }
                    } catch (error: Exception) {
                        runCatching { installer.abandonSession(id) }
                        throw error
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                Toast.makeText(app, R.string.install_failed, Toast.LENGTH_LONG).show()
            } finally {
                busy = false
            }
        }
    }
}

class InstallResult : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirm != null) {
                    try {
                        context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        return
                    } catch (_: RuntimeException) {
                        // Some TV firmware has no package installer UI.
                    }
                }
            }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> return
        }
        Toast.makeText(context, R.string.install_failed, Toast.LENGTH_LONG).show()
    }
}
