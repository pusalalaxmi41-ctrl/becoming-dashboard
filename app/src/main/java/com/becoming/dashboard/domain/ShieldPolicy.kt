package com.becoming.dashboard.domain

import java.net.URI
import java.net.URLDecoder
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

// Whole-app choices are restricted to social/discovery apps so Phone Calls,
// WhatsApp, Calculator, ChatGPT, Claude, Android Settings and our own recovery controls
// can never become locked targets.
enum class SocialApp(val label: String, val packageId: String, val hosts: Set<String>) {
    INSTAGRAM("Instagram", "com.instagram.android", setOf("instagram.com")),
    YOUTUBE("YouTube", "com.google.android.youtube", setOf("youtube.com", "youtu.be")),
    FACEBOOK("Facebook", "com.facebook.katana", setOf("facebook.com", "fb.watch")),
    SNAPCHAT("Snapchat", "com.snapchat.android", setOf("snapchat.com")),
    PINTEREST("Pinterest", "com.pinterest", setOf("pinterest.com")),
    X("X", "com.twitter.android", setOf("x.com", "twitter.com"))
}

data class QuietHours(
    val start: LocalTime,
    val end: LocalTime,
    val weekdays: Set<Int>,
    val zone: ZoneId
) {
    init {
        require(start != end && weekdays.isNotEmpty() && weekdays.all { it in 0..6 })
    }

    fun activeNight(now: Instant): LocalDate? {
        val local = now.atZone(zone)
        val date = local.toLocalDate()
        val time = local.toLocalTime()
        val night = when {
            start < end && time >= start && time < end -> date
            start > end && time >= start -> date
            start > end && time < end -> date.minusDays(1)
            else -> return null
        }
        return night.takeIf { it.dayOfWeek.value % 7 in weekdays }
    }

    fun nextReminder(now: Instant, leadMinutes: Long, skip: String?): Instant? {
        val today = now.atZone(zone).toLocalDate()
        return (0L..8L).asSequence()
            .map { today.plusDays(it) }
            .filter { it.dayOfWeek.value % 7 in weekdays && it.toString() != skip }
            .map { it.atTime(start).atZone(zone).minusMinutes(leadMinutes).toInstant() }
            .firstOrNull { it > now }
    }
}

