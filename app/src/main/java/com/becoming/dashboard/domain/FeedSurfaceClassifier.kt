package com.becoming.dashboard.domain

enum class SupportedFeed(val displayName: String, val packageName: String) {
    INSTAGRAM_REELS("Instagram Reels", "com.instagram.android"),
    YOUTUBE_SHORTS("YouTube Shorts", "com.google.android.youtube")
}

enum class ClassifierReason {
    DEVICE_LOCKED,
    ONGOING_CALL,
    SYSTEM_DIALOG_OR_PERMISSION,
    MULTI_WINDOW_UNVERIFIED,
    SUPPRESSED_INCORRECT_MATCH,
    PACKAGE_NOT_SELECTED,
    INSTAGRAM_DM_OR_INBOX_SAFE,
    INSTAGRAM_SEARCH_OR_STORY_SAFE,
    INSTAGRAM_REELS_VERIFIED,
    YOUTUBE_SEARCH_OR_LONGFORM_SAFE,
    YOUTUBE_SHORTS_VERIFIED,
    EXPLICIT_APP_WIDE_RULE,
    AMBIGUOUS_FAIL_OPEN
}

/**
 * Scrubbed structural observation emitted by the Accessibility adapter.
 * NEVER contains private message text, typed inputs, search queries, or notification text.
 */
data class WindowStructureObservation(
    val packageName: String,
    val windowClassName: String? = null,
    val viewIdTokens: Set<String> = emptySet(),
    val selectedTabLabels: Set<String> = emptySet(),
    val isDeviceLocked: Boolean = false,
    val isInCall: Boolean = false,
    val isSystemDialog: Boolean = false,
    val isSplitScreen: Boolean = false
) {
    fun surfaceSignature(): String {
        val sortedIds = viewIdTokens.sorted().take(6).joinToString(",")
        return "${packageName.lowercase()}|${windowClassName.orEmpty().lowercase()}|$sortedIds"
    }
}

sealed class SurfaceClassification {
    abstract val reason: ClassifierReason

    data class FeedActive(
        val feed: SupportedFeed?,
        val feedLabel: String,
        val surfaceSignature: String,
        override val reason: ClassifierReason
    ) : SurfaceClassification()

    data class NotFeed(
        override val reason: ClassifierReason
    ) : SurfaceClassification()
}

/**
 * Deterministic, fail-open classifier for Instagram Reels and YouTube Shorts.
 * Keeps DMs, search, normal video lessons, calls, and ambiguous views accessible.
 */
