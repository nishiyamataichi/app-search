package com.example.appsearch

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.Normalizer

data class LaunchableApp(
    val label: String,
    val packageName: String,
    val labelNorm: String,
    val labelCompact: String,
    val packageNorm: String,
    val packageCompact: String,
)

class AppRepository private constructor(private val context: Context) {

    private val cacheFile = File(context.filesDir, CACHE_FILE_NAME)
    private val iconCache = LruCache<String, ImageBitmap>(ICON_CACHE_SIZE)
    private val lock = Any()
    private val _apps = MutableStateFlow(readCacheFromDisk())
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

    fun ensureLoaded(): List<LaunchableApp> {
        val current = _apps.value
        if (current.isNotEmpty()) {
            return current
        }
        return scanAndPersist()
    }

    fun refreshBlocking(): List<LaunchableApp> = scanAndPersist()

    fun refreshInBackground() {
        Thread { refreshBlocking() }.start()
    }

    fun filter(apps: List<LaunchableApp>, query: String): List<LaunchableApp> {
        val prepared = PreparedQuery.from(query) ?: return apps
        return apps.mapNotNull { app ->
            val score = scoreApp(app, prepared)
            if (score > 0) ScoredApp(app, score) else null
        }.sortedWith(
            compareByDescending<ScoredApp> { it.score }
                .thenBy { it.app.label.lowercase() },
        ).map { it.app }
    }

    private fun scanAndPersist(): List<LaunchableApp> {
        val scanned = scanLaunchableApps()
        synchronized(lock) {
            val previous = _apps.value
            if (previous != scanned) {
                _apps.value = scanned
                writeCacheToDisk(scanned)
                evictMissingIcons(previous, scanned)
            } else if (!cacheFile.exists()) {
                writeCacheToDisk(scanned)
            }
        }
        return _apps.value
    }

