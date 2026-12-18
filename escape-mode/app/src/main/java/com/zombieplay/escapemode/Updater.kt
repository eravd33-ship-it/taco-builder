package com.zombieplay.escapemode

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Self-update from the GitHub releases of the project.
 * The build workflow publishes each version as a release tagged escape-mode-v<versionCode>
 * with the signed APK attached.
 */
object Updater {
    private const val REPO = "eravd33-ship-it/taco-builder"
    private const val TAG_PREFIX = "escape-mode-v"

    data class Release(val code: Long, val name: String, val apkUrl: String, val notes: String)

    fun currentCode(ctx: Context): Long =
        PackageInfoCompat.getLongVersionCode(ctx.packageManager.getPackageInfo(ctx.packageName, 0))

    fun currentName(ctx: Context): String =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"

    /** The newest published version, or null. Blocking: call off the main thread. */
    fun fetchLatest(): Release? {
        val conn = URL("https://api.github.com/repos/$REPO/releases?per_page=30").openConnection() as HttpURLConnection
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.connectTimeout = 15_000
        conn.readTimeout = 15_000
        try {
            if (conn.responseCode != 200) return null
            val arr = JSONArray(conn.inputStream.bufferedReader().use { it.readText() })
            var best: Release? = null
            for (i in 0 until arr.length()) {
                val r = arr.getJSONObject(i)
                if (r.optBoolean("draft") || r.optBoolean("prerelease")) continue
                val tag = r.optString("tag_name")
                if (!tag.startsWith(TAG_PREFIX)) continue
                val code = tag.removePrefix(TAG_PREFIX).toLongOrNull() ?: continue
                val assets = r.optJSONArray("assets") ?: continue
                val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
                    .firstOrNull { it.optString("name").endsWith(".apk") } ?: continue
                if (best == null || code > best.code) {
                    best = Release(
                        code = code,
                        name = r.optString("name", tag),
                        apkUrl = apk.getString("browser_download_url"),
                        notes = r.optString("body", ""),
                    )
                }
            }
            return best
        } finally {
            conn.disconnect()
        }
    }

    fun newerThanInstalled(ctx: Context): Release? =
        fetchLatest()?.takeIf { it.code > currentCode(ctx) }

    /** Downloads the APK into the app's cache. Blocking: call off the main thread. */
    fun download(ctx: Context, release: Release): File {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val target = File(dir, "escape-mode-${release.code}.apk")
        val conn = URL(release.apkUrl).openConnection() as HttpURLConnection // follows GitHub's redirect
        conn.connectTimeout = 20_000
        conn.readTimeout = 60_000
        try {
            if (conn.responseCode != 200) throw IllegalStateException("HTTP ${conn.responseCode}")
            conn.inputStream.use { inp -> target.outputStream().use { inp.copyTo(it) } }
        } finally {
            conn.disconnect()
        }
        return target
    }

    fun installIntent(ctx: Context, apk: File): Intent {
        val uri: Uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", apk)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