class FeedSurfaceClassifier(
    var enabledFeeds: Set<SupportedFeed> = setOf(
        SupportedFeed.INSTAGRAM_REELS,
        SupportedFeed.YOUTUBE_SHORTS
    ),
    var explicitAppWidePackages: Map<String, String> = emptyMap()
) {
    fun classify(
        obs: WindowStructureObservation,
        suppressedSignatures: Set<String> = emptySet()
    ): SurfaceClassification {
        if (obs.isDeviceLocked) return SurfaceClassification.NotFeed(ClassifierReason.DEVICE_LOCKED)
        if (obs.isInCall) return SurfaceClassification.NotFeed(ClassifierReason.ONGOING_CALL)
        if (obs.isSystemDialog) return SurfaceClassification.NotFeed(ClassifierReason.SYSTEM_DIALOG_OR_PERMISSION)
        if (obs.isSplitScreen) return SurfaceClassification.NotFeed(ClassifierReason.MULTI_WINDOW_UNVERIFIED)

        val pkg = obs.packageName.lowercase().trim()
        if (pkg.isEmpty() ||
            pkg == "com.becoming.dashboard" ||
            pkg.contains("systemui") ||
            pkg.contains("dialer") ||
            pkg.contains("incallui") ||
            pkg.contains("telecom") ||
            pkg.contains("permissioncontroller") ||
            pkg.contains("packageinstaller") ||
            pkg.contains("settings")
        ) {
            return SurfaceClassification.NotFeed(ClassifierReason.SYSTEM_DIALOG_OR_PERMISSION)
        }

        val signature = obs.surfaceSignature()
        if (suppressedSignatures.contains(signature)) {
            return SurfaceClassification.NotFeed(ClassifierReason.SUPPRESSED_INCORRECT_MATCH)
        }

        val normalizedIds = obs.viewIdTokens.map { it.lowercase() }
        val normalizedTabs = obs.selectedTabLabels.map { it.lowercase() }
        val cls = obs.windowClassName.orEmpty().lowercase()

        // 1. Instagram Reels check (strictly excludes DMs, Search, Stories, Camera)
        if (pkg == SupportedFeed.INSTAGRAM_REELS.packageName) {
            if (!enabledFeeds.contains(SupportedFeed.INSTAGRAM_REELS)) {
                return checkExplicitAppWideOrFailOpen(pkg, signature)
            }
            val isDmOrInbox = normalizedIds.any {
                it.contains("direct_thread") ||
                    it.contains("direct_inbox") ||
                    it.contains("row_thread") ||
                    it.contains("message_composer") ||
                    it.contains("thread_fragment")
            } || cls.contains("direct")
            if (isDmOrInbox) {
                return SurfaceClassification.NotFeed(ClassifierReason.INSTAGRAM_DM_OR_INBOX_SAFE)
            }

            val isSearchOrStoryOrProfile = normalizedIds.any {
                it.contains("search_edit_text") ||
                    it.contains("action_bar_search") ||
                    it.contains("reel_viewer_subtitle") || // Stories viewer
                    it.contains("story_player") ||
                    it.contains("profile_header")
            }
            if (isSearchOrStoryOrProfile) {
                return SurfaceClassification.NotFeed(ClassifierReason.INSTAGRAM_SEARCH_OR_STORY_SAFE)
            }

            val hasVerifiedReelsCue = normalizedIds.any {
                it.contains("clips_viewer") ||
                    it.contains("clips_video_container") ||
                    it.contains("reel_clips") ||
                    it.endsWith(":id/clips_tab")
            } || normalizedTabs.any { it == "reels" }

            return if (hasVerifiedReelsCue) {
                SurfaceClassification.FeedActive(
                    feed = SupportedFeed.INSTAGRAM_REELS,
                    feedLabel = SupportedFeed.INSTAGRAM_REELS.displayName,
                    surfaceSignature = signature,
                    reason = ClassifierReason.INSTAGRAM_REELS_VERIFIED
                )
            } else {
                checkExplicitAppWideOrFailOpen(pkg, signature)
            }
        }

        // 2. YouTube Shorts check (strictly excludes Search, normal long-form watch lessons, Home/Library)
        if (pkg == SupportedFeed.YOUTUBE_SHORTS.packageName) {
            if (!enabledFeeds.contains(SupportedFeed.YOUTUBE_SHORTS)) {
                return checkExplicitAppWideOrFailOpen(pkg, signature)
            }
            val isSearchOrLongFormLesson = normalizedIds.any {
                it.contains("search_edit_text") ||
                    it.contains("search_type_icon") ||
                    it.contains("watch_while_time_bar") ||
                    it.contains("player_control_play_pause_replay_button") ||
                    it.contains("watch_next_feed")
            } && normalizedIds.none { it.contains("reel_player") || it.contains("shorts") }

            if (isSearchOrLongFormLesson) {
                return SurfaceClassification.NotFeed(ClassifierReason.YOUTUBE_SEARCH_OR_LONGFORM_SAFE)
            }

            val hasVerifiedShortsCue = normalizedIds.any {
                it.contains("reel_player_page_container") ||
                    it.contains("reel_recycler") ||
                    it.contains("shorts_player") ||
                    it.contains("reel_watch_fragment") ||
                    it.contains("reel_progress_bar")
            } || normalizedTabs.any { it == "shorts" }

            return if (hasVerifiedShortsCue) {
                SurfaceClassification.FeedActive(
                    feed = SupportedFeed.YOUTUBE_SHORTS,
                    feedLabel = SupportedFeed.YOUTUBE_SHORTS.displayName,
                    surfaceSignature = signature,
                    reason = ClassifierReason.YOUTUBE_SHORTS_VERIFIED
                )
            } else {
                checkExplicitAppWideOrFailOpen(pkg, signature)
            }
        }

        return checkExplicitAppWideOrFailOpen(pkg, signature)
    }

    private fun checkExplicitAppWideOrFailOpen(
        pkg: String,
        signature: String
    ): SurfaceClassification {
        val appWideLabel = explicitAppWidePackages[pkg]
        return if (appWideLabel != null) {
            SurfaceClassification.FeedActive(
                feed = null,
                feedLabel = "$appWideLabel (App-wide rule)",
                surfaceSignature = signature,
                reason = ClassifierReason.EXPLICIT_APP_WIDE_RULE
            )
        } else {
            SurfaceClassification.NotFeed(ClassifierReason.AMBIGUOUS_FAIL_OPEN)
        }
    }
}
