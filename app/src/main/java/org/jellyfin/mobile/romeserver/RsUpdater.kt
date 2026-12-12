package org.jellyfin.mobile.romeserver

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.getSystemService
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jellyfin.mobile.BuildConfig
import org.jellyfin.mobile.MainActivity
import org.jellyfin.mobile.romeserver.net.RsBridge
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Romeserver: Updates der App direkt aus der App.
 *
 * Fragt die neueste Veröffentlichung auf GitHub (öffentlich, ohne Schlüssel), lädt die APK, prüft, dass sie von uns
 * signiert ist und eine neuere Version derselben App enthält, und übergibt sie an Androids Paket-Installer. Die Webseite
 * (romeserver-extras) zeigt das alles an: sie ruft über NativeInterface [check]/[start]/[cancel] auf und bekommt jeden
 * Zustand als JSON über `window.__rsUpdate(...)`.
 *
 * Zustände: none · available · download (p) · ready · permission · install · error (msg)
 */
@SuppressLint("StaticFieldLeak") // nur der Application-Context
object RsUpdater {
    private const val REPO = "Ottarus64/jellyfin-android"
    private const val API = "https://api.github.com/repos/$REPO/releases/latest"
    private const val CHECK_EVERY_MS = 6 * 60 * 60_000L
    private const val PREFS = "rs_update"
    private const val KEY_LAST = "last"
    private const val KEY_AT = "at"
    private const val KEY_INSTALLING = "installing"
    private const val CHANNEL = "rs_update"
    private const val NOTIFY_ID = 7311
    const val ACTION_STATUS = "at.romeserver.app.UPDATE_STATUS"

