package com.smscleaner

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.View
import android.widget.Toast
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

private const val RELEASES = "https://github.com/notashock/sms-cleaner/releases"

/** GitHub redirects /releases/latest to /releases/tag/v1.0.<versionCode>; null if there is no release yet. */
fun releaseCode(redirect: String?): Int? =
    redirect?.let { Regex("/releases/tag/v1\\.0\\.(\\d+)$").find(it) }?.groupValues?.get(1)?.toIntOrNull()

/**
 * Keeps the app up to date from its GitHub releases (CI publishes one for every merge to main).
 * Only the version check and the APK download use the internet; nothing is uploaded.
 * Android itself refuses an APK that isn't signed with the same key as the installed app.
 */
object Updater {
    private const val JOB_ID = 1
    private const val TAG = "SmsCleaner"
    private const val HALF_DAY = 12 * 60 * 60 * 1000L
    private const val RECHECK = 30 * 60 * 1000L
    const val BACKGROUND = "background"

    private val ui = Handler(Looper.getMainLooper())
    private val busy = AtomicBoolean(false)
    @Volatile private var available = 0 // newest version found that is newer than this one, or 0
    @Volatile private var checkedAt = 0L
    private var installOnReturn = false // the user is in Settings, allowing installs

    /** Screens currently showing; an update closes the app, so background installs wait for 0. */
    @Volatile var visibleScreens = 0

    /** Redraws the home screen while it is open. */
    var onChange: (() -> Unit)? = null

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private fun current(ctx: Context) = ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode.toInt()
    private fun changed() { ui.post { onChange?.invoke() } }

    fun schedule(ctx: Context) {
        val js = ctx.getSystemService(JobScheduler::class.java)
        if (js.getPendingJob(JOB_ID) == null) js.schedule(JobInfo.Builder(JOB_ID, ComponentName(ctx, UpdateJob::class.java))
            .setPeriodic(HALF_DAY).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build())
    }

    /** Asks GitHub for the newest release. Off the main thread. */
    private fun check(ctx: Context) {
        val mine = current(ctx)
        if (mine <= 1) return // built on a PC, not by CI: its key and version don't match the releases
        val c = URL("$RELEASES/latest").openConnection() as HttpURLConnection
        try {
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000; c.readTimeout = 15_000
            c.responseCode
            available = releaseCode(c.getHeaderField("Location"))?.takeIf { it > mine } ?: 0
            checkedAt = SystemClock.elapsedRealtime()
        } finally { c.disconnect() }
    }

    /** Home screen opened: look for an update, or carry on with one the user just allowed. */
    fun onHomeOpened(a: Activity) {
        if (installOnReturn) {
            installOnReturn = false
            if (a.packageManager.canRequestPackageInstalls()) return update(a)
        }
        if (checkedAt != 0L && SystemClock.elapsedRealtime() - checkedAt < RECHECK) return
        val ctx = a.applicationContext
        Thread {
            runCatching { check(ctx) }.onFailure { Log.i(TAG, "update check: $it") }
            if (available > 0) changed()
        }.start()
    }

    /** "Update available" card for the home screen, or null when up to date. */
    fun card(a: Activity): View? {
        val code = available
        if (code == 0) return null
        val allowed = a.packageManager.canRequestPackageInstalls()
        return a.card().apply {
            addView(a.label("Update available", 17f, bold = true))
            addView(a.label("Version 1.0.$code is ready. " + if (allowed) "Your texts and what the app learned stay as they are."
                else "Android asks you once to allow installs from SMS Cleaner. After that, new versions can install by themselves.",
                14f, a.col(R.color.subtext)).apply { setPadding(0, a.dp(4), 0, a.dp(12)) })
            addView(android.widget.LinearLayout(a).apply {
                addView(if (busy.get()) a.label("Downloading…", 15f, a.col(R.color.subtext), bold = true)
                    else a.pill("Update", a.col(R.color.accent), a.col(R.color.onAccent)) { update(a) })
            })
        }
    }

    private fun update(a: Activity) {
        if (!a.packageManager.canRequestPackageInstalls()) {
            installOnReturn = true
            runCatching { a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}"))) }
                .onFailure { installOnReturn = false; say(a, "Allow SMS Cleaner under Settings → Install unknown apps.") }
            return
        }
        val code = available
        if (code == 0 || !busy.compareAndSet(false, true)) return
        changed()
        val ctx = a.applicationContext
        Thread {
            runCatching { download(ctx, code)?.let { commit(ctx, it, code, false) } }.onFailure {
                Log.w(TAG, "update", it)
                done()
                say(ctx, "Couldn't download the update. Check your internet and try again.")
            }
        }.start()
    }