data class ShieldRules(
    val everyday: Boolean = false,
    val selected: Set<SocialApp> = setOf(SocialApp.INSTAGRAM, SocialApp.YOUTUBE),
    val alwaysBlocked: Set<SocialApp> = emptySet(),
    val panicUntil: Long = 0L,
    val panicMinutes: Int = 15,
    val protectPanic: Boolean = false,
    val bedtimeEnabled: Boolean = false,
    val releaseTime: LocalTime = LocalTime.of(7, 0),
    val skippedNight: String? = null,
    val chromeEnabled: Boolean = false,
    val domains: Set<String> = emptySet(),
    val phrases: Set<String> = emptySet(),
    val autoPanic: Boolean = false,
    // v39 Automatic Panic Simulator & Additional Controls
    val builtInKeywordsEnabled: Boolean = false,
    val searchAppsAutoPanicEnabled: Boolean = false,
    val progressiveEscalationEnabled: Boolean = true,
    val firstStrikeMinutes: Int = 15,
    val secondStrikeMinutes: Int = 30,
    val autoStrikeCount: Int = 0,
    val lastStrikeEpochMs: Long = 0L,
    val fullScreenPanicLock: Boolean = true,
    val floatingPetEnabled: Boolean = false,
    val blurShieldEnabled: Boolean = true,
    val laptopSyncEnabled: Boolean = false,
    val laptopBaseUrl: String = "http://192.168.0.5:7788",
    val lastTriggerSummary: String = "No auto-triggers recorded yet."
) {
    fun changesPaused(now: Long) = protectPanic && now < panicUntil

    fun mayEndPanic(now: Long, elapsed: Long, request: PanicExitRequest?): Boolean =
        !changesPaused(now) || (request != null && request.deadline == panicUntil &&
            request.secondsLeft(elapsed) == 0L)

    fun startPanic(now: Long, minutes: Int = panicMinutes): ShieldRules {
        require(minutes in setOf(5, 15, 30))
        if (selected.isEmpty() || panicUntil > now) return this
        return copy(panicMinutes = minutes, panicUntil = now + minutes * 60_000L)
    }

    fun extendPanic(now: Long, extraMinutes: Int = 5): ShieldRules {
        val base = maxOf(now, panicUntil)
        return copy(panicUntil = base + extraMinutes.coerceIn(1, 60) * 60_000L)
    }

    fun triggerAutoPanicStrike(now: Long, scrubbedSurfaceLabel: String, formattedTime: String): ShieldRules {
        if (panicUntil > now) return this
        val resetWindowMs = 12L * 3600_000L
        val nextStrikes = if (now - lastStrikeEpochMs > resetWindowMs) 1 else (autoStrikeCount + 1)
        val lockMins = if (progressiveEscalationEnabled) {
            if (nextStrikes >= 2) secondStrikeMinutes else firstStrikeMinutes
        } else {
            panicMinutes
        }
        val summary = if (progressiveEscalationEnabled && nextStrikes >= 2) {
            "[$formattedTime] Escalated ${lockMins}m Auto-Panic (Strike #$nextStrikes) · $scrubbedSurfaceLabel"
        } else {
            "[$formattedTime] ${lockMins}m Auto-Panic (Strike #1) · $scrubbedSurfaceLabel"
        }
        return copy(
            panicUntil = now + lockMins * 60_000L,
            autoStrikeCount = nextStrikes,
            lastStrikeEpochMs = now,
            lastTriggerSummary = summary
        )
    }

    fun appBlock(app: SocialApp?, now: Instant, hours: QuietHours?): BlockReason? {
        if (app == null) return null
        if (app in selected && now.toEpochMilli() < panicUntil) return BlockReason.PANIC
        if (app in alwaysBlocked) return BlockReason.ALWAYS
        if (bedtimeEnabled && app in selected) {
            val night = hours?.activeNight(now)
            if (night != null && night.toString() != skippedNight) return BlockReason.BEDTIME
        }
        return null
    }

    companion object {
        /** Production phone first-install defaults: Auto-Panic Simulator, Protect Panic, and Everyday Reels/Shorts ready out-of-the-box. */
        fun productionPhoneDefaults(): ShieldRules = ShieldRules(
            everyday = true,
            selected = setOf(
                SocialApp.INSTAGRAM,
                SocialApp.YOUTUBE,
                SocialApp.PINTEREST,
                SocialApp.X,
                SocialApp.FACEBOOK,
                SocialApp.SNAPCHAT
            ),
            panicMinutes = 15,
            protectPanic = true,
            chromeEnabled = true,
            autoPanic = true,
            builtInKeywordsEnabled = true,
            searchAppsAutoPanicEnabled = true,
            progressiveEscalationEnabled = true,
            firstStrikeMinutes = 15,
            secondStrikeMinutes = 30,
            fullScreenPanicLock = true,
            floatingPetEnabled = false,
            blurShieldEnabled = true,
            laptopSyncEnabled = false
        )
    }
}

/** A deliberate in-app exit. Leaving the screen discards the pending request. */
data class PanicExitRequest(val deadline: Long, val startedElapsed: Long) {
    fun secondsLeft(elapsed: Long): Long {
        val waited = (elapsed - startedElapsed).coerceAtLeast(0L)
        return ((30_000L - waited).coerceAtLeast(0L) + 999L) / 1_000L
    }
}

data class ShieldDecision(
    val app: SocialApp?,
    val block: BlockReason?,
    val startPanic: Boolean,
    val matchedContent: Boolean
)

fun ShieldRules.decide(
    app: SocialApp?,
    site: SiteDecision?,
    now: Instant,
    hours: QuietHours?,
    alreadyMatched: Boolean
): ShieldDecision {
    val destination = site.takeIf { chromeEnabled || searchAppsAutoPanicEnabled }
    val target = app ?: destination?.socialApp
    val matched = destination?.restricted == true
    return ShieldDecision(
        app = target,
        block = if (matched) BlockReason.CONTENT else appBlock(target, now, hours),
        startPanic = matched && !alreadyMatched && autoPanic && selected.isNotEmpty() && now.toEpochMilli() >= panicUntil,
        matchedContent = matched
    )
}

