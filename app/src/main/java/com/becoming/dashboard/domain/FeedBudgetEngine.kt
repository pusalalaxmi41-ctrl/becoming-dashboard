package com.becoming.dashboard.domain

enum class FeedUiState {
    OUTSIDE_FEED,
    COUNTING,
    COVERED,
    EXTENDED
}

sealed class ExtensionGrantResult {
    data class Granted(val remainingAllowanceMs: Long) : ExtensionGrantResult()
    data object AlreadyUsedInSession : ExtensionGrantResult()
    data object NoActiveSession : ExtensionGrantResult()
}

data class FeedAllowanceSnapshot(
    val sessionUuid: String,
    val uiState: FeedUiState,
    val activeFeedLabel: String?,
    val activeSurfaceSignature: String?,
    val remainingAllowanceMs: Long,
    val extensionUsed: Boolean,
    val suppressedSignatures: Set<String>,
    val lastClassifierReason: ClassifierReason = ClassifierReason.AMBIGUOUS_FAIL_OPEN,
    val shadowModeOnly: Boolean = false
) {
    val shouldShowPill: Boolean
        get() = !shadowModeOnly && (uiState == FeedUiState.COUNTING || uiState == FeedUiState.EXTENDED)

    val shouldShowCover: Boolean
        get() = !shadowModeOnly && uiState == FeedUiState.COVERED
}

/**
 * Mode-scoped 2-minute cumulative foreground feed allowance engine.
 * - Deducts monotonic time ONLY while a supported feed is confirmed foreground.
 * - Repeated accessibility events are observations, NEVER extra seconds deducted.
 * - Switching between Reels and Shorts shares the same session budget without refilling.
 * - Offers at most one transactional 2-minute extension per Study/Bedtime session.
 */
class FeedBudgetEngine(
    val sessionUuid: String,
    initialAllowanceMs: Long = DEFAULT_ALLOWANCE_MS,
    initialExtensionUsed: Boolean = false,
    var shadowModeOnly: Boolean = false
) {
    companion object {
        const val DEFAULT_ALLOWANCE_MS: Long = 120_000L
        const val SINGLE_EXTENSION_MS: Long = 120_000L
    }

    private var uiState: FeedUiState = FeedUiState.OUTSIDE_FEED
    private var remainingMs: Long = initialAllowanceMs.coerceAtLeast(0L)
    private var extensionUsed: Boolean = initialExtensionUsed
    private var activeFeedLabel: String? = null
    private var activeSignature: String? = null
    private var activeAppPackage: String? = null
    private var lastAccountingElapsedMs: Long? = null
    private var lastReason: ClassifierReason = ClassifierReason.AMBIGUOUS_FAIL_OPEN
    private val suppressedSignatures = linkedSetOf<String>()

    fun onObservation(
        classification: SurfaceClassification,
        observedPackage: String?,
        elapsedRealtimeMs: Long
    ): FeedAllowanceSnapshot {
        // Deduct monotonic time elapsed while feed was already foreground before applying new transition
        advanceAccountingTo(elapsedRealtimeMs)
        lastReason = classification.reason

        val normalizedPkg = observedPackage?.lowercase()?.trim()
        if (activeAppPackage != null && normalizedPkg != null && normalizedPkg != activeAppPackage && normalizedPkg != "com.becoming.dashboard") {
            // Leaving the app clears temporary surface suppressions ("until exit")
            suppressedSignatures.removeAll { it.startsWith("${activeAppPackage}|") }
        }

        when (classification) {
            is SurfaceClassification.FeedActive -> {
                activeAppPackage = normalizedPkg
                activeFeedLabel = classification.feedLabel
                activeSignature = classification.surfaceSignature

                if (remainingMs <= 0L) {
                    uiState = FeedUiState.COVERED
                    lastAccountingElapsedMs = null
                } else {
                    uiState = if (extensionUsed) FeedUiState.EXTENDED else FeedUiState.COUNTING
                    lastAccountingElapsedMs = elapsedRealtimeMs
                }
            }
            is SurfaceClassification.NotFeed -> {
                if (normalizedPkg != "com.becoming.dashboard") {
                    uiState = FeedUiState.OUTSIDE_FEED
                    activeFeedLabel = null
                    activeSignature = null
                    lastAccountingElapsedMs = null
                    if (normalizedPkg != null) {
                        activeAppPackage = normalizedPkg
                    }
                }
            }
        }
        return snapshot()
    }

    fun onMonotonicTick(elapsedRealtimeMs: Long): FeedAllowanceSnapshot {
        advanceAccountingTo(elapsedRealtimeMs)
        return snapshot()
    }

    fun onPermissionRevokedOrScreenOff(elapsedRealtimeMs: Long): FeedAllowanceSnapshot {
        advanceAccountingTo(elapsedRealtimeMs)
        uiState = FeedUiState.OUTSIDE_FEED
        activeFeedLabel = null
        activeSignature = null
        lastAccountingElapsedMs = null
        lastReason = ClassifierReason.SYSTEM_DIALOG_OR_PERMISSION
        return snapshot()
    }

    fun grantSingleExtension(elapsedRealtimeMs: Long): ExtensionGrantResult {
        advanceAccountingTo(elapsedRealtimeMs)
        if (extensionUsed) {
            return ExtensionGrantResult.AlreadyUsedInSession
        }
        extensionUsed = true
        remainingMs += SINGLE_EXTENSION_MS
        if (activeSignature != null) {
            uiState = FeedUiState.EXTENDED
            lastAccountingElapsedMs = elapsedRealtimeMs
        } else {
            uiState = FeedUiState.OUTSIDE_FEED
            lastAccountingElapsedMs = null
        }
        return ExtensionGrantResult.Granted(remainingMs)
    }

    fun dismissIncorrectMatch(elapsedRealtimeMs: Long): FeedAllowanceSnapshot {
        advanceAccountingTo(elapsedRealtimeMs)
        activeSignature?.let { suppressedSignatures.add(it) }
        uiState = FeedUiState.OUTSIDE_FEED
        activeFeedLabel = null
        activeSignature = null
        lastAccountingElapsedMs = null
        lastReason = ClassifierReason.SUPPRESSED_INCORRECT_MATCH
        return snapshot()
    }

    fun suppressedSet(): Set<String> = suppressedSignatures.toSet()

    fun snapshot(): FeedAllowanceSnapshot = FeedAllowanceSnapshot(
        sessionUuid = sessionUuid,
        uiState = uiState,
        activeFeedLabel = activeFeedLabel,
        activeSurfaceSignature = activeSignature,
        remainingAllowanceMs = remainingMs,
        extensionUsed = extensionUsed,
        suppressedSignatures = suppressedSignatures.toSet(),
        lastClassifierReason = lastReason,
        shadowModeOnly = shadowModeOnly
    )

    private fun advanceAccountingTo(elapsedRealtimeMs: Long) {
        val prev = lastAccountingElapsedMs ?: return
        if (uiState != FeedUiState.COUNTING && uiState != FeedUiState.EXTENDED) {
            lastAccountingElapsedMs = null
            return
        }
        if (elapsedRealtimeMs > prev) {
            val delta = elapsedRealtimeMs - prev
            remainingMs = (remainingMs - delta).coerceAtLeast(0L)
            lastAccountingElapsedMs = elapsedRealtimeMs
            if (remainingMs <= 0L) {
                uiState = FeedUiState.COVERED
                lastAccountingElapsedMs = null
            }
        } else {
            // Monotonic discontinuity (e.g. reboot) -> stop deducting safely
            lastAccountingElapsedMs = elapsedRealtimeMs
        }
    }
}
