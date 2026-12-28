package com.example.appsearch

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import java.text.Normalizer

data class LaunchableApp(
    val label: String,
    val packageName: String,
    val icon: Drawable,
)

class AppRepository(private val context: Context) {

    fun loadLaunchableApps(): List<LaunchableApp> {
        val pm = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(launcherIntent, PackageManager.MATCH_ALL)
            .mapNotNull { resolveInfo ->
                val packageName = resolveInfo.activityInfo.packageName
                if (packageName == context.packageName) {
                    null
                } else {
                    LaunchableApp(
                        label = resolveInfo.loadLabel(pm).toString(),
                        packageName = packageName,
                        icon = resolveInfo.loadIcon(pm),
                    )
                }
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    fun filter(apps: List<LaunchableApp>, query: String): List<LaunchableApp> {
        val normalizedQuery = normalizeForSearch(query)
        if (normalizedQuery.isEmpty()) {
            return apps
        }
        return apps.filter { app ->
            normalizeForSearch(app.label).contains(normalizedQuery)
        }
    }

    companion object {
        fun normalizeForSearch(input: String): String {
            val nfkc = Normalizer.normalize(input.trim(), Normalizer.Form.NFKC)
            val builder = StringBuilder(nfkc.length)
            for (ch in nfkc) {
                val mapped = when (ch) {
                    in '\u30A1'..'\u30F6' -> (ch.code - 0x60).toChar()
                    '\u30FD' -> '\u309D'
                    '\u30FE' -> '\u309E'
                    else -> ch
                }
                builder.append(mapped.lowercaseChar())
            }
            return builder.toString()
        }
    }
}