    private fun scanLaunchableApps(): List<LaunchableApp> {
        val pm = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(launcherIntent, PackageManager.MATCH_ALL)
            .mapNotNull { resolveInfo ->
                val packageName = resolveInfo.activityInfo.packageName
                if (packageName == context.packageName) {
                    null
                } else {
                    indexedApp(
                        label = resolveInfo.loadLabel(pm).toString(),
                        packageName = packageName,
                    )
                }
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    private fun readCacheFromDisk(): List<LaunchableApp> {
        if (!cacheFile.exists()) {
            return emptyList()
        }
        return try {
            val root = JSONObject(cacheFile.readText())
            val array = root.optJSONArray("apps") ?: return emptyList()
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val label = item.optString("label")
                    val packageName = item.optString("packageName")
                    if (label.isBlank() || packageName.isBlank()) {
                        continue
                    }
                    add(
                        LaunchableApp(
                            label = label,
                            packageName = packageName,
                            labelNorm = item.optString("labelNorm").ifBlank {
                                normalizeForSearch(label)
                            },
                            labelCompact = item.optString("labelCompact").ifBlank {
                                compactForSearch(normalizeForSearch(label))
                            },
                            packageNorm = item.optString("packageNorm").ifBlank {
                                normalizeForSearch(packageName)
                            },
                            packageCompact = item.optString("packageCompact").ifBlank {
                                compactForSearch(normalizeForSearch(packageName))
                            },
                        ),
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeCacheToDisk(apps: List<LaunchableApp>) {
        val array = JSONArray()
        apps.forEach { app ->
            array.put(
                JSONObject()
                    .put("label", app.label)
                    .put("packageName", app.packageName)
                    .put("labelNorm", app.labelNorm)
                    .put("labelCompact", app.labelCompact)
                    .put("packageNorm", app.packageNorm)
                    .put("packageCompact", app.packageCompact),
            )
        }
        val payload = JSONObject()
            .put("version", CACHE_VERSION)
            .put("apps", array)
            .toString()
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
        current.forEach { app ->
            val old = previous.firstOrNull { it.packageName == app.packageName }
            if (old != null && old.label != app.label) {
                iconCache.remove(app.packageName)
            }
        }
    }

    private fun scoreApp(app: LaunchableApp, query: PreparedQuery): Int {
        val labelNorm = app.labelNorm
        val labelCompact = app.labelCompact
        val packageNorm = app.packageNorm
        val packageCompact = app.packageCompact
        val packageTokens = packageNorm.split('.', '-', '_').filter { it.isNotEmpty() }
        val labelSkeleton = skeletonOf(labelNorm, labelCompact)
        val packageSkeleton = skeletonOf(packageNorm, packageCompact)

        prefixScore(labelNorm, labelCompact, query)?.let { return SCORE_PREFIX + it }
        containsScore(labelNorm, labelCompact, query)?.let { return SCORE_PARTIAL + it }

        val aliasScore = aliasScore(labelNorm, labelCompact, packageNorm, packageCompact, query)
        if (aliasScore > 0) {
            return aliasScore
        }

        if (query.romaji.isNotEmpty()) {
            val foldedLabel = foldLatinForRomaji(labelCompact)
            val foldedQuery = foldLatinForRomaji(query.romaji)
            if (foldedLabel.startsWith(foldedQuery) || foldedLabel.contains(foldedQuery)) {
                return SCORE_ROMAJI + if (foldedLabel.startsWith(foldedQuery)) 20 else 0
            }
        }

        if (query.skeleton.length >= 2) {
            val labelHit = skeletonHits(query.skeleton, labelSkeleton)
            val packageHit = skeletonHits(query.skeleton, packageSkeleton)
            if (labelHit > 0) {
                return SCORE_SKELETON + labelHit
            }
            if (packageHit > 0) {
                return SCORE_SKELETON + packageHit / 2
            }
        }

        val packageHit = packageNorm.contains(query.normalized) ||
            packageCompact.contains(query.compact) ||
            packageTokens.any { token ->
                token.startsWith(query.compact) || token.contains(query.compact)
            } ||
            (
                query.romaji.isNotEmpty() &&
                    foldLatinForRomaji(packageCompact).contains(foldLatinForRomaji(query.romaji))
                )
        if (packageHit && query.compact.isNotEmpty()) {
            val prefixBonus = if (
                packageTokens.any { it.startsWith(query.compact) } ||
                packageCompact.startsWith(query.compact)
            ) {
                20
            } else {
                0
            }
            return SCORE_PACKAGE + prefixBonus
        }

        if (query.compact.length >= 2 && isSubsequence(query.compact, labelCompact)) {
            return SCORE_SUBSEQUENCE + subsequenceBonus(query.compact, labelCompact)
        }
        if (
            query.romaji.length >= 2 &&
            isSubsequence(foldLatinForRomaji(query.romaji), foldLatinForRomaji(labelCompact))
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
            querySkeleton.length >= 3 && isSubsequence(querySkeleton, targetSkeleton) -> 10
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
        labelNorm: String,
        labelCompact: String,
        packageNorm: String,
        packageCompact: String,
        query: PreparedQuery,
    ): Int {
        val haystacks = listOf(labelNorm, labelCompact, packageNorm, packageCompact)
        var bestKeywordLevel = 0
        ALIAS_GROUPS.forEach { group ->
            val targetHit = group.targets.any { target ->
                target.isNotEmpty() && haystacks.any { haystack ->
                    haystack == target || haystack.contains(target)
                }
            }
            if (!targetHit) {
                return@forEach
            }
            group.keywords.forEach { keyword ->
                bestKeywordLevel = maxOf(bestKeywordLevel, keywordMatchLevel(query, keyword))
            }
        }
        return when (bestKeywordLevel) {
            2 -> SCORE_ALIAS_EXACT
            1 -> SCORE_ALIAS_PARTIAL
            else -> 0
        }
    }

    private fun keywordMatchLevel(query: PreparedQuery, keyword: String): Int {
        val keywordCompact = compactForSearch(keyword)
        if (query.normalized == keyword || query.compact == keywordCompact) {
            return 2
        }
        if (query.compact.length < 2 && query.normalized.length < 2) {
            return 0
        }
        val prefixHit = keyword.startsWith(query.normalized) ||
            keywordCompact.startsWith(query.compact) ||
            query.normalized.startsWith(keyword) ||
            query.compact.startsWith(keywordCompact)
        if (prefixHit) {
            return 2
        }
        val partialHit = keyword.contains(query.normalized) ||
            keywordCompact.contains(query.compact) ||
            query.normalized.contains(keyword) ||
            query.compact.contains(keywordCompact) ||
            (
                query.romaji.isNotEmpty() &&
                    foldLatinForRomaji(keywordCompact).contains(foldLatinForRomaji(query.romaji))
                ) ||
            (
                query.skeleton.length >= 3 &&
                    skeletonOf(keyword, keywordCompact).let { keywordSkeleton ->
                        keywordSkeleton.contains(query.skeleton) ||
                            isSubsequence(query.skeleton, keywordSkeleton)
                    }
                )
        return if (partialHit) 1 else 0
    }

    private data class ScoredApp(
        val app: LaunchableApp,
        val score: Int,
    )

    private data class PreparedQuery(
        val normalized: String,
        val compact: String,
        val romaji: String,
        val skeleton: String,
        val hasKana: Boolean,
    ) {
        companion object {
            fun from(raw: String): PreparedQuery? {
                val normalized = normalizeForSearch(raw)
                val compact = compactForSearch(normalized)
                if (normalized.isEmpty() && compact.isEmpty()) {
                    return null
                }
                val hasKana = raw.any { ch ->
                    ch in '\u3040'..'\u309F' || ch in '\u30A0'..'\u30FF'
                } || normalized.any { it in '\u3040'..'\u309F' }
                val romaji = if (hasKana) {
                    compactForSearch(toRomaji(normalized))
                } else {
                    compact
                }
                return PreparedQuery(
                    normalized = normalized,
                    compact = compact,
                    romaji = romaji,
                    skeleton = consonantSkeleton(foldLatinForRomaji(romaji)),
                    hasKana = hasKana,
                )
            }
        }
    }

    companion object {
        private const val CACHE_FILE_NAME = "launchable_apps.json"
        private const val CACHE_VERSION = 1
        private const val ICON_CACHE_SIZE = 96
        private const val ICON_SIZE_PX = 96
        private const val SCORE_PREFIX = 1000
        private const val SCORE_PARTIAL = 800
        private const val SCORE_ALIAS_EXACT = 700
        private const val SCORE_ALIAS_PARTIAL = 620
        private const val SCORE_ROMAJI = 500
        private const val SCORE_SKELETON = 400
        private const val SCORE_PACKAGE = 200
        private const val SCORE_SUBSEQUENCE = 100

        @Volatile
        private var instance: AppRepository? = null

        fun get(context: Context): AppRepository {
            return instance ?: synchronized(this) {
                instance ?: AppRepository(context.applicationContext).also { instance = it }
            }
        }

        fun indexedApp(label: String, packageName: String): LaunchableApp {
            val labelNorm = normalizeForSearch(label)
            val packageNorm = normalizeForSearch(packageName)
            return LaunchableApp(
                label = label,
                packageName = packageName,
                labelNorm = labelNorm,
                labelCompact = compactForSearch(labelNorm),
                packageNorm = packageNorm,
                packageCompact = compactForSearch(packageNorm),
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

        private fun foldLatinForRomaji(input: String): String {
            return input.replace('c', 'k').replace('l', 'r')
        }

        private fun skeletonOf(normalized: String, compact: String): String {
            val hasKana = normalized.any { it in '\u3040'..'\u309F' }
            val latin = if (hasKana) compactForSearch(toRomaji(normalized)) else compact
            return consonantSkeleton(foldLatinForRomaji(latin))
        }

        private fun consonantSkeleton(latin: String): String {
            return buildString(latin.length) {
                for (ch in latin.lowercase()) {
                    when {
                        ch in 'a'..'z' && ch !in "aeiou" -> append(ch)
                        ch.isDigit() -> append(ch)
                    }
                }
            }
        }

        private fun isSubsequence(query: String, target: String): Boolean {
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

        private fun subsequenceBonus(query: String, target: String): Int {
            val start = target.indexOf(query.first())
            return if (start == 0) 10 else 0
        }

        private fun toRomaji(normalized: String): String {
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

        private data class AliasGroup(
            val keywords: List<String>,
            val targets: List<String>,
        )

        private val ALIAS_GROUPS: List<AliasGroup> = listOf(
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
            AliasGroup(
                keywords = group.keywords.map(::normalizeForSearch).distinct(),
                targets = group.targets.map(::normalizeForSearch).distinct(),
            )
        }

        private fun alias(keywords: List<String>, targets: List<String>) =
            AliasGroup(keywords, targets)
    }
}