enum class BlockReason { PANIC, BEDTIME, ALWAYS, CONTENT }

data class SiteDecision(val socialApp: SocialApp?, val restricted: Boolean)

/**
 * Evaluate a visible Chrome/browser destination in memory.
 * The result contains no URL, query, page text or matched word.
 */
object DestinationRules {
    private val hostname = Regex("""(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}""")
    private val separators = Regex("""[^\p{L}\p{N}]+""")

    fun validDomain(value: String) = hostname.matches(value)
    fun normalize(value: String) = value.lowercase(Locale.ROOT).replace(separators, " ").trim()
    private fun String.belongsTo(domain: String) = this == domain || endsWith(".$domain")

    fun evaluate(address: String, rules: ShieldRules): SiteDecision? {
        if (!rules.chromeEnabled || address.isBlank() || address.length > 4096) return null
        val trimmed = address.trim()
        val uri = runCatching {
            URI(if ("://" in trimmed) trimmed else "https://$trimmed")
        }.getOrNull() ?: return null
        if (uri.scheme !in setOf("https", "http") || uri.userInfo != null) return null
        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return null
        if (!validDomain(host)) return null
        val app = SocialApp.values().find { site -> site.hosts.any { host.belongsTo(it) } }
        if (rules.domains.any { host.belongsTo(it) }) return SiteDecision(app, true)
        val query = if ((host.belongsTo("google.com") || host.belongsTo("google.co.in") || host.belongsTo("bing.com") || host.belongsTo("duckduckgo.com")) &&
            (uri.path == "/search" || uri.path.isNullOrEmpty() || uri.path == "/")
        ) {
            val encoded = uri.rawQuery?.split('&')?.firstOrNull { it.startsWith("q=") }?.drop(2)
            encoded?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
        } else null
        val combinedRaw = host + " " + uri.path.orEmpty() + " " + query.orEmpty()
        val words = " " + normalize(combinedRaw) + " "
        val customMatched = rules.phrases.any { term -> term.isNotBlank() && " $term " in words }
        val builtInMatched = rules.builtInKeywordsEnabled && AutoPanicKeywords.matchesSingleTrigger(combinedRaw)
        return SiteDecision(app, customMatched || builtInMatched)
    }

    /**
     * Evaluates either a full web address OR a raw search query typed/shown in Chrome omnibox,
     * Google Search, Pinterest search bar, YouTube search bar, or X search bar.
     */
    fun evaluateAddressOrSearchQuery(rawInput: String, rules: ShieldRules): SiteDecision? {
        if ((!rules.chromeEnabled && !rules.searchAppsAutoPanicEnabled) || rawInput.isBlank() || rawInput.length > 4096) {
            return null
        }
        evaluate(rawInput, rules.copy(chromeEnabled = true))?.let { return it }
        if (AutoPanicKeywords.isSafeWhitelistedText(rawInput)) return SiteDecision(null, false)
        val matched = AutoPanicKeywords.matchesSearchQuery(rawInput, rules)
        return SiteDecision(null, matched)
    }
}

/**
 * Full v39 Automatic Panic Simulator keyword & boundary detector.
 * - Zero raw keywords or user text are ever logged, persisted, or displayed.
 * - Strictly excludes our own app, Settings, Phone Calls, WhatsApp, Calculator, ChatGPT, and Claude.
 */