    private lateinit var app: Context
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "rs-update").apply { isDaemon = true } }
    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    @Volatile private var latest: JSONObject? = null // letzte Antwort von GitHub (aufbereitet)
    @Volatile private var state: JSONObject = JSONObject().put("state", "none")
    @Volatile private var cancelled = false
    @Volatile private var busy = false
    @Volatile private var waitingForPermission: File? = null

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        prefs().getString(KEY_LAST, null)?.let { runCatching { latest = JSONObject(it) } }
    }

    private fun prefs() = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    val currentVersion: String get() = BuildConfig.VERSION_NAME

    /** Für die Einstellungen: welche App-Version läuft */
    fun info(): JSONObject = JSONObject()
        .put("version", currentVersion)
        .put("code", BuildConfig.VERSION_CODE)
        .put("state", state)

    // ---- Versionen vergleichen (1.0.17 < 1.0.18 < 1.1.0) ----
    private fun parts(v: String): List<Int>? {
        val p = v.trim().removePrefix("rs-").removePrefix("v").split('.')
        if (p.isEmpty() || p.size > 4) return null
        return p.map { it.toIntOrNull() ?: return null }
    }

    private fun newer(candidate: String, current: String): Boolean {
        val a = parts(candidate) ?: return false
        val b = parts(current) ?: return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun push(s: JSONObject) {
        state = s
        RsBridge.pushUpdate(s.toString())
    }

    private fun availableState(rel: JSONObject): JSONObject = JSONObject()
        .put("state", "available")
        .put("current", currentVersion)
        .put("latest", rel.optString("version"))
        .put("size", rel.optLong("size"))
        .put("date", rel.optString("date"))
        .put("notes", rel.optJSONArray("notes") ?: JSONArray())

    /** Nach Updates sehen. force = sofort fragen (Knopf in den Einstellungen), sonst höchstens alle 6 Stunden. */
    fun check(force: Boolean) {
        if (busy) {
            push(state)
            return
        }
        io.execute {
            val fresh = SystemClock.elapsedRealtime() // (nur für die Dauer im Log)
            val age = System.currentTimeMillis() - prefs().getLong(KEY_AT, 0L)
            var rel = latest
            var error: String? = null
            if (force || rel == null || age > CHECK_EVERY_MS || age < 0) {
                try {
                    rel = fetchLatest()
                    latest = rel
                    prefs().edit().putString(KEY_LAST, rel.toString()).putLong(KEY_AT, System.currentTimeMillis()).apply()
                } catch (e: IOException) {
                    Timber.i("Romeserver: Update-Prüfung gescheitert (%s)", e.message)
                    error = "Keine Verbindung zu GitHub"
                } catch (e: org.json.JSONException) {
                    Timber.w(e, "Romeserver: Update-Antwort unlesbar")
                    error = "Antwort von GitHub nicht lesbar"
                }
            }
            Timber.i("Romeserver: Update-Prüfung %d ms, neueste %s, läuft %s", SystemClock.elapsedRealtime() - fresh, rel?.optString("version"), currentVersion)
            when {
                busy -> push(state)
                rel != null && newer(rel.optString("version"), currentVersion) && rel.optString("url").isNotEmpty() -> push(availableState(rel))
                error != null && force -> push(JSONObject().put("state", "error").put("msg", error).put("phase", "check"))
                else -> push(JSONObject().put("state", "none").put("current", currentVersion))
            }
        }
    }

    @Throws(IOException::class)
    private fun fetchLatest(): JSONObject {
        val req = Request.Builder().url(API)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Romeserver-App/$currentVersion")
            .build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IOException("HTTP ${res.code}")
            val j = JSONObject(res.body?.string().orEmpty())
            val tag = j.optString("tag_name")
            val asset = j.optJSONArray("assets")?.let { arr ->
                (0 until arr.length()).map { arr.getJSONObject(it) }.firstOrNull { it.optString("name").endsWith(".apk") }
            }
            // Notizen: eine Zeile je Änderung („• …“), höchstens 12
            val notes = JSONArray()
            j.optString("body").lines().map { it.trim().removePrefix("•").removePrefix("-").removePrefix("*").trim() }
                .filter { it.isNotEmpty() && !it.startsWith("Gebaut aus") }
                .take(12).forEach { notes.put(it) }
            if (notes.length() == 0) {
                Regex("""\((.+)\)\s*$""").find(j.optString("body"))?.groupValues?.get(1)?.let { notes.put(it) }
            }
            return JSONObject()
                .put("version", tag.removePrefix("rs-"))
                .put("url", asset?.optString("browser_download_url").orEmpty())
                .put("size", asset?.optLong("size") ?: 0L)
                .put("date", j.optString("published_at"))
                .put("notes", notes)
        }
    }

    /** Herunterladen und installieren (Knopf „Aktualisieren“). */
    fun start() {
        val rel = latest ?: return check(true)
        if (busy) return
        val ready = apkFile(rel.optString("version"))
        if (ready.exists() && ready.length() == rel.optLong("size") && rel.optLong("size") > 0) {
            io.execute { verifyAndInstall(ready, rel) }
            return
        }
        busy = true
        cancelled = false
        io.execute {
            try {
                download(rel, ready)
                if (cancelled) {
                    ready.delete()
                    push(availableState(rel))
                } else {
                    verifyAndInstall(ready, rel)
                }
            } catch (e: IOException) {
                ready.delete()
                Timber.w(e, "Romeserver: Update-Download gescheitert")
                push(
                    if (cancelled) availableState(rel)
                    else JSONObject().put("state", "error").put("msg", "Download unterbrochen").put("phase", "download"),
                )
            } finally {
                busy = false
            }
        }
    }

    fun cancel() {
        cancelled = true
    }

    private fun apkFile(version: String): File = File(File(app.cacheDir, "update"), "Romeserver-$version.apk")

    @Throws(IOException::class)
    private fun download(rel: JSONObject, target: File) {
        val dir = target.parentFile!!
        dir.mkdirs()
        dir.listFiles()?.forEach { if (it != target) it.delete() } // alte Stände weg
        val part = File(dir, target.name + ".part")
        val req = Request.Builder().url(rel.optString("url")).header("User-Agent", "Romeserver-App/$currentVersion").build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IOException("HTTP ${res.code}")
            val body = res.body ?: throw IOException("leere Antwort")
            val total = body.contentLength().takeIf { it > 0 } ?: rel.optLong("size")
            var done = 0L
            var lastPush = 0L
            push(JSONObject().put("state", "download").put("p", 0.0).put("total", total))
            body.byteStream().use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelled) throw IOException("abgebrochen")
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastPush > 120) {
                            lastPush = now
                            push(JSONObject().put("state", "download").put("p", if (total > 0) done.toDouble() / total else 0.0).put("done", done).put("total", total))
                        }
                    }
                }
            }
            if (total > 0 && done != total) throw IOException("unvollständig ($done/$total)")
        }
        if (!part.renameTo(target)) throw IOException("Datei nicht speicherbar")
        push(JSONObject().put("state", "download").put("p", 1.0))
    }

    // ---- prüfen: gleiche App, neuere Version, unser Schlüssel ----
    @Suppress("DEPRECATION")
    private fun signatures(info: PackageInfo?): Set<String> {
        info ?: return emptySet()
        val sigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory }
        } else {
            info.signatures
        } ?: return emptySet()
        val md = MessageDigest.getInstance("SHA-256")
        return sigs.map { md.digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } }.toSet()
    }

    @Suppress("DEPRECATION")
    private fun verify(file: File): String? {
        val pm = app.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val apk = pm.getPackageArchiveInfo(file.path, flags) ?: return "Datei ist keine gültige App"
        if (apk.packageName != app.packageName) return "Falsche App in der Datei"
        val mine = pm.getPackageInfo(app.packageName, flags)
        val apkCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) apk.longVersionCode else apk.versionCode.toLong()
        val myCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) mine.longVersionCode else mine.versionCode.toLong()
        if (apkCode <= myCode) return "Diese Version ist schon installiert"
        // (bei Android < 9 liefert die Archiv-Abfrage keine Signatur – dann prüft Android selbst beim Installieren)
        val a = signatures(apk)
        val m = signatures(mine)
        if (a.isNotEmpty() && m.isNotEmpty() && a.intersect(m).isEmpty()) return "Signatur passt nicht – Update verworfen"
        return null
    }

    private fun canInstall(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || app.packageManager.canRequestPackageInstalls()

    private fun verifyAndInstall(file: File, rel: JSONObject) {
        val problem = try {
            verify(file)
        } catch (e: RuntimeException) {
            Timber.w(e, "Romeserver: Update-Prüfung der Datei gescheitert")
            "Datei ließ sich nicht prüfen"
        }
        if (problem != null) {
            file.delete()
            push(JSONObject().put("state", "error").put("msg", problem).put("phase", "verify"))
            return
        }
        if (!canInstall()) {
            // Android fragt einmal, ob diese App Updates installieren darf → Einstellung öffnen, danach geht es von selbst weiter
            waitingForPermission = file
            push(JSONObject().put("state", "permission").put("latest", rel.optString("version")))
            try {
                app.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + app.packageName))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            } catch (e: RuntimeException) {
                Timber.w(e, "Romeserver: Einstellung „Unbekannte Apps“ nicht zu öffnen")
            }
            return
        }
        install(file, rel)
    }

    /** MainActivity.onResume: zurück aus der Einstellung „Unbekannte Apps installieren“ */
    fun onResume() {
        if (!::app.isInitialized) return
        val file = waitingForPermission ?: return
        val rel = latest ?: return
        if (canInstall()) {
            waitingForPermission = null
            io.execute { install(file, rel) }
        } else {
            push(JSONObject().put("state", "ready").put("latest", rel.optString("version")).put("needsPermission", true))
        }
    }

    /** (rs-1.0.54) Bescheid an die Seite: Installation beginnt (false) / abgebrochen (true) – siehe SplashHandoff.beforeUpdate */
    @Volatile var installHook: ((aborted: Boolean) -> Unit)? = null

    private fun install(file: File, rel: JSONObject) {
        push(JSONObject().put("state", "install").put("latest", rel.optString("version")))
        try {
            val installer = app.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(app.packageName)
                setSize(file.length())
                // ab Android 12: hat die App sich schon einmal selbst aktualisiert, geht es ohne Rückfrage
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            val id = installer.createSession(params)
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val intent = Intent(app, RsUpdateReceiver::class.java).setAction(ACTION_STATUS).setPackage(app.packageName)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
                val pending = PendingIntent.getBroadcast(app, id, intent, flags)
                prefs().edit().putString(KEY_INSTALLING, rel.optString("version")).apply()
                runCatching { installHook?.invoke(false) }
                session.commit(pending.intentSender)
            }
        } catch (e: Exception) {
            Timber.e(e, "Romeserver: Installation nicht zu starten")
            push(JSONObject().put("state", "error").put("msg", "Installation ließ sich nicht starten").put("phase", "install"))
        }
    }

    /** Rückmeldung des Installers */
    internal fun onStatus(context: Context, intent: Intent) {
        init(context)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val rel = latest
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirm != null) {
                    try {
                        context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (e: RuntimeException) {
                        Timber.w(e, "Romeserver: Bestätigung des Installers nicht zu öffnen")
                        if (rel != null) push(JSONObject().put("state", "ready").put("latest", rel.optString("version")))
                    }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> Unit // (die App wird ersetzt – Meldung kommt nach dem Neustart)
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                // abgebrochen → Datei liegt noch, ein Antippen genügt
                prefs().edit().remove(KEY_INSTALLING).apply()
                runCatching { installHook?.invoke(true) }
                if (rel != null) push(JSONObject().put("state", "ready").put("latest", rel.optString("version")))
            }
            else -> {
                prefs().edit().remove(KEY_INSTALLING).apply()
                runCatching { installHook?.invoke(true) }
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                Timber.w("Romeserver: Installation gescheitert (%d): %s", status, msg)
                val text = when (status) {
                    PackageInstaller.STATUS_FAILURE_STORAGE -> "Zu wenig Speicher frei"
                    PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "Passt nicht zur installierten App"
                    PackageInstaller.STATUS_FAILURE_BLOCKED -> "Vom System blockiert"
                    else -> "Installation gescheitert"
                }
                push(JSONObject().put("state", "error").put("msg", text).put("phase", "install"))
            }
        }
    }

    /** Nach dem Ersetzen der App (MY_PACKAGE_REPLACED): kurz melden, dass das Update drauf ist – Antippen öffnet die App. */
    internal fun onReplaced(context: Context) {
        init(context)
        val p = prefs()
        val v = p.getString(KEY_INSTALLING, null) ?: return
        p.edit().remove(KEY_INSTALLING).apply()
        File(app.cacheDir, "update").deleteRecursively()
        if (v != currentVersion) return
        try {
            val nm = context.getSystemService<NotificationManager>() ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "App-Updates", NotificationManager.IMPORTANCE_DEFAULT).apply { setShowBadge(false) })
            }
            val open = PendingIntent.getActivity(
                context, 0,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val n = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Romeserver ist aktualisiert")
                .setContentText("Version $v · Antippen zum Öffnen")
                .setContentIntent(open)
                .setAutoCancel(true)
                .setTimeoutAfter(10 * 60_000L)
                .build()
            nm.notify(NOTIFY_ID, n)
        } catch (e: RuntimeException) {
            Timber.w(e, "Romeserver: Update-Meldung nicht möglich")
        }
    }

    /** App läuft (wieder): Meldung „aktualisiert“ wegräumen */
    fun clearNotice() {
        if (!::app.isInitialized) return
        runCatching { app.getSystemService<NotificationManager>()?.cancel(NOTIFY_ID) }
    }

    /** Aktuellen Zustand an die Webseite (z. B. nach dem Neuladen der Seite während eines Downloads) */
    fun replay() {
        if (state.optString("state") != "none") push(state)
    }
}

class RsUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            RsUpdater.ACTION_STATUS -> RsUpdater.onStatus(context, intent)
            Intent.ACTION_MY_PACKAGE_REPLACED -> RsUpdater.onReplaced(context)
        }
    }
}
