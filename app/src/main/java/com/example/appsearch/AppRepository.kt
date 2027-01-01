package com.example.appsearch

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.Normalizer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class LaunchableApp(
    val label: String,
    val packageName: String,
    val labelNorm: String,
    val labelCompact: String,
    val packageNorm: String,
    val packageCompact: String,
    val activityName: String = "",
)

internal data class CachedAppData(
    val version: Int,
    val apps: List<LaunchableApp>,
    val needsMigration: Boolean,
)

internal data class PreparedKeyword(
    val normalized: String,
    val compact: String,
    val foldedCompact: String,
    val skeleton: String,
)

internal data class PreparedAliasGroup(
    val keywords: List<PreparedKeyword>,
    val targets: List<String>,
)

internal class AppSearchIndex(
    private val aliasGroupsProvider: () -> List<PreparedAliasGroup>,
) {
    private val indexLock = Any()

    @Volatile
    private var cachedIndex: PreparedAppIndex? = null

    fun warmUp(apps: List<LaunchableApp>) {
        if (apps.isEmpty()) {
            aliasGroupsProvider()
            return
        }
        val aliasGroups = aliasGroupsProvider()
        getOrBuildIndex(apps, aliasGroups)
    }

    fun filter(apps: List<LaunchableApp>, query: String): List<LaunchableApp> {
        val prepared = PreparedQuery.from(query) ?: return apps
        val aliasGroups = aliasGroupsProvider()
        val aliasGroupLevels = computeAliasGroupLevels(prepared, aliasGroups)
        val index = getOrBuildIndex(apps, aliasGroups)
        return index.entries.mapNotNull { entry ->
            val score = scoreApp(entry, prepared, aliasGroupLevels)
            if (score > 0) ScoredEntry(entry, score) else null
        }.sortedWith(
            compareByDescending<ScoredEntry> { it.score }
                .thenBy { it.entry.labelLower },
        ).map { it.entry.app }
    }

    private fun getOrBuildIndex(
        apps: List<LaunchableApp>,
        aliasGroups: List<PreparedAliasGroup>,
    ): PreparedAppIndex {
        val current = cachedIndex
        if (current != null && current.sourceApps === apps) {
            return current
        }
        synchronized(indexLock) {
            val rechecked = cachedIndex
            if (rechecked != null && rechecked.sourceApps === apps) {
                return rechecked
            }
            val built = buildIndex(apps, aliasGroups)
            cachedIndex = built
            return built
        }
    }

    private fun buildIndex(
        apps: List<LaunchableApp>,
        aliasGroups: List<PreparedAliasGroup>,
    ): PreparedAppIndex {
        val entries = apps.map { app ->
            val matchedIndices = ArrayList<Int>()
            for (groupIndex in aliasGroups.indices) {
                val group = aliasGroups[groupIndex]
                val targetHit = group.targets.any { target ->
                    target.isNotEmpty() && (
                        app.labelNorm == target || app.labelNorm.contains(target) ||
                            app.labelCompact == target || app.labelCompact.contains(target) ||
                            app.packageNorm == target || app.packageNorm.contains(target) ||
                            app.packageCompact == target || app.packageCompact.contains(target)
                        )
                }
                if (targetHit) {
                    matchedIndices.add(groupIndex)
                }
            }
            PreparedAppEntry(
                app = app,
                labelLower = app.label.lowercase(),
                packageTokens = app.packageNorm.split('.', '-', '_').filter { it.isNotEmpty() },
                labelSkeleton = AppRepository.skeletonOf(app.labelNorm, app.labelCompact),
                packageSkeleton = AppRepository.skeletonOf(app.packageNorm, app.packageCompact),
                foldedLabelCompact = AppRepository.foldLatinForRomaji(app.labelCompact),
                foldedPackageCompact = AppRepository.foldLatinForRomaji(app.packageCompact),
                matchedAliasGroupIndices = matchedIndices.toIntArray(),
            )
        }
        return PreparedAppIndex(sourceApps = apps, entries = entries)
    }

    private fun computeAliasGroupLevels(
        query: PreparedQuery,
        aliasGroups: List<PreparedAliasGroup>,
    ): IntArray {
        val levels = IntArray(aliasGroups.size)
        for (index in aliasGroups.indices) {
            var bestLevel = 0
            val keywords = aliasGroups[index].keywords
            for (kwIndex in keywords.indices) {
                val level = keywordMatchLevel(query, keywords[kwIndex])
                if (level > bestLevel) {
                    bestLevel = level
                    if (bestLevel == 2) {
                        break
                    }
                }
            }
            levels[index] = bestLevel
        }
        return levels
    }

    private fun scoreApp(
        entry: PreparedAppEntry,
        query: PreparedQuery,
        aliasGroupLevels: IntArray,
    ): Int {
        val app = entry.app
        val labelNorm = app.labelNorm
        val labelCompact = app.labelCompact
        val packageNorm = app.packageNorm
        val packageCompact = app.packageCompact

        prefixScore(labelNorm, labelCompact, query)?.let { return SCORE_PREFIX + it }
        containsScore(labelNorm, labelCompact, query)?.let { return SCORE_PARTIAL + it }

        val aliasScore = aliasScore(entry.matchedAliasGroupIndices, aliasGroupLevels)
        if (aliasScore > 0) {
            return aliasScore
        }

        if (query.romaji.isNotEmpty()) {
            val foldedLabel = entry.foldedLabelCompact
            val foldedQuery = query.foldedRomaji
            if (foldedLabel.startsWith(foldedQuery) || foldedLabel.contains(foldedQuery)) {
                return SCORE_ROMAJI + if (foldedLabel.startsWith(foldedQuery)) 20 else 0
            }
        }

        if (query.skeleton.length >= 2) {
            val labelHit = skeletonHits(query.skeleton, entry.labelSkeleton)
            val packageHit = skeletonHits(query.skeleton, entry.packageSkeleton)
            if (labelHit > 0) {
                return SCORE_SKELETON + labelHit
            }
            if (packageHit > 0) {
                return SCORE_SKELETON + packageHit / 2
            }
        }

        val packageHit = packageNorm.contains(query.normalized) ||
            packageCompact.contains(query.compact) ||
            entry.packageTokens.any { token ->
                token.startsWith(query.compact) || token.contains(query.compact)
            } ||
            (
                query.romaji.isNotEmpty() &&
                    entry.foldedPackageCompact.contains(query.foldedRomaji)
                )
        if (packageHit && query.compact.isNotEmpty()) {
            val prefixBonus = if (
                entry.packageTokens.any { it.startsWith(query.compact) } ||
                packageCompact.startsWith(query.compact)
            ) {
                20
            } else {
                0
            }
            return SCORE_PACKAGE + prefixBonus
        }

        if (query.compact.length >= 2 && AppRepository.isSubsequence(query.compact, labelCompact)) {
            return SCORE_SUBSEQUENCE + AppRepository.subsequenceBonus(query.compact, labelCompact)
        }
        if (
            query.romaji.length >= 2 &&
            AppRepository.isSubsequence(query.foldedRomaji, entry.foldedLabelCompact)
        ) {
            return SCORE_SUBSEQUENCE
        }

        return 0
    }

    private fun skeletonHits(querySkeleton: String, targetSkeleton: String): Int {
        if (querySkeleton.isEmpty() || targetSkeleton.isEmpty()) {
            return 0
        }
        return when {
            targetSkeleton.startsWith(querySkeleton) -> 30
            targetSkeleton.contains(querySkeleton) -> 20
            querySkeleton.length >= 3 && AppRepository.isSubsequence(querySkeleton, targetSkeleton) -> 10
            else -> 0
        }
    }

    private fun prefixScore(
        labelNorm: String,
        labelCompact: String,
        query: PreparedQuery,
    ): Int? {
        return when {
            query.normalized.isNotEmpty() && labelNorm.startsWith(query.normalized) -> 40
            query.compact.isNotEmpty() && labelCompact.startsWith(query.compact) -> 20
            else -> null
        }
    }

    private fun containsScore(
        labelNorm: String,
        labelCompact: String,
        query: PreparedQuery,
    ): Int? {
        return when {
            query.normalized.isNotEmpty() && labelNorm.contains(query.normalized) -> 40
            query.compact.isNotEmpty() && labelCompact.contains(query.compact) -> 20
            else -> null
        }
    }

    private fun aliasScore(
        matchedAliasGroupIndices: IntArray,
        aliasGroupLevels: IntArray,
    ): Int {
        var bestKeywordLevel = 0
        for (i in matchedAliasGroupIndices.indices) {
            val level = aliasGroupLevels[matchedAliasGroupIndices[i]]
            if (level > bestKeywordLevel) {
                bestKeywordLevel = level
                if (bestKeywordLevel == 2) {
                    return SCORE_ALIAS_EXACT
                }
            }
        }
        return when (bestKeywordLevel) {
            2 -> SCORE_ALIAS_EXACT
            1 -> SCORE_ALIAS_PARTIAL
            else -> 0
        }
    }

    private fun keywordMatchLevel(query: PreparedQuery, keyword: PreparedKeyword): Int {
        val keywordNorm = keyword.normalized
        val keywordCompact = keyword.compact
        if (query.normalized == keywordNorm || query.compact == keywordCompact) {
            return 2
        }
        if (query.compact.length < 2 && query.normalized.length < 2) {
            return 0
        }
        val prefixHit = keywordNorm.startsWith(query.normalized) ||
            keywordCompact.startsWith(query.compact) ||
            query.normalized.startsWith(keywordNorm) ||
            query.compact.startsWith(keywordCompact)
        if (prefixHit) {
            return 2
        }
        val partialHit = keywordNorm.contains(query.normalized) ||
            keywordCompact.contains(query.compact) ||
            query.normalized.contains(keywordNorm) ||
            query.compact.contains(keywordCompact) ||
            (
                query.romaji.isNotEmpty() &&
                    keyword.foldedCompact.contains(query.foldedRomaji)
                ) ||
            (
                query.skeleton.length >= 3 &&
                    (
                        keyword.skeleton.contains(query.skeleton) ||
                            AppRepository.isSubsequence(query.skeleton, keyword.skeleton)
                        )
                )
        return if (partialHit) 1 else 0
    }

    private class PreparedAppIndex(
        val sourceApps: List<LaunchableApp>,
        val entries: List<PreparedAppEntry>,
    )

    private class PreparedAppEntry(
        val app: LaunchableApp,
        val labelLower: String,
        val packageTokens: List<String>,
        val labelSkeleton: String,
        val packageSkeleton: String,
        val foldedLabelCompact: String,
        val foldedPackageCompact: String,
        val matchedAliasGroupIndices: IntArray,
    )

    private data class ScoredEntry(
        val entry: PreparedAppEntry,
        val score: Int,
    )

    private data class PreparedQuery(
        val normalized: String,
        val compact: String,
        val romaji: String,
        val foldedRomaji: String,
        val skeleton: String,
        val hasKana: Boolean,
    ) {
        companion object {
            fun from(raw: String): PreparedQuery? {
                val normalized = AppRepository.normalizeForSearch(raw)
                val compact = AppRepository.compactForSearch(normalized)
                if (normalized.isEmpty() && compact.isEmpty()) {
                    return null
                }
                val hasKana = raw.any { ch ->
                    ch in '\u3040'..'\u309F' || ch in '\u30A0'..'\u30FF'
                } || normalized.any { it in '\u3040'..'\u309F' }
                val romaji = if (hasKana) {
                    AppRepository.compactForSearch(AppRepository.toRomaji(normalized))
                } else {
                    compact
                }
                val foldedRomaji = AppRepository.foldLatinForRomaji(romaji)
                return PreparedQuery(
                    normalized = normalized,
                    compact = compact,
                    romaji = romaji,
                    foldedRomaji = foldedRomaji,
                    skeleton = AppRepository.consonantSkeleton(foldedRomaji),
                    hasKana = hasKana,
                )
            }
        }
    }

    companion object {
        private const val SCORE_PREFIX = 1000
        private const val SCORE_PARTIAL = 800
        private const val SCORE_ALIAS_EXACT = 700
        private const val SCORE_ALIAS_PARTIAL = 620
        private const val SCORE_ROMAJI = 500
        private const val SCORE_SKELETON = 400
        private const val SCORE_PACKAGE = 200
        private const val SCORE_SUBSEQUENCE = 100
    }
}