object AutoPanicKeywords {
    val BUILT_IN_KEYWORDS: List<String> = listOf(
        "hentai", "porn", "russian sex", "russiansex", "xxx",
        "pornhub", "xvideos", "xnxx", "xhamster", "redtube", "youporn",
        "spankbang", "onlyfans", "chaturbate", "stripchat", "nhentai",
        "hanime", "rule34", "erome", "beeg", "brazzers", "eporner",
        "hqporner", "sexvideo", "sex video", "adult video", "nude",
        "naked", "topless", "boobs", "breast", "breasts", "camgirl", "milf", "javhd",
        "missav", "sxyprn", "fapello", "motherless", "tnaflix",
        "nsfw", "uncensored", "ecchi", "nudity", "pornstar",
        // Girl / Woman / Body / Clothing / Search-trigger keywords (Pinterest, YouTube, Chrome, Google, X)
        "girl", "girls", "woman", "women", "female", "females", "lady", "ladies",
        "babe", "babes", "chick", "chicks", "baddie", "waifu", "aunty", "bhabhi",
        "full body", "full-body", "fullbody",
        "full body girl", "full-body girl", "fullbody girl",
        "girl full body", "girl full-body", "girl fullbody",
        "woman full body", "woman full-body", "full body woman", "full-body woman",
        "see girl", "see girls", "see woman", "see women", "watch girl", "watch girls",
        "woman girl", "girl photo", "girl photos", "girls photo", "girls photos",
        "girl pic", "girl pics", "girls pic", "girls pics",
        "girl image", "girl images", "girls image", "girls images",
        "girl body", "girls body", "woman body", "women body", "female body",
        "girl figure", "girl posing", "girl poses", "girl pose", "girl photoshoot",
        "cute girl", "cute girls", "pretty girl", "pretty girls", "beautiful girl", "beautiful girls",
        "desi girl", "korean girl", "russian girl", "college girl", "school girl",
        "crop top", "mini skirt", "short dress", "tight dress", "bodycon", "backless",
        "strapless", "off shoulder", "low cut", "deep neck", "short shorts", "booty shorts",
        "yoga pants", "leggings", "gym girl", "fitness girl", "thighs", "thick thighs",
        "hips", "waist", "navel", "belly", "midriff", "abs girl",
        "bikini", "lingerie", "swimsuit", "swimwear", "thong", "cleavage",
        "boudoir", "gravure", "playboy", "maxim", "fansly", "stripper",
        "striptease", "lapdance", "underboob", "sideboob", "booty",
        "twerk", "twerking", "panties", "bra", "underwear", "babydoll", "fishnet", "corset",
        "see through", "seethrough", "try on haul", "haul bikini", "beach girl",
        "hot girl", "hot girls", "hot woman", "hot women", "hot model", "hot actress",
        "sexy", "sexy girl", "sexy women", "sexy model", "sexy actress", "sexy video", "sexy dance",
        "bold scene", "bed scene", "hot scene", "kissing scene", "intimate scene", "item song",
        "seductive", "sensual", "thirst trap", "insta baddie", "curvy", "curvy girl", "thick girl",
        "wet saree", "desi hot", "bikini girl", "swimsuit girl", "lingerie girl",
        "crop top girl", "mini skirt girl", "tight dress girl", "yoga pants girl",
        "girl selfie", "girl mirror", "girl in bed", "girl wallpaper",
        "actress hot", "actress photo", "model photo", "model pose", "pinup"
    )

    val BLOCKER_NOTICE_PHRASES: List<String> = listOf(
        "adult content blocked",
        "pornography is blocked",
        "blocked by blockerx",
        "this adult site is blocked",
        "adult website blocked"
    )

    private val BROWSER_TOKENS = listOf(
        "com.android.chrome", "chrome", "emmx", "brave", "firefox", "opera", "sbrowser",
        "vivo.browser", "browser", "duckduckgo", "ucmobile", "vivaldi", "kiwi", "yandex",
        "webview"
    )

    private val SEARCH_APP_TOKENS = listOf(
        "googlequicksearchbox", "velvet", "bing",
        "pinterest", "youtube", "twitter", "instagram", "reddit", "snapchat", "facebook",
        "tiktok", "musically"
    )

    private val SAFE_EXCLUDED_PACKAGES = listOf(
        "com.becoming.dashboard",
        "com.alliance.shieldpet",
        "android.settings",
        "com.android.settings",
        "permissioncontroller",
        "permissionmanager",
        "packageinstaller",
        "systemui",
        "launcher",
        "dialer",
        "incallui",
        "telecom",
        "com.whatsapp",
        "com.openai.chatgpt",
        "com.anthropic.claude",
        "calculator"
    )

