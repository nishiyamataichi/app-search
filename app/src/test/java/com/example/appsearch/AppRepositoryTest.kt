package com.example.appsearch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppRepositoryTest {

    private val fixtureApps: List<LaunchableApp> = listOf(
        AppRepository.indexedApp("Google Play ストア", "com.android.vending", ".AssetBrowserActivity"),
        AppRepository.indexedApp("Discord", "com.discord", "com.discord.main.MainDefault"),
        AppRepository.indexedApp("LINE", "jp.naver.line.android", ".activity.SplashActivity"),
        AppRepository.indexedApp("Slack", "com.Slack", "slack.features.home.HomeActivity"),
        AppRepository.indexedApp("X", "com.twitter.android", ".StartActivity"),
        AppRepository.indexedApp("Instagram", "com.instagram.android", ".activity.MainTabActivity"),
        AppRepository.indexedApp("TikTok", "com.zhiliaoapp.musically", "com.ss.android.ugc.aweme.splash.SplashActivity"),
        AppRepository.indexedApp("YouTube", "com.google.android.youtube", ".app.honeycomb.Shell\$HomeActivity"),
        AppRepository.indexedApp("Netflix", "com.netflix.mediaclient", ".ui.launch.UIWebViewActivity"),
        AppRepository.indexedApp("Prime Video", "com.amazon.avod.thirdpartyclient", ".LauncherActivity"),
        AppRepository.indexedApp("Spotify", "com.spotify.music", ".MainActivity"),
        AppRepository.indexedApp("Google", "com.google.android.googlequicksearchbox", ".SearchActivity"),
        AppRepository.indexedApp("Chrome", "com.android.chrome", "com.google.android.apps.chrome.Main"),
        AppRepository.indexedApp("マップ", "com.google.android.apps.maps", "com.google.android.maps.MapsActivity"),
        AppRepository.indexedApp("Gmail", "com.google.android.gm", ".ConversationListActivityGmail"),
        AppRepository.indexedApp("フォト", "com.google.android.apps.photos", ".home.HomeActivity"),
        AppRepository.indexedApp("Google ドライブ", "com.google.android.apps.docs", ".app.NewMainProxyActivity"),
        AppRepository.indexedApp("カレンダー", "com.google.android.calendar", "com.android.calendar.AllInOneActivity"),
        AppRepository.indexedApp("Google 翻訳", "com.google.android.apps.translate", ".TranslateActivity"),
        AppRepository.indexedApp("電話", "com.google.android.dialer", ".extensions.GoogleDialtactsActivity"),
        AppRepository.indexedApp("カメラ", "com.google.android.GoogleCamera", "com.android.camera.CameraLauncher"),
        AppRepository.indexedApp("時計", "com.google.android.deskclock", "com.android.deskclock.DeskClock"),
        AppRepository.indexedApp("電卓", "com.google.android.calculator", "com.android.calculator2.Calculator"),
        AppRepository.indexedApp("設定", "com.android.settings", ".Settings"),
        AppRepository.indexedApp("Keep メモ", "com.google.android.keep", ".activities.BrowseActivity"),
        AppRepository.indexedApp("天気", "com.example.weather", ".MainActivity"),
        AppRepository.indexedApp("PayPay", "jp.ne.paypay.android.app", ".MainActivity"),
        AppRepository.indexedApp("Amazon ショッピング", "com.amazon.mShop.android.shopping", ".HomeActivity"),
        AppRepository.indexedApp("楽天市場", "jp.co.rakuten.android", ".MainActivity"),
        AppRepository.indexedApp("マクドナルド", "jp.co.mcdonalds.android", ".MainActivity"),
        AppRepository.indexedApp("Starbucks Japan", "com.starbucks.jp", ".MainActivity"),
        AppRepository.indexedApp("Uber Eats", "com.ubercab.eats", ".core.activity.RootActivity"),
        AppRepository.indexedApp("メッセージ", "com.google.android.apps.messaging", ".ui.ConversationListActivity"),
        AppRepository.indexedApp("alpha tool", "com.example.alpha.one", ".MainActivity"),
        AppRepository.indexedApp("Alpha Tool", "com.example.alpha.two", ".MainActivity"),
        AppRepository.indexedApp("Beta! App・Pro", "com.example.beta_app-pro", ".MainActivity"),
    )

    @Test
    fun aliasGroups_containsAll31PreparedGroups() {
        val groups = AppRepository.ALIAS_GROUPS
        assertEquals(31, groups.size)
        groups.forEach { group ->
            assertTrue(group.keywords.isNotEmpty())
            assertTrue(group.targets.isNotEmpty())
            assertTrue(group.targets.all { it.isNotEmpty() })
        }
    }

    @Test
    fun searchEquivalence_matchesOriginalScoringAcrossDiverseQueries() {
        val index = AppSearchIndex { AppRepository.ALIAS_GROUPS }
        val queries = listOf(
            "",
            "   ",
            "\t\n",
            "a",
            "x",
            "あ",
            "電",
            "m",
            "1",
            "!",
            ".",
            "ー",
            "・",
            "line",
            "らいん",
            "ライン",
            "ﾗｲﾝ",
            "ｇｍａｉｌ",
            "you",
            "tube",
            "play",
            "ストア",
            "すと",
            "com",
            "jp.naver",
            "maps",
            "地図",
            "ch",
            "chr",
            "kuro",
            "kuroーmu",
            "くろーむ",
            "くる",
            "clome",
            "krome",
            "raine",
            "puraimu",
            "disuko",
            "yuuchuubu",
            "makudonarudo",
            "すたば",
            "スタバ",
            "sutaba",
            "gm",
            "gml",
            "dsc",
            "dsk",
            "ytb",
            "ntf",
            "spt",
            "clc",
            "cmr",
            "ksk",
            "mkr",
            "mkn",
            "あぷり",
            "いんすとーる",
            "ダウンロード",
            "だうん",
            "通",
            "通話",
            "ぼいちゃ",
            "めっせーじ",
            "っせーじ",
            "sns",
            "どうが",
            "えいが",
            "おんがく",
            "けんさく",
            "ぶらうざ",
            "ちず",
            "めーる",
            "しゃしん",
            "ぎゃらりー",
            "ふぁいる",
            "よてい",
            "ほんやく",
            "でんわ",
            "かめら",
            "あらーむ",
            "けいさんき",
            "wifi",
            "wi-fi",
            "ぶるーとぅーす",
            "めも",
            "てんき",
            "けっさい",
            "pay",
            "かいもの",
            "らくてん",
            "ごはん",
            "ランチ",
            "カフェ",
            "でりばりー",
            "burger",
            "uber",
            "talk",
            "vending",
            "quicksearchbox",
            "avod",
            "amazonvideo",
            "alpha",
            "alpha!",
            "beta",
            "pro",
            "bap",
            "grm",
            "nvr",
            "sbf",
            "dcr",
            "xyznotfound",
        )

        val referenceFilter = OriginalFilterReference(AppRepository.ALIAS_GROUPS)
        queries.forEach { query ->
            val expected = referenceFilter.filter(fixtureApps, query)
            val actual = index.filter(fixtureApps, query)
            assertEquals("Mismatch for query=<$query>", expected, actual)
        }
    }

    @Test
    fun searchIndex_refreshesWhenAppsListReferenceChanges() {
        val index = AppSearchIndex { AppRepository.ALIAS_GROUPS }
        val firstList = fixtureApps.take(5)
        val firstResult = index.filter(firstList, "discord")
        assertEquals(listOf("com.discord"), firstResult.map { it.packageName })

        val updatedList = firstList + AppRepository.indexedApp("Discord Canary", "com.discord.canary", ".Main")
        val updatedResult = index.filter(updatedList, "discord")
        assertEquals(listOf("com.discord", "com.discord.canary"), updatedResult.map { it.packageName })
    }

    @Test
    fun parseCacheJson_legacyV1WithoutActivityName_parsesSafelyAndFlagsMigration() {
        val legacyJson = """
            {
              "version": 1,
              "apps": [
                {
                  "label": "Chrome",
                  "packageName": "com.android.chrome",
                  "labelNorm": "chrome",
                  "labelCompact": "chrome",
                  "packageNorm": "com.android.chrome",
                  "packageCompact": "comandroidchrome"
                }
              ]
            }
        """.trimIndent()

        val parsed = AppRepository.parseCacheJson(legacyJson)
        assertEquals(1, parsed.version)
        assertEquals(1, parsed.apps.size)
        assertEquals("Chrome", parsed.apps[0].label)
        assertEquals("com.android.chrome", parsed.apps[0].packageName)
        assertEquals("", parsed.apps[0].activityName)
        assertTrue(parsed.needsMigration)
    }

    @Test
    fun parseCacheJson_nullActivityNameAndMissingDerivedFields_fallsBackWithoutNullLiterals() {
        val jsonWithNulls = """
            {
              "version": 2,
              "apps": [
                {
                  "label": "マップ",
                  "packageName": "com.google.android.apps.maps",
                  "activityName": null,
                  "labelNorm": null,
                  "labelCompact": "",
                  "packageNorm": null,
                  "packageCompact": null
                },
                {
                  "label": null,
                  "packageName": "com.invalid.nolabel"
                }
              ]
            }
        """.trimIndent()

        val parsed = AppRepository.parseCacheJson(jsonWithNulls)
        assertEquals(1, parsed.apps.size)
        val app = parsed.apps[0]
        assertEquals("", app.activityName)
        assertEquals("まっぷ", app.labelNorm)
        assertEquals("まっぷ", app.labelCompact)
        assertEquals("com.google.android.apps.maps", app.packageNorm)
        assertEquals("comgoogleandroidappsmaps", app.packageCompact)
        assertTrue(parsed.needsMigration)
    }

    @Test
    fun parseCacheJson_malformedOrMissingArray_returnsEmptyWithoutThrowing() {
        val malformed = AppRepository.parseCacheJson("{not valid json")
        assertTrue(malformed.apps.isEmpty())
        assertFalse(malformed.needsMigration)

        val missingArray = AppRepository.parseCacheJson("""{"version": 2}""")
        assertTrue(missingArray.apps.isEmpty())
        assertFalse(missingArray.needsMigration)
    }

    @Test
    fun serializeAndParseCacheJson_v2RoundTrip_preservesActivityNameWithoutMigration() {
        val original = listOf(
            AppRepository.indexedApp("Chrome", "com.android.chrome", "com.google.android.apps.chrome.Main"),
            AppRepository.indexedApp("電卓", "com.google.android.calculator", "com.android.calculator2.Calculator"),
        )
        val json = AppRepository.serializeCacheJson(original)
        val parsed = AppRepository.parseCacheJson(json)
        assertEquals(AppRepository.CACHE_VERSION, parsed.version)
        assertEquals(original, parsed.apps)
        assertFalse(parsed.needsMigration)
    }

    @Test
    fun isRefreshDue_handlesMigrationVersionTtlAndClockRollback() {
        val now = 1_000_000L
        val ttl = AppRepository.REFRESH_TTL_MS
        assertTrue(AppRepository.isRefreshDue(needsMigration = true, loadedVersion = 2, lastScanMs = now, nowMs = now))
        assertTrue(AppRepository.isRefreshDue(needsMigration = false, loadedVersion = 1, lastScanMs = now, nowMs = now))
        assertTrue(AppRepository.isRefreshDue(needsMigration = false, loadedVersion = 2, lastScanMs = 0L, nowMs = now))
        assertTrue(AppRepository.isRefreshDue(needsMigration = false, loadedVersion = 2, lastScanMs = now - ttl, nowMs = now))
        assertTrue(AppRepository.isRefreshDue(needsMigration = false, loadedVersion = 2, lastScanMs = now + 1000L, nowMs = now))
        assertFalse(AppRepository.isRefreshDue(needsMigration = false, loadedVersion = 2, lastScanMs = now - ttl + 1L, nowMs = now))
    }

    /**
     * Verbatim reference copy of the pre-optimization AppRepository scoring/ranking logic.
     */
    private class OriginalFilterReference(
        preparedGroups: List<PreparedAliasGroup>,
    ) {
        private val aliasGroups = preparedGroups.map { group ->
            group.keywords.map { it.normalized } to group.targets
        }

        private data class ScoredApp(val app: LaunchableApp, val score: Int)

        private data class PreparedQuery(
            val normalized: String,
            val compact: String,
            val romaji: String,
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
                    return PreparedQuery(
                        normalized = normalized,
                        compact = compact,
                        romaji = romaji,
                        skeleton = AppRepository.consonantSkeleton(AppRepository.foldLatinForRomaji(romaji)),
                        hasKana = hasKana,
                    )
                }
            }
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

        private fun scoreApp(app: LaunchableApp, query: PreparedQuery): Int {
            val labelNorm = app.labelNorm
            val labelCompact = app.labelCompact
            val packageNorm = app.packageNorm
            val packageCompact = app.packageCompact
            val packageTokens = packageNorm.split('.', '-', '_').filter { it.isNotEmpty() }
            val labelSkeleton = AppRepository.skeletonOf(labelNorm, labelCompact)
            val packageSkeleton = AppRepository.skeletonOf(packageNorm, packageCompact)

            prefixScore(labelNorm, labelCompact, query)?.let { return 1000 + it }
            containsScore(labelNorm, labelCompact, query)?.let { return 800 + it }

            val aliasScore = aliasScore(labelNorm, labelCompact, packageNorm, packageCompact, query)
            if (aliasScore > 0) {
                return aliasScore
            }

            if (query.romaji.isNotEmpty()) {
                val foldedLabel = AppRepository.foldLatinForRomaji(labelCompact)
                val foldedQuery = AppRepository.foldLatinForRomaji(query.romaji)
                if (foldedLabel.startsWith(foldedQuery) || foldedLabel.contains(foldedQuery)) {
                    return 500 + if (foldedLabel.startsWith(foldedQuery)) 20 else 0
                }
            }

            if (query.skeleton.length >= 2) {
                val labelHit = skeletonHits(query.skeleton, labelSkeleton)
                val packageHit = skeletonHits(query.skeleton, packageSkeleton)
                if (labelHit > 0) {
                    return 400 + labelHit
                }
                if (packageHit > 0) {
                    return 400 + packageHit / 2
                }
            }

            val packageHit = packageNorm.contains(query.normalized) ||
                packageCompact.contains(query.compact) ||
                packageTokens.any { token ->
                    token.startsWith(query.compact) || token.contains(query.compact)
                } ||
                (
                    query.romaji.isNotEmpty() &&
                        AppRepository.foldLatinForRomaji(packageCompact)
                            .contains(AppRepository.foldLatinForRomaji(query.romaji))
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
                return 200 + prefixBonus
            }

            if (query.compact.length >= 2 && AppRepository.isSubsequence(query.compact, labelCompact)) {
                return 100 + AppRepository.subsequenceBonus(query.compact, labelCompact)
            }
            if (
                query.romaji.length >= 2 &&
                AppRepository.isSubsequence(
                    AppRepository.foldLatinForRomaji(query.romaji),
                    AppRepository.foldLatinForRomaji(labelCompact),
                )
            ) {
                return 100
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

        private fun prefixScore(labelNorm: String, labelCompact: String, query: PreparedQuery): Int? {
            return when {
                query.normalized.isNotEmpty() && labelNorm.startsWith(query.normalized) -> 40
                query.compact.isNotEmpty() && labelCompact.startsWith(query.compact) -> 20
                else -> null
            }
        }

        private fun containsScore(labelNorm: String, labelCompact: String, query: PreparedQuery): Int? {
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
            aliasGroups.forEach { (keywords, targets) ->
                val targetHit = targets.any { target ->
                    target.isNotEmpty() && haystacks.any { haystack ->
                        haystack == target || haystack.contains(target)
                    }
                }
                if (!targetHit) {
                    return@forEach
                }
                keywords.forEach { keyword ->
                    bestKeywordLevel = maxOf(bestKeywordLevel, keywordMatchLevel(query, keyword))
                }
            }
            return when (bestKeywordLevel) {
                2 -> 700
                1 -> 620
                else -> 0
            }
        }

        private fun keywordMatchLevel(query: PreparedQuery, keyword: String): Int {
            val keywordCompact = AppRepository.compactForSearch(keyword)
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
                        AppRepository.foldLatinForRomaji(keywordCompact)
                            .contains(AppRepository.foldLatinForRomaji(query.romaji))
                    ) ||
                (
                    query.skeleton.length >= 3 &&
                        AppRepository.skeletonOf(keyword, keywordCompact).let { keywordSkeleton ->
                            keywordSkeleton.contains(query.skeleton) ||
                                AppRepository.isSubsequence(query.skeleton, keywordSkeleton)
                        }
                    )
            return if (partialHit) 1 else 0
        }
    }
}