    /** The twice-a-day job: installs quietly when Android allows it, otherwise notifies once per version. */
    fun runInBackground(ctx: Context) {
        check(ctx)
        val code = available
        if (code == 0) return
        val quiet = Build.VERSION.SDK_INT >= 31 && ctx.packageManager.canRequestPackageInstalls() &&
            prefs(ctx).getInt("tried", 0) != code // one quiet try per version; if it didn't work, ask instead
        if (!quiet) return notifyReady(ctx, code)
        if (visibleScreens > 0 || !busy.compareAndSet(false, true)) return
        try {
            val session = download(ctx, code) ?: return done()
            if (visibleScreens > 0) { // opened meanwhile: don't close it under the user, the card is there
                ctx.packageManager.packageInstaller.abandonSession(session)
                return done()
            }
            prefs(ctx).edit().putInt("tried", code).commit()
            commit(ctx, session, code, true)
        } catch (e: Exception) { done(); throw e }
    }

    /** Streams the APK straight into an install session and returns its id. */
    private fun download(ctx: Context, code: Int): Int? {
        val pi = ctx.packageManager.packageInstaller
        pi.mySessions.forEach { runCatching { pi.abandonSession(it.sessionId) } } // leftovers of interrupted tries
        val id = pi.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            // Android 12+ lets an app update itself without a prompt once the user allowed installs from it.
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        })
        try {
            val c = URL("$RELEASES/download/v1.0.$code/sms-cleaner.apk").openConnection() as HttpURLConnection
            c.connectTimeout = 15_000; c.readTimeout = 30_000
            try {
                pi.openSession(id).use { s ->
                    s.openWrite("app", 0, -1).use { out ->
                        val n = c.inputStream.use { it.copyTo(out) }
                        val want = c.contentLengthLong
                        check(want < 0 || n == want) { "got $n of $want bytes" }
                        s.fsync(out)
                    }
                }
            } finally { c.disconnect() }
            return id
        } catch (e: Exception) {
            runCatching { pi.abandonSession(id) }
            throw e
        }
    }

    private fun commit(ctx: Context, session: Int, code: Int, background: Boolean) {
        prefs(ctx).edit().putInt("installing", code).commit() // the app is closed during the install
        val result = PendingIntent.getBroadcast(ctx, session,
            Intent(ctx, UpdateReceiver::class.java).putExtra(BACKGROUND, background),
            PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0))
        ctx.packageManager.packageInstaller.openSession(session).use { it.commit(result.intentSender) }
    }

    /** Android's answer to an install that didn't simply go through (a finished one restarts the app instead). */
    fun onInstallResult(ctx: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        Log.i(TAG, "install status $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        done()
        if (status == PackageInstaller.STATUS_SUCCESS) return
        if (intent.getBooleanExtra(BACKGROUND, false)) {
            val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
            runCatching { ctx.packageManager.packageInstaller.abandonSession(id) }
            return notifyReady(ctx, prefs(ctx).getInt("installing", 0))
        }
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val ask = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                runCatching { ctx.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> Unit // the user said no
            PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                say(ctx, "Android refused the update: it doesn't match the installed app.")
            else -> say(ctx, "The update couldn't be installed. Please try again.")
        }
    }

    /** First run of a new version. */
    fun onReplaced(ctx: Context) {
        val mine = current(ctx)
        ctx.getSystemService(NotificationManager::class.java).cancel("update", 0)
        if (prefs(ctx).getInt("installing", 0) == mine) notify(ctx, "SMS Cleaner was updated", "You now have version 1.0.$mine.")
    }

    private fun notifyReady(ctx: Context, code: Int) {
        if (prefs(ctx).getInt("notified", 0) == code) return
        prefs(ctx).edit().putInt("notified", code).apply()
        notify(ctx, "Update available", "SMS Cleaner 1.0.$code is ready. Tap to open the app and install it.")
    }

    private fun notify(ctx: Context, title: String, text: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("updates", "App updates", NotificationManager.IMPORTANCE_LOW))
        nm.notify("update", 0, Notification.Builder(ctx, "updates")
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title).setContentText(text)
            .setContentIntent(PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true).build())
    }

    private fun done() { busy.set(false); changed() }
    private fun say(ctx: Context, s: String) { ui.post { Toast.makeText(ctx, s, Toast.LENGTH_LONG).show() } }
}

class UpdateJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Thread {
            runCatching { Updater.runInBackground(applicationContext) }.onFailure { Log.i("SmsCleaner", "background update: $it") }
            jobFinished(params, false)
        }.start()
        return true
    }
    override fun onStopJob(params: JobParameters) = false // the next period tries again
}

class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) =
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) Updater.onReplaced(ctx) else Updater.onInstallResult(ctx, intent)
}

/** Schedules the update job whenever the app's process starts, and counts the screens on display. */
class App : Application(), Application.ActivityLifecycleCallbacks {
    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(this)
        runCatching { Updater.schedule(this) }
    }
    override fun onActivityStarted(a: Activity) { Updater.visibleScreens++ }
    override fun onActivityStopped(a: Activity) { Updater.visibleScreens-- }
    override fun onActivityCreated(a: Activity, b: Bundle?) = Unit
    override fun onActivityResumed(a: Activity) = Unit
    override fun onActivityPaused(a: Activity) = Unit
    override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
    override fun onActivityDestroyed(a: Activity) = Unit
}