    val AFFIRMATIONS: List<String> = listOf(
        "\"I am in full command of my mind, my energy, and my future.\"",
        "\"This urge is just a temporary chemical wave. It will peak and pass—I remain in control.\"",
        "\"I choose self-respect over regret. Tomorrow's version of me is thanking me right now.\"",
        "\"My attention is my most valuable currency. I refuse to give it away to pixels.\"",
        "\"Stand up, take 5 deep breaths, and drink cold water. You have already won.\""
    )

    val WHY_REASONS: List<String> = listOf(
        "✦ To reclaim my mental sharpness, deep focus, and relentless ambition.",
        "✦ To live with 100% integrity—the same person in private as I am in public.",
        "✦ To protect my dopamine baseline, confidence, and real-world relationships.",
        "✦ Because every urge I defeat makes me stronger, calmer, and more unstoppable."
    )

    fun isKeyboardPackage(pkg: String): Boolean {
        val p = pkg.lowercase(Locale.ROOT)
        return p.contains("inputmethod") ||
            p.contains("latinime") ||
            p.contains("gboard") ||
            p.contains("honeyboard") ||
            p.contains("swiftkey") ||
            p.contains("keyboard")
    }

    fun isExcludedSafePackage(pkg: String): Boolean {
        val p = pkg.lowercase(Locale.ROOT)
        if (p.isBlank()) return true
        return SAFE_EXCLUDED_PACKAGES.any { p == it || p.contains(it) }
    }

    fun isBrowserPackage(pkg: String): Boolean {
        val p = pkg.lowercase(Locale.ROOT)
        if (isExcludedSafePackage(p)) return false
        return BROWSER_TOKENS.any { p.contains(it) }
    }

    fun detectionEnabledFor(pkg: String, rules: ShieldRules): Boolean {
        if (!isSupportedSearchOrBrowserPackage(pkg)) return false
        return if (isBrowserPackage(pkg)) rules.chromeEnabled else rules.searchAppsAutoPanicEnabled
    }

    fun isSupportedSearchOrBrowserPackage(pkg: String): Boolean {
        val p = pkg.lowercase(Locale.ROOT)
        if (isExcludedSafePackage(p)) return false
        return isBrowserPackage(p) ||
            SEARCH_APP_TOKENS.any { p.contains(it) } ||
            p.contains("blocker") ||
            p.contains("blocksite") ||
            p.contains("detox")
    }

    fun isSafeWhitelistedText(raw: String): Boolean {
        val lower = raw.trim().lowercase(Locale.ROOT)
        return lower.isEmpty() ||
            lower.contains("pusalalaxmi41-ctrl.github.io") ||
            lower.contains("github.com/pusalalaxmi41-ctrl") ||
            lower.contains("supabase.co") ||
            lower.contains("127.0.0.1") ||
            lower.contains("192.168.") ||
            lower.contains("10.207.") ||
            lower.contains("ntfy.sh") ||
            lower.contains("becomingdashboard") ||
            lower.contains("allianceshield") ||
            lower.contains("alliance shield")
    }

    fun matchesSingleTrigger(raw: String): Boolean {
        val lower = raw.trim().lowercase(Locale.ROOT)
        if (isSafeWhitelistedText(lower)) return false
        return BUILT_IN_KEYWORDS.any { kw -> containsKeywordWithBoundary(lower, kw) }
    }

    fun matchesSearchQuery(raw: String, rules: ShieldRules): Boolean {
        val lower = raw.trim().lowercase(Locale.ROOT)
        if (isSafeWhitelistedText(lower)) return false
        if (rules.domains.any { d -> lower == d || lower.contains(".$d") || lower.startsWith("$d/") }) {
            return true
        }
        if (rules.phrases.any { kw -> kw.length >= 2 && containsKeywordWithBoundary(lower, kw) }) {
            return true
        }
        if (rules.builtInKeywordsEnabled && BUILT_IN_KEYWORDS.any { kw -> containsKeywordWithBoundary(lower, kw) }) {
            return true
        }
        return false
    }