class AppRepository private constructor(private val context: Context) {

    private val cacheFile = File(context.filesDir, CACHE_FILE_NAME)
    private val iconCache = LruCache<String, ImageBitmap>(ICON_CACHE_SIZE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val searchIndex = AppSearchIndex { ALIAS_GROUPS }

    // Keep diskLoadLock and scanLock strictly separate (never nested) to avoid deadlocks.
    private val diskLoadLock = Any()

    @Volatile
    private var diskCacheLoaded = false

    @Volatile
    private var loadedCacheVersion = 0

    @Volatile
    private var needsCacheMigration = false

    private val scanLock = Any()
    private val isScanning = AtomicBoolean(false)

    @Volatile
    private var lastScanTimeMs = 0L

    private val scheduledRefreshJob = AtomicReference<Job?>(null)

    private val _apps = MutableStateFlow<List<LaunchableApp>>(emptyList())
    val apps: StateFlow<List<LaunchableApp>> = _apps.asStateFlow()

    fun peekIcon(packageName: String): ImageBitmap? = iconCache.get(packageName)

    fun loadIcon(packageName: String): ImageBitmap? {
        iconCache.get(packageName)?.let { return it }
        return try {
            val drawable = context.packageManager.getApplicationIcon(packageName)
            drawable.toBitmap(width = ICON_SIZE_PX, height = ICON_SIZE_PX)
                .asImageBitmap()
                .also { iconCache.put(packageName, it) }
        } catch (_: Exception) {
            null
        }
    }

    fun preloadInBackground() {
        scope.launch {
            val loaded = loadCacheFromDiskIfNeeded()
            if (loaded.isEmpty()) {
                if (!isScanning.get()) {
                    scanAndPersist()
                }
            } else {
                warmUpSearchIndexInBackground(loaded)
                if (shouldBackgroundRefresh()) {
                    scheduleDeferredRefresh()
                }
            }
        }
    }

    fun ensureLoaded(): List<LaunchableApp> {
        val current = loadCacheFromDiskIfNeeded()
        if (current.isNotEmpty()) {
            warmUpSearchIndexInBackground(current)
            return current
        }
        return scanAndPersist()
    }

    fun scheduleRefreshIfNeeded() {
        if (shouldBackgroundRefresh()) {
            scheduleDeferredRefresh()
        }
    }

    fun refreshBlocking(): List<LaunchableApp> {
        cancelScheduledRefresh()
        return scanAndPersist()
    }

    fun refreshInBackground(force: Boolean = false) {
        scope.launch {
            if (force) {
                cancelScheduledRefresh()
                scanAndPersist()
                return@launch
            }
            loadCacheFromDiskIfNeeded()
            if (shouldBackgroundRefresh() && !isScanning.get()) {
                scanAndPersist()
            }
        }
    }

    fun filter(apps: List<LaunchableApp>, query: String): List<LaunchableApp> {
        return searchIndex.filter(apps, query)
    }

    private fun loadCacheFromDiskIfNeeded(): List<LaunchableApp> {
        if (diskCacheLoaded) {
            return _apps.value
        }
        synchronized(diskLoadLock) {
            if (diskCacheLoaded) {
                return _apps.value
            }
            val cached = readCacheFromDisk()
            if (diskCacheLoaded || lastScanTimeMs > 0L) {
                return _apps.value
            }
            loadedCacheVersion = cached.version
            needsCacheMigration = cached.needsMigration
            if (cached.apps.isNotEmpty()) {
                _apps.compareAndSet(emptyList(), cached.apps)
            }
            diskCacheLoaded = true
            return _apps.value
        }
    }

    private fun shouldBackgroundRefresh(): Boolean {
        return isRefreshDue(
            needsMigration = needsCacheMigration,
            loadedVersion = loadedCacheVersion,
            lastScanMs = lastScanTimeMs,
            nowMs = System.currentTimeMillis(),
        )
    }

    private fun scheduleDeferredRefresh() {
        val existing = scheduledRefreshJob.get()
        if (existing != null && existing.isActive) {
            return
        }
        val job = scope.launch {
            delay(DEFERRED_REFRESH_DELAY_MS)
            if (shouldBackgroundRefresh() && !isScanning.get()) {
                scanAndPersist()
            }
        }
        if (!scheduledRefreshJob.compareAndSet(existing, job)) {
            job.cancel()
        }
    }

    private fun cancelScheduledRefresh() {
        scheduledRefreshJob.getAndSet(null)?.cancel()
    }

    private fun warmUpSearchIndexInBackground(apps: List<LaunchableApp>) {
        scope.launch(Dispatchers.Default) {
            searchIndex.warmUp(apps)
        }
    }

    private fun scanAndPersist(): List<LaunchableApp> {
        synchronized(scanLock) {
            isScanning.set(true)
            try {
                val scanned = scanLaunchableApps()
                val previous = _apps.value
                val shouldWrite = previous != scanned ||
                    !cacheFile.exists() ||
                    loadedCacheVersion < CACHE_VERSION ||
                    needsCacheMigration
                if (previous != scanned) {
                    _apps.value = scanned
                    evictMissingIcons(previous, scanned)
                }
                if (shouldWrite) {
                    writeCacheToDisk(scanned)
                }
                loadedCacheVersion = CACHE_VERSION
                needsCacheMigration = false
                diskCacheLoaded = true
                lastScanTimeMs = System.currentTimeMillis()
                warmUpSearchIndexInBackground(_apps.value)
                return _apps.value
            } finally {
                isScanning.set(false)
            }
        }
    }

    private fun scanLaunchableApps(): List<LaunchableApp> {
        val pm = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(launcherIntent, PackageManager.MATCH_ALL)
            .mapNotNull { resolveInfo ->
                val activityInfo = resolveInfo.activityInfo ?: return@mapNotNull null
                val packageName = activityInfo.packageName
                if (packageName == context.packageName) {
                    null
                } else {
                    indexedApp(
                        label = resolveInfo.loadLabel(pm).toString(),
                        packageName = packageName,
                        activityName = activityInfo.name.orEmpty(),
                    )
                }
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    private fun readCacheFromDisk(): CachedAppData {
        if (!cacheFile.exists()) {
            return CachedAppData(version = 0, apps = emptyList(), needsMigration = false)
        }
        return try {
            parseCacheJson(cacheFile.readText())
        } catch (_: Exception) {
            CachedAppData(version = 0, apps = emptyList(), needsMigration = false)
        }
    }

    private fun writeCacheToDisk(apps: List<LaunchableApp>) {
        val payload = serializeCacheJson(apps)
        val tempFile = File(context.filesDir, "$CACHE_FILE_NAME.tmp")
        tempFile.writeText(payload)
        if (cacheFile.exists()) {
            cacheFile.delete()
        }
        if (!tempFile.renameTo(cacheFile)) {
            cacheFile.writeText(payload)
            tempFile.delete()
        }
    }

    private fun evictMissingIcons(
        previous: List<LaunchableApp>,
        current: List<LaunchableApp>,
    ) {
        val currentPackages = current.mapTo(HashSet()) { it.packageName }
        previous.forEach { app ->
            if (app.packageName !in currentPackages) {
                iconCache.remove(app.packageName)
            }
        }
        val previousByPackage = previous.associateBy { it.packageName }
        current.forEach { app ->
            val old = previousByPackage[app.packageName]
            if (old != null && old.label != app.label) {
                iconCache.remove(app.packageName)
            }
        }
    }

    companion object {
        private const val CACHE_FILE_NAME = "launchable_apps.json"
        internal const val CACHE_VERSION = 2
        private const val ICON_CACHE_SIZE = 96
        private const val ICON_SIZE_PX = 96
        internal const val REFRESH_TTL_MS = 5 * 60 * 1000L
        private const val DEFERRED_REFRESH_DELAY_MS = 1500L

        @Volatile
        private var instance: AppRepository? = null

        fun get(context: Context): AppRepository {
            return instance ?: synchronized(this) {
                instance ?: AppRepository(context.applicationContext).also { instance = it }
            }
        }

        fun buildDirectLaunchIntent(app: LaunchableApp): Intent? {
            if (app.activityName.isBlank()) {
                return null
            }
            return Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                component = ComponentName(app.packageName, app.activityName)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
            }
        }

        internal fun isRefreshDue(
            needsMigration: Boolean,
            loadedVersion: Int,
            lastScanMs: Long,
            nowMs: Long,
            ttlMs: Long = REFRESH_TTL_MS,
        ): Boolean {
            if (needsMigration || loadedVersion < CACHE_VERSION || lastScanMs == 0L) {
                return true
            }
            val elapsedMs = nowMs - lastScanMs
            return elapsedMs < 0L || elapsedMs >= ttlMs
        }

        private fun JSONObject.optNonNullString(key: String): String {
            return if (isNull(key)) "" else optString(key, "")
        }

        internal fun parseCacheJson(json: String): CachedAppData {
            return try {
                val root = JSONObject(json)
                val version = root.optInt("version", 0)
                val array = root.optJSONArray("apps")
                    ?: return CachedAppData(version = version, apps = emptyList(), needsMigration = false)
                var missingActivityName = false
                val apps = buildList {
                    for (index in 0 until array.length()) {
                        val item = array.optJSONObject(index) ?: continue
                        val label = item.optNonNullString("label")
                        val packageName = item.optNonNullString("packageName")
                        if (label.isBlank() || packageName.isBlank()) {
                            continue
                        }
                        val activityName = item.optNonNullString("activityName")
                        if (activityName.isBlank()) {
                            missingActivityName = true
                        }
                        val labelNorm = item.optNonNullString("labelNorm").ifBlank {
                            normalizeForSearch(label)
                        }
                        val labelCompact = item.optNonNullString("labelCompact").ifBlank {
                            compactForSearch(labelNorm)
                        }
                        val packageNorm = item.optNonNullString("packageNorm").ifBlank {
                            normalizeForSearch(packageName)
                        }
                        val packageCompact = item.optNonNullString("packageCompact").ifBlank {
                            compactForSearch(packageNorm)
                        }
                        add(
                            LaunchableApp(
                                label = label,
                                packageName = packageName,
                                labelNorm = labelNorm,
                                labelCompact = labelCompact,
                                packageNorm = packageNorm,
                                packageCompact = packageCompact,
                                activityName = activityName,
                            ),
                        )
                    }
                }
                val needsMigration = apps.isNotEmpty() && (version < CACHE_VERSION || missingActivityName)
                CachedAppData(
                    version = version,
                    apps = apps,
                    needsMigration = needsMigration,
                )
            } catch (_: Exception) {
                CachedAppData(version = 0, apps = emptyList(), needsMigration = false)
            }
        }

        internal fun serializeCacheJson(apps: List<LaunchableApp>): String {
            val array = JSONArray()
            apps.forEach { app ->
                array.put(
                    JSONObject()
                        .put("label", app.label)
                        .put("packageName", app.packageName)
                        .put("labelNorm", app.labelNorm)
                        .put("labelCompact", app.labelCompact)
                        .put("packageNorm", app.packageNorm)
                        .put("packageCompact", app.packageCompact)
                        .put("activityName", app.activityName),
                )
            }
            return JSONObject()
                .put("version", CACHE_VERSION)
                .put("apps", array)
                .toString()
        }

        fun indexedApp(
            label: String,
            packageName: String,
            activityName: String = "",
        ): LaunchableApp {
            val labelNorm = normalizeForSearch(label)
            val packageNorm = normalizeForSearch(packageName)
            return LaunchableApp(
                label = label,
                packageName = packageName,
                labelNorm = labelNorm,
                labelCompact = compactForSearch(labelNorm),
                packageNorm = packageNorm,
                packageCompact = compactForSearch(packageNorm),
                activityName = activityName,
            )
        }

        fun normalizeForSearch(input: String): String {
            val nfkc = Normalizer.normalize(input.trim(), Normalizer.Form.NFKC)
            val builder = StringBuilder(nfkc.length)
            for (ch in nfkc) {
                val mapped = when (ch) {
                    in '\u30A1'..'\u30F6' -> (ch.code - 0x60).toChar()
                    '\u30FD' -> '\u309D'
                    '\u30FE' -> '\u309E'
                    '\u30F4' -> '\u3094'
                    'ｰ', '－', '—', '–', '‐' -> 'ー'
                    else -> ch
                }
                builder.append(mapped.lowercaseChar())
            }
            return builder.toString()
        }

        fun compactForSearch(normalized: String): String {
            return buildString(normalized.length) {
                for (ch in normalized) {
                    if (ch.isLetterOrDigit()) {
                        append(ch)
                    }
                }
            }
        }

        internal fun foldLatinForRomaji(input: String): String {
            return input.replace('c', 'k').replace('l', 'r')
        }

        internal fun skeletonOf(normalized: String, compact: String): String {
            val hasKana = normalized.any { it in '\u3040'..'\u309F' }
            val latin = if (hasKana) compactForSearch(toRomaji(normalized)) else compact
            return consonantSkeleton(foldLatinForRomaji(latin))
        }

        internal fun consonantSkeleton(latin: String): String {
            return buildString(latin.length) {
                for (ch in latin.lowercase()) {
                    when {
                        ch in 'a'..'z' && ch !in "aeiou" -> append(ch)
                        ch.isDigit() -> append(ch)
                    }
                }
            }
        }

        internal fun isSubsequence(query: String, target: String): Boolean {
            if (query.isEmpty()) return false
            var index = 0
            for (ch in target) {
                if (ch == query[index]) {
                    index++
                    if (index == query.length) return true
                }
            }
            return false
        }

        internal fun subsequenceBonus(query: String, target: String): Int {
            val start = target.indexOf(query.first())
            return if (start == 0) 10 else 0
        }

        internal fun toRomaji(normalized: String): String {
            val builder = StringBuilder(normalized.length * 2)
            var index = 0
            while (index < normalized.length) {
                val current = normalized[index]
                if (current == 'っ') {
                    val nextRomaji = peekRomaji(normalized, index + 1)
                    if (nextRomaji.isNotEmpty() && nextRomaji[0] in 'a'..'z' && nextRomaji[0] !in "aiueo") {
                        builder.append(nextRomaji[0])
                    }
                    index++
                    continue
                }
                if (current == 'ー') {
                    val last = builder.lastOrNull()
                    if (last != null && last in "aiueo") {
                        builder.append(last)
                    }
                    index++
                    continue
                }

                val pair = if (index + 1 < normalized.length) {
                    YOUON[normalized.substring(index, index + 2)]
                } else {
                    null
                }
                if (pair != null) {
                    builder.append(pair)
                    index += 2
                    continue
                }

                val mapped = ROMAJI[current]
                if (mapped != null) {
                    builder.append(mapped)
                } else {
                    builder.append(current)
                }
                index++
            }
            return builder.toString()
        }

        private fun peekRomaji(normalized: String, index: Int): String {
            if (index >= normalized.length) return ""
            if (index + 1 < normalized.length) {
                YOUON[normalized.substring(index, index + 2)]?.let { return it }
            }
            return ROMAJI[normalized[index]] ?: normalized[index].toString()
        }

        private val ROMAJI = mapOf(
            'あ' to "a", 'い' to "i", 'う' to "u", 'え' to "e", 'お' to "o",
            'か' to "ka", 'き' to "ki", 'く' to "ku", 'け' to "ke", 'こ' to "ko",
            'さ' to "sa", 'し' to "shi", 'す' to "su", 'せ' to "se", 'そ' to "so",
            'た' to "ta", 'ち' to "chi", 'つ' to "tsu", 'て' to "te", 'と' to "to",
            'な' to "na", 'に' to "ni", 'ぬ' to "nu", 'ね' to "ne", 'の' to "no",
            'は' to "ha", 'ひ' to "hi", 'ふ' to "fu", 'へ' to "he", 'ほ' to "ho",
            'ま' to "ma", 'み' to "mi", 'む' to "mu", 'め' to "me", 'も' to "mo",
            'や' to "ya", 'ゆ' to "yu", 'よ' to "yo",
            'ら' to "ra", 'り' to "ri", 'る' to "ru", 'れ' to "re", 'ろ' to "ro",
            'わ' to "wa", 'ゐ' to "i", 'ゑ' to "e", 'を' to "o", 'ん' to "n",
            'が' to "ga", 'ぎ' to "gi", 'ぐ' to "gu", 'げ' to "ge", 'ご' to "go",
            'ざ' to "za", 'じ' to "ji", 'ず' to "zu", 'ぜ' to "ze", 'ぞ' to "zo",
            'だ' to "da", 'ぢ' to "ji", 'づ' to "zu", 'で' to "de", 'ど' to "do",
            'ば' to "ba", 'び' to "bi", 'ぶ' to "bu", 'べ' to "be", 'ぼ' to "bo",
            'ぱ' to "pa", 'ぴ' to "pi", 'ぷ' to "pu", 'ぺ' to "pe", 'ぽ' to "po",
            'ゔ' to "vu",
            'ぁ' to "a", 'ぃ' to "i", 'ぅ' to "u", 'ぇ' to "e", 'ぉ' to "o",
            'ゃ' to "ya", 'ゅ' to "yu", 'ょ' to "yo", 'ゎ' to "wa",
        )

        private val YOUON = mapOf(
            "きゃ" to "kya", "きゅ" to "kyu", "きょ" to "kyo",
            "しゃ" to "sha", "しゅ" to "shu", "しょ" to "sho",
            "ちゃ" to "cha", "ちゅ" to "chu", "ちょ" to "cho",
            "にゃ" to "nya", "にゅ" to "nyu", "にょ" to "nyo",
            "ひゃ" to "hya", "ひゅ" to "hyu", "ひょ" to "hyo",
            "みゃ" to "mya", "みゅ" to "myu", "みょ" to "myo",
            "りゃ" to "rya", "りゅ" to "ryu", "りょ" to "ryo",
            "ぎゃ" to "gya", "ぎゅ" to "gyu", "ぎょ" to "gyo",
            "じゃ" to "ja", "じゅ" to "ju", "じょ" to "jo",
            "びゃ" to "bya", "びゅ" to "byu", "びょ" to "byo",
            "ぴゃ" to "pya", "ぴゅ" to "pyu", "ぴょ" to "pyo",
            "ゔぁ" to "va", "ゔぃ" to "vi", "ゔぇ" to "ve", "ゔぉ" to "vo",
            "ふぁ" to "fa", "ふぃ" to "fi", "ふぇ" to "fe", "ふぉ" to "fo",
            "てぃ" to "ti", "でぃ" to "di", "とぅ" to "tu", "どぅ" to "du",
            "うぃ" to "wi", "うぇ" to "we", "うぉ" to "wo",
            "ちぇ" to "che", "しぇ" to "she", "じぇ" to "je",
        )

        private data class RawAliasGroup(
            val keywords: List<String>,
            val targets: List<String>,
        )

        internal val ALIAS_GROUPS: List<PreparedAliasGroup> by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
            listOf(
            alias(
                keywords = listOf(
                    "あぷり", "アプリ", "app", "すとあ", "ストア", "store",
                    "いんすとーる", "インストール", "だうんろーど", "ダウンロード",
                    "ぷれいすとあ", "プレイストア", "ぷれい", "プレイ", "play",
                    "market", "まーけっと", "googleplay",
                ),
                targets = listOf(
                    "vending", "com.android.vending", "playストア", "play すとあ",
                    "google play", "play store", "すとあ", "ストア",
                ),
            ),
            alias(
                keywords = listOf(
                    "でぃすこーど", "ディスコード", "でぃすこ", "ディスコ",
                    "discord", "つうわ", "ちゃっと", "ぼいちゃ", "ぼいすちゃっと",
                    "通話", "チャット",
                ),
                targets = listOf("discord", "com.discord"),
            ),
            alias(
                keywords = listOf(
                    "らいん", "ライン", "line", "めっせーじ", "メッセージ",
                    "れんらく", "連絡", "message", "sms", "mms", "ちゃっと",
                ),
                targets = listOf(
                    "line", "jp.naver.line", "message", "messaging", "sms",
                    "mms", "めっせーじ", "メッセージ",
                ),
            ),
            alias(
                keywords = listOf("すらく", "すらっく", "slack", "すたーと"),
                targets = listOf("slack", "com.slack"),
            ),
            alias(
                keywords = listOf(
                    "えっくす", "エックス", "ついったー", "ツイッター", "twitter",
                    "えすえぬえす", "sns",
                ),
                targets = listOf("twitter", "com.twitter"),
            ),
            alias(
                keywords = listOf(
                    "いんすた", "インスタ", "instagram", "しゃしん", "写真",
                ),
                targets = listOf("instagram", "com.instagram"),
            ),
            alias(
                keywords = listOf(
                    "ふぇいすぶっく", "facebook", "tiktok", "てぃっくとっく",
                    "threads", "sns", "えすえぬえす",
                ),
                targets = listOf(
                    "facebook", "tiktok", "threads", "snapchat", "instagram", "twitter",
                ),
            ),
            alias(
                keywords = listOf(
                    "ゆーちゅーぶ", "ユーチューブ", "ようつべ", "ようつべ",
                    "どうが", "動画", "youtube", "video", "むーびー",
                ),
                targets = listOf("youtube", "com.google.android.youtube"),
            ),
            alias(
                keywords = listOf(
                    "ねとふり", "ネトフリ", "ねっとふりっくす", "netflix",
                    "えいが", "映画", "どらま", "ドラマ",
                ),
                targets = listOf("netflix", "com.netflix"),
            ),
            alias(
                keywords = listOf(
                    "あまぷら", "アマプラ", "ぷらいむ", "プライム", "prime",
                    "primevideo", "amazonprime",
                ),
                targets = listOf("prime", "avod", "amazonvideo", "amazon video"),
            ),
            alias(
                keywords = listOf(
                    "すぽてぃふぁい", "スポティファイ", "spotify", "おんがく",
                    "音楽", "きょく", "曲", "みゅーじっく", "music",
                ),
                targets = listOf("spotify", "com.spotify", "music", "おんがく", "音楽"),
            ),
            alias(
                keywords = listOf(
                    "ぐーぐる", "グーグル", "google", "ぐぐる", "けんさく", "検索",
                ),
                targets = listOf(
                    "google", "com.google.android.googlequicksearchbox",
                    "googlequicksearchbox", "検索",
                ),
            ),
            alias(
                keywords = listOf(
                    "くろーむ", "クローム", "chrome", "ぶらうざ", "ブラウザ",
                    "browser", "うぇぶ", "ウェブ", "ねっと", "ネット", "web",
                ),
                targets = listOf(
                    "chrome", "com.android.chrome", "browser", "ぶらうざ", "ブラウザ",
                ),
            ),
            alias(
                keywords = listOf(
                    "まっぷ", "マップ", "maps", "map", "ちず", "地図", "なび",
                    "ナビ", "みち", "道", "えき", "駅", "ぐーぐるまっぷ",
                ),
                targets = listOf(
                    "maps", "com.google.android.apps.maps", "navigation", "ちず", "地図",
                ),
            ),
            alias(
                keywords = listOf(
                    "じーめーる", "ジーメール", "gmail", "めーる", "メール",
                    "mail", "email", "ゆうびん", "郵便", "いーめーる",
                ),
                targets = listOf(
                    "gmail", "com.google.android.gm", "mail", "email",
                    "outlook", "めーる", "メール",
                ),
            ),
            alias(
                keywords = listOf(
                    "ふぉと", "フォト", "photo", "photos", "しゃしん", "写真",
                    "ぎゃらりー", "ギャラリー", "あるばむ", "アルバム", "がぞう",
                ),
                targets = listOf(
                    "photos", "photo", "gallery", "com.google.android.apps.photos",
                    "ふぉと", "フォト", "しゃしん", "写真",
                ),
            ),
            alias(
                keywords = listOf(
                    "どらいぶ", "ドライブ", "drive", "ふぁいる", "ファイル",
                    "くらうど", "クラウド", "docs",
                ),
                targets = listOf(
                    "drive", "docs", "com.google.android.apps.docs", "ふぁいる", "ファイル",
                ),
            ),
            alias(
                keywords = listOf(
                    "かれんだー", "カレンダー", "calendar", "よてい", "予定",
                    "すけじゅーる", "スケジュール",
                ),
                targets = listOf(
                    "calendar", "com.google.android.calendar", "かれんだー", "カレンダー",
                ),
            ),
            alias(
                keywords = listOf(
                    "ほんやく", "翻訳", "translate", "translator", "えいご", "英語",
                ),
                targets = listOf(
                    "translate", "com.google.android.apps.translate", "ほんやく", "翻訳",
                ),
            ),
            alias(
                keywords = listOf(
                    "でんわ", "電話", "phone", "dialer", "call", "こーる", "コール",
                    "つうわ", "通話", "でんわちょう",
                ),
                targets = listOf(
                    "phone", "dialer", "call", "contacts", "でんわ", "電話", "連絡先",
                ),
            ),
            alias(
                keywords = listOf(
                    "かめら", "カメラ", "camera", "さつえい", "撮影", "しゃしん", "写真",
                ),
                targets = listOf("camera", "かめら", "カメラ"),
            ),
            alias(
                keywords = listOf(
                    "とけい", "時計", "clock", "alarm", "timer", "あらーむ",
                    "アラーム", "たいまー", "タイマー", "めざまし", "目覚まし",
                ),
                targets = listOf(
                    "clock", "alarm", "timer", "deskclock", "とけい", "時計",
                ),
            ),
            alias(
                keywords = listOf(
                    "でんたく", "電卓", "けいさん", "計算", "けいさんき", "計算機",
                    "calculator", "calc",
                ),
                targets = listOf(
                    "calculator", "calc", "けいさん", "電卓", "計算機",
                ),
            ),
            alias(
                keywords = listOf(
                    "せってい", "設定", "settings", "setting", "preferences",
                    "こんふぃぐ", "コンフィグ", "wifi", "wi-fi", "わいふぁい",
                    "ぶるーとぅーす", "ブルートゥース", "bluetooth",
                ),
                targets = listOf("settings", "setting", "せってい", "設定"),
            ),
            alias(
                keywords = listOf(
                    "めも", "メモ", "memo", "note", "notes", "のーと", "ノート",
                    "てきすと", "テキスト", "きーぷ", "keep",
                ),
                targets = listOf("memo", "note", "keep", "めも", "メモ", "notepad"),
            ),
            alias(
                keywords = listOf(
                    "てんき", "天気", "weather", "あめ", "雨", "てんきよほう",
                ),
                targets = listOf("weather", "てんき", "天気"),
            ),
            alias(
                keywords = listOf(
                    "ぺい", "ペイ", "pay", "けっさい", "決済", "さいふ", "財布",
                    "しはらい", "支払い", "ばーこーど", "バーコード", "qr",
                    "ぽいんと", "ポイント", "ぺいぺい", "paypay", "wallet",
                ),
                targets = listOf(
                    "paypay", "pay", "wallet", "payment", "point", "ぽいんと",
                    "けっさい", "決済", "財布",
                ),
            ),
            alias(
                keywords = listOf(
                    "あまぞん", "アマゾン", "amazon", "かいもの", "買い物",
                    "つうはん", "通販", "しょっぴんぐ",
                ),
                targets = listOf("amazon", "shopping", "あまぞん", "アマゾン"),
            ),
            alias(
                keywords = listOf("らくてん", "楽天", "rakuten"),
                targets = listOf("rakuten", "らくてん", "楽天"),
            ),
            alias(
                keywords = listOf(
                    "飲食", "いんしょく", "ごはん", "ご飯", "めし", "飯",
                    "ランチ", "らんち", "ディナー", "でぃなー",
                    "ぐるめ", "グルメ", "レストラン", "れすとらん",
                    "カフェ", "かふぇ", "フード", "ふーど",
                    "でりばりー", "デリバリー", "よやく", "予約",
                    "ばーがー", "バーガー", "出前", "うーばー", "uber",
                ),
                targets = listOf(
                    "mcdonalds", "mcdonald", "マクドナルド", "マック",
                    "burgerking", "burger", "バーガーキング",
                    "mos", "モス",
                    "kfc", "ケンタッキー",
                    "yoshinoya", "sukiya", "matsuya", "nakau",
                    "吉野家", "すき家", "松屋", "なか卯",
                    "saizeriya", "skylark", "gusto", "cocos", "joyfull",
                    "サイゼ", "ガスト", "すかいらーく", "ココス", "ジョイフル",
                    "sushiro", "kurasushi", "hamazushi", "kappasushi",
                    "スシロー", "くら寿司", "はま寿司", "かっぱ寿司",
                    "marugame", "ohsho", "cocoichi", "丸亀", "王将", "壱番屋",
                    "starbucks", "doutor", "tullys", "komeda",
                    "スタバ", "ドトール", "タリーズ", "コメダ",
                    "misterdonut", "baskinrobbins", "ミスド", "サーティワン",
                    "tabelog", "食べログ",
                    "hotpepper", "ホットペッパー",
                    "gnavi", "retty", "ぐるなび",
                    "ubereats", "demaecan", "wolt", "uber", "出前館",
                    "mcdonald", "demae", "menu", "rocketnow", "delivery",
                    "バーガー", "寿司", "ラーメン", "珈琲", "コーヒー",
                    "食堂", "焼肉", "ピザ", "pizza", "cafe", "coffee",
                    "dining", "kitchen", "food",
                ),
            ),
            alias(
                keywords = listOf(
                    "めっせーじ", "message", "sms", "mms", "ちゃっと", "talk", "れんらく",
                ),
                targets = listOf(
                    "message", "messaging", "sms", "mms", "chat", "めっせーじ", "メッセージ",
                ),
            ),
        ).map { group ->
            val keywords = group.keywords.map(::normalizeForSearch).distinct().map { keyword ->
                val compact = compactForSearch(keyword)
                PreparedKeyword(
                    normalized = keyword,
                    compact = compact,
                    foldedCompact = foldLatinForRomaji(compact),
                    skeleton = skeletonOf(keyword, compact),
                )
            }
            val targets = group.targets.map(::normalizeForSearch).distinct().filter { it.isNotEmpty() }
            PreparedAliasGroup(
                keywords = keywords,
                targets = targets,
            )
        }
        }

        private fun alias(keywords: List<String>, targets: List<String>) =
            RawAliasGroup(keywords, targets)
    }
}
