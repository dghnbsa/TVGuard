package com.tvguard.box.monitor

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import java.util.Locale

data class InstalledAppInfo(
    val packageName: String,
    val appName: String
)

object AppBlockerCatalog {

    // Common Android TV / Android Box entertainment app shortcuts
    val SHORTCUTS: Map<String, List<String>> = mapOf(
        "youtube" to listOf(
            "com.google.android.youtube.tv",
            "com.google.android.youtube",
            "com.google.android.youtube.tvkids",
            "com.google.android.youtube.tvmusic",
            "com.liskovsoft.smarttubetv.beta",
            "com.liskovsoft.smarttubetv",
            "com.liskovsoft.smarttubetv2",
            "com.yuliskov.smarttubetv",
            "com.teamsmart.videomanager.tv",
            "com.tizentube.cobalt",
            "app.revanced.android.youtube",
            "app.rvx.android.youtube"
        ),
        "yt" to listOf(
            "com.google.android.youtube.tv",
            "com.google.android.youtube",
            "com.google.android.youtube.tvkids",
            "com.google.android.youtube.tvmusic",
            "com.liskovsoft.smarttubetv.beta",
            "com.liskovsoft.smarttubetv",
            "com.liskovsoft.smarttubetv2",
            "com.yuliskov.smarttubetv",
            "com.teamsmart.videomanager.tv",
            "com.tizentube.cobalt",
            "app.revanced.android.youtube",
            "app.rvx.android.youtube"
        ),
        "smarttube" to listOf(
            "com.liskovsoft.smarttubetv.beta",
            "com.liskovsoft.smarttubetv",
            "com.teamsmart.videomanager.tv"
        ),
        "youtubekids" to listOf(
            "com.google.android.youtube.tvkids",
            "com.google.android.apps.youtube.kids"
        ),
        "netflix" to listOf(
            "com.netflix.ninja",
            "com.netflix.mediaclient"
        ),
        "tiktok" to listOf(
            "com.tiktok.tv",
            "com.zhiliaoapp.musically",
            "com.ss.android.ugc.trill"
        ),
        "fptplay" to listOf(
            "com.fptplay.activity",
            "net.fptplay.ottbox",
            "com.fpt.fptplay"
        ),
        "vieon" to listOf(
            "com.vieon.tv",
            "com.vieon.app",
            "vn.vieon.tv"
        ),
        "tv360" to listOf(
            "com.viettel.tv360.tv",
            "com.viettel.tv360"
        ),
        "vtvgo" to listOf(
            "vn.vtv.vtvgo.tv",
            "vn.vtv.vtvgo"
        ),
        "kplus" to listOf(
            "vn.kplus.tv",
            "vn.kplus.app"
        ),
        "spotify" to listOf(
            "com.spotify.tv.android",
            "com.spotify.music"
        ),
        "facebook" to listOf(
            "com.facebook.katana",
            "com.facebook.lite",
            "com.facebook.tv"
        ),
        "chrome" to listOf(
            "com.android.chrome"
        )
    )

    fun listInstalledLaunchableApps(context: Context): List<InstalledAppInfo> {
        val pm = context.packageManager
        val found = LinkedHashMap<String, String>()

        val intents = listOf(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        )

        for (intent in intents) {
            val resolved = try {
                pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            } catch (_: Exception) {
                emptyList()
            }
            for (ri in resolved) {
                val pkg = ri.activityInfo?.packageName ?: continue
                if (pkg == context.packageName) continue
                if (!found.containsKey(pkg)) {
                    val label = ri.loadLabel(pm)?.toString()?.trim().orEmpty().ifEmpty { pkg }
                    found[pkg] = label
                }
            }
        }

        return found.entries
            .map { InstalledAppInfo(it.key, it.value) }
            .sortedBy { it.appName.lowercase(Locale.US) }
    }

    /**
     * Resolves a user query (shortcut like "youtube", partial app name like "netflix", or raw package name)
     * into one or more package names to block or unblock.
     */
    fun resolvePackages(context: Context, query: String): List<String> {
        val q = query.trim().lowercase(Locale.US)
        if (q.isBlank()) return emptyList()

        val result = LinkedHashSet<String>()

        // 1. Check built-in shortcuts
        SHORTCUTS[q]?.let { result.addAll(it) }

        // 2. Match installed launchable apps by name or package substring
        val installed = listInstalledLaunchableApps(context)
        for (app in installed) {
            if (app.packageName.equals(q, ignoreCase = true) ||
                app.appName.lowercase(Locale.US).contains(q) ||
                app.packageName.lowercase(Locale.US).contains(q)
            ) {
                result.add(app.packageName)
            }
        }

        // 3. If it looks like an explicit package name (e.g. com.foo.bar), always include it
        if (q.contains(".") && !q.contains(" ")) {
            result.add(query.trim())
        }

        return result.toList()
    }
}