    fun matchesViewportContent(rawViewport: String, effectivePkg: String, rules: ShieldRules): Boolean {
        val lower = rawViewport.trim().lowercase(Locale.ROOT)
        if (isSafeWhitelistedText(lower)) return false
        val pkg = effectivePkg.lowercase(Locale.ROOT)
        // Never scan Instagram/X/Facebook/Snapchat feed viewports or chat screens (only search bar applies there)
        if (pkg.contains("instagram") || pkg.contains("twitter") || pkg.contains("facebook") || pkg.contains("snapchat")) {
            return false
        }
        if (BLOCKER_NOTICE_PHRASES.any { lower.contains(it) }) return true

        val isPinterest = pkg.contains("pinterest")
        val requiredMatches = if (isPinterest) 1 else 2

        val matched = linkedSetOf<String>()
        for (kw in rules.phrases) {
            if (kw.length >= 3 && containsKeywordWithBoundary(lower, kw)) {
                matched.add(kw)
                if (matched.size >= requiredMatches) return true
            }
        }
        if (rules.builtInKeywordsEnabled) {
            for (kw in BUILT_IN_KEYWORDS) {
                if (containsKeywordWithBoundary(lower, kw)) {
                    matched.add(kw)
                    if (matched.size >= requiredMatches) return true
                }
            }
        }
        return false
    }

    fun containsKeywordWithBoundary(text: String, keyword: String): Boolean {
        if (text.isEmpty() || keyword.length < 2) return false
        val lowerText = text.lowercase(Locale.ROOT)
        val lowerKw = keyword.lowercase(Locale.ROOT)
        if (checkBoundaryMatch(lowerText, lowerKw)) return true
        if (lowerText.contains('-') || lowerText.contains('_') || lowerKw.contains('-') || lowerKw.contains('_')) {
            val normText = lowerText.replace('-', ' ').replace('_', ' ')
            val normKw = lowerKw.replace('-', ' ').replace('_', ' ')
            if (checkBoundaryMatch(normText, normKw)) return true
        }
        return false
    }

    private fun checkBoundaryMatch(text: String, keyword: String): Boolean {
        var idx = text.indexOf(keyword)
        while (idx != -1) {
            val leftOk = (idx == 0) || !Character.isLetterOrDigit(text[idx - 1])
            val end = idx + keyword.length
            val rightOk = (end >= text.length) || !Character.isLetterOrDigit(text[end])
            if (leftOk && rightOk) return true
            idx = text.indexOf(keyword, idx + 1)
        }
        return false
    }
}

data class VisitCheckpoint(val remaining: Long, val extended: Boolean, val lastSeen: Long)

/**
 * An everyday visit survives app switches and restarts. Only confirmed feed
 * time consumes it. Fifteen consecutive minutes away start a new visit.
 */
class EverydayVisit(private var saved: VisitCheckpoint? = null) {
    companion object {
        const val RESET_AFTER = 15 * 60_000L
    }

    private fun engine() = FeedBudgetEngine(
        sessionUuid = "everyday",
        initialAllowanceMs = saved?.remaining ?: FeedBudgetEngine.DEFAULT_ALLOWANCE_MS,
        initialExtensionUsed = saved?.extended ?: false
    )

    private var budget = engine()
    private var inside = false

    fun observe(classification: SurfaceClassification, pkg: String, elapsed: Long, now: Long): FeedAllowanceSnapshot {
        if (!inside && classification is SurfaceClassification.FeedActive) {
            val last = saved?.lastSeen
            if (last != null && now - last >= RESET_AFTER) {
                saved = null
                budget = engine()
            }
        }
        val wasInside = inside
        inside = classification is SurfaceClassification.FeedActive
        val snapshot = budget.onObservation(classification, pkg, elapsed)
        if (inside || wasInside) save(snapshot, now)
        return snapshot
    }

    fun extend(elapsed: Long, now: Long) {
        if (inside && budget.snapshot().shouldShowCover) {
            budget.grantSingleExtension(elapsed)
            save(budget.snapshot(), now)
        }
    }

    fun checkpoint() = saved

    private fun save(snapshot: FeedAllowanceSnapshot, now: Long) {
        saved = VisitCheckpoint(snapshot.remainingAllowanceMs, snapshot.extensionUsed, now)
    }
}
