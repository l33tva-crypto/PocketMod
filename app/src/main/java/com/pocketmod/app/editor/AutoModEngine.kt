package com.pocketmod.app.editor

import android.content.Context
import androidx.compose.runtime.Immutable
import java.util.Locale
import kotlin.math.roundToLong

enum class AutoModBucket(val label: String, val badgeHex: Long) {
    COINS_CURRENCY("Coins & Currency", 0xFFB45309),
    LEVEL_STAGE("Level & Stage", 0xFF1D4ED8),
    XP_EXPERIENCE("XP & Experience", 0xFF6D28D9),
    ITEMS_BOOSTERS("Items & Boosters", 0xFF0F766E),
    NO_ADS_VIP("No-Ads & VIP", 0xFFBE185D)
}

enum class AutoModPreset(
    val label: String,
    val description: String,
    val coins: String,
    val level: String,
    val xp: String,
    val items: String
) {
    BALANCED(
        label = "Balanced Boost",
        description = "999,999 Coins • Level 50 • 50,000 XP — safe across almost all games without overflowing 32-bit ints or stage tables.",
        coins = "999999",
        level = "50",
        xp = "50000",
        items = "999"
    ),
    MAX_OUT(
        label = "Max Out",
        description = "99,999,999 Coins • Level 100 • 999,999 XP — high-cap boost for late-game upgrades.",
        coins = "99999999",
        level = "100",
        xp = "999999",
        items = "9999"
    ),
    STARTER(
        label = "Starter Boost",
        description = "25,000 Coins • Level 15 • 5,000 XP — gentle jump that avoids triggering anti-cheat cap checks.",
        coins = "25000",
        level = "15",
        xp = "5000",
        items = "99"
    )
}

@Immutable
data class AutoModOptions(
    val includeCoins: Boolean = true,
    val coinsTarget: String = AutoModPreset.BALANCED.coins,
    val includeLevel: Boolean = true,
    val levelTarget: String = AutoModPreset.BALANCED.level,
    val includeXp: Boolean = true,
    val xpTarget: String = AutoModPreset.BALANCED.xp,
    val syncMaxAndCompanions: Boolean = true,
    val includeLifetimeCounters: Boolean = false,
    val includeItems: Boolean = false,
    val itemsTarget: String = AutoModPreset.BALANCED.items,
    val includeNoAdsVip: Boolean = false
) {
    fun applyPreset(preset: AutoModPreset): AutoModOptions = copy(
        includeCoins = true,
        coinsTarget = preset.coins,
        includeLevel = true,
        levelTarget = preset.level,
        includeXp = true,
        xpTarget = preset.xp,
        itemsTarget = preset.items
    )
}

object AutoModStore {
    private const val PREF = "pocketmod_automod_prefs"
    private const val K_INC_COINS = "inc_coins"
    private const val K_VAL_COINS = "val_coins"
    private const val K_INC_LEVEL = "inc_level"
    private const val K_VAL_LEVEL = "val_level"
    private const val K_INC_XP = "inc_xp"
    private const val K_VAL_XP = "val_xp"
    private const val K_SYNC_MAX = "sync_max_companions"
    private const val K_LIFETIME = "inc_lifetime"
    private const val K_INC_ITEMS = "inc_items"
    private const val K_VAL_ITEMS = "val_items"
    private const val K_NO_ADS = "inc_noads"

    fun load(context: Context): AutoModOptions {
        val sp = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        return AutoModOptions(
            includeCoins = sp.getBoolean(K_INC_COINS, true),
            coinsTarget = sp.getString(K_VAL_COINS, AutoModPreset.BALANCED.coins).orEmpty().ifBlank { AutoModPreset.BALANCED.coins },
            includeLevel = sp.getBoolean(K_INC_LEVEL, true),
            levelTarget = sp.getString(K_VAL_LEVEL, AutoModPreset.BALANCED.level).orEmpty().ifBlank { AutoModPreset.BALANCED.level },
            includeXp = sp.getBoolean(K_INC_XP, true),
            xpTarget = sp.getString(K_VAL_XP, AutoModPreset.BALANCED.xp).orEmpty().ifBlank { AutoModPreset.BALANCED.xp },
            syncMaxAndCompanions = sp.getBoolean(K_SYNC_MAX, true),
            includeLifetimeCounters = sp.getBoolean(K_LIFETIME, false),
            includeItems = sp.getBoolean(K_INC_ITEMS, false),
            itemsTarget = sp.getString(K_VAL_ITEMS, AutoModPreset.BALANCED.items).orEmpty().ifBlank { AutoModPreset.BALANCED.items },
            includeNoAdsVip = sp.getBoolean(K_NO_ADS, false)
        )
    }

    fun save(context: Context, opts: AutoModOptions) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putBoolean(K_INC_COINS, opts.includeCoins)
            .putString(K_VAL_COINS, opts.coinsTarget.trim())
            .putBoolean(K_INC_LEVEL, opts.includeLevel)
            .putString(K_VAL_LEVEL, opts.levelTarget.trim())
            .putBoolean(K_INC_XP, opts.includeXp)
            .putString(K_VAL_XP, opts.xpTarget.trim())
            .putBoolean(K_SYNC_MAX, opts.syncMaxAndCompanions)
            .putBoolean(K_LIFETIME, opts.includeLifetimeCounters)
            .putBoolean(K_INC_ITEMS, opts.includeItems)
            .putString(K_VAL_ITEMS, opts.itemsTarget.trim())
            .putBoolean(K_NO_ADS, opts.includeNoAdsVip)
            .apply()
    }
}

@Immutable
data class AutoModCandidate(
    val id: String,
    val entry: SaveEntry,
    val displayKey: String,
    val bucket: AutoModBucket,
    val currentValue: String,
    val proposedValue: String,
    val reason: String,
    val isCompanion: Boolean = false
)

@Immutable
data class SkippedKeyNote(
    val displayKey: String,
    val reason: String
)

@Immutable
data class AutoModPlan(
    val candidates: List<AutoModCandidate>,
    val skippedNotes: List<SkippedKeyNote>,
    val coinsCount: Int,
    val levelCount: Int,
    val xpCount: Int,
    val itemsCount: Int,
    val noAdsCount: Int
) {
    val totalCount: Int get() = candidates.size
}

object AutoModEngine {

    private val coinKeyTokens = setOf(
        "coin", "coins", "gold", "gem", "gems", "diamond", "diamonds", "crystal", "crystals",
        "cash", "money", "dollar", "dollars", "buck", "bucks", "credit", "credits", "currency",
        "silver", "ruby", "rubies", "emerald", "emeralds", "pearl", "pearls", "star", "stars",
        "ticket", "tickets", "chip", "chips", "medal", "medals", "trophy", "trophies",
        "crown", "crowns", "shard", "shards", "essence", "soul", "souls", "rune", "runes",
        "voucher", "vouchers", "wallet", "balance", "bank", "orb", "orbs", "jewel", "jewels"
    )

    private val levelKeyTokens = setOf(
        "level", "levels", "lvl", "stage", "stages", "chapter", "world", "zone", "floor",
        "wave", "tier", "rank", "mission", "quest", "act", "episode", "arena", "league", "dungeon"
    )

    private val xpKeyTokens = setOf(
        "xp", "exp", "experience"
    )

    private val xpFalsePositiveTokens = setOf(
        "expire", "expires", "expiry", "expired", "export", "expand", "expected", "experiment", "exponent"
    )

    private val levelFalsePositiveTokens = setOf(
        "volume", "vol", "sound", "sfx", "music", "bgm", "audio", "brightness", "battery",
        "quality", "graphics", "gfx", "zoom", "camera", "fov", "fps", "log", "api", "sdk",
        "os", "build", "schema", "version", "tutorial", "sensitivity", "haptic"
    )

    private val loopPrestigeTokens = setOf(
        "loop", "cycle", "prestige", "rebirth", "ascension"
    )

    private val maxOrUnlockedTokens = setOf(
        "max", "highest", "reached", "unlocked", "best", "top", "furthest"
    )

    private val costOrMultiplierTokens = setOf(
        "cost", "price", "fee", "rate", "multiplier", "mult", "bonus", "ratio",
        "percent", "pct", "required", "req", "needed", "threshold", "next", "per", "reward"
    )

    private val lifetimeTokens = setOf(
        "spent", "spend", "used", "total", "lifetime", "earned", "collected", "gained", "lost", "cumulative"
    )

    private val itemBoosterTokens = setOf(
        "hint", "hints", "bomb", "bombs", "booster", "boosters", "powerup", "powerups",
        "potion", "potions", "elixir", "scroll", "scrolls", "key", "keys", "hammer",
        "shuffle", "undo", "magnet", "shield", "heart", "hearts", "life", "lives", "item", "items"
    )

    private val equippedIdTokens = setOf(
        "equip", "equipped", "selected", "active", "id", "name", "skin", "slot", "index"
    )

    private val noAdsPositiveTokens = setOf(
        "noads", "removeads", "adfree", "adsdisabled", "vip", "premium", "pro", "godmode"
    )

    private val noAdsInvertedTokens = setOf(
        "adsenabled", "showads", "ads"
    )

    /**
     * Scans all explained entries for the selected game and builds a safe, categorized Auto-Mod plan.
     */
    fun buildPlan(
        entries: List<SaveEntry>,
        explanationsByKey: Map<String, ValueExplanation>,
        options: AutoModOptions
    ): AutoModPlan {
        val candidates = mutableListOf<AutoModCandidate>()
        val skipped = mutableListOf<SkippedKeyNote>()
        val seenIds = HashSet<String>()

        // Identify parent XML keys that were already unpacked into `Parent :: child` entries
        val expandedParents = entries
            .filter { it.keyPath.contains(SaveValueEngine.EMBEDDED_JSON_SEP) }
            .mapTo(HashSet()) { it.keyPath.substringBefore(SaveValueEngine.EMBEDDED_JSON_SEP) }

        val coinsNum = parseTargetDouble(options.coinsTarget)
        val levelNum = parseTargetDouble(options.levelTarget)
        val xpNum = parseTargetDouble(options.xpTarget)
        val itemsNum = parseTargetDouble(options.itemsTarget)

        for (entry in entries) {
            val id = "${entry.relativePath}\u0000${entry.keyPath}"
            // Skip raw parent JSON blobs when unpacked :: child keys exist
            if (!entry.keyPath.contains(SaveValueEngine.EMBEDDED_JSON_SEP) && entry.keyPath in expandedParents) {
                continue
            }

            val exp = explanationsByKey[id] ?: SaveValueExplainer.explain(entry)
            if (!exp.category.isGameplay || exp.risk == RiskLevel.HIGH) {
                continue
            }

            val displayKey = exp.displayKey
            val tokens = tokenizeKey(displayKey)
            val tokenSet = tokens.toSet()
            val compact = tokens.joinToString("")

            // 1. Check No-Ads / VIP flags (boolean or 0/1 numeric)
            if (options.includeNoAdsVip) {
                val isPositiveAdFlag = tokenSet.any { it in noAdsPositiveTokens } ||
                    compact.contains("noads") || compact.contains("removeads") || compact.contains("adfree")
                val isInvertedAdFlag = !isPositiveAdFlag &&
                    (tokenSet.any { it in noAdsInvertedTokens } || compact.contains("showads") || compact.contains("adsenabled"))

                if (isPositiveAdFlag || isInvertedAdFlag) {
                    val isBool = entry.valueType.equals("boolean", ignoreCase = true)
                    val curNum = entry.value.trim().toLongOrNull()
                    if (isBool || curNum == 0L || curNum == 1L) {
                        val targetVal = if (isInvertedAdFlag) {
                            if (isBool) "false" else "0"
                        } else {
                            if (isBool) "true" else "1"
                        }
                        if (entry.value.trim() != targetVal && seenIds.add(id)) {
                            candidates += AutoModCandidate(
                                id = id,
                                entry = entry,
                                displayKey = displayKey,
                                bucket = AutoModBucket.NO_ADS_VIP,
                                currentValue = entry.value,
                                proposedValue = targetVal,
                                reason = if (isInvertedAdFlag) {
                                    "Inverted ad-display flag — setting to `$targetVal` turns local ads off."
                                } else {
                                    "Ad-free / VIP unlock flag — setting to `$targetVal` activates entitlement."
                                }
                            )
                        }
                        continue
                    }
                }
            }

            // Remaining buckets operate on numeric values (int, long, float, or numeric string)
            val curValTrim = entry.value.trim()
            val curDouble = curValTrim.toDoubleOrNull() ?: continue
            if (!curDouble.isFinite()) continue
            if (entry.valueType.equals("boolean", ignoreCase = true)) continue

            // Protect timestamps (epoch seconds/millis) and playtime counters
            if (exp.isTimestamp || exp.isPlaytime) {
                continue
            }

            // 2. XP & Experience bucket (check BEFORE Level so `level_xp` goes to XP, not Level!)
            val hasXpToken = tokenSet.any { it in xpKeyTokens } && tokenSet.none { it in xpFalsePositiveTokens }
            if (hasXpToken) {
                if (tokenSet.any { it in costOrMultiplierTokens }) {
                    skipped += SkippedKeyNote(displayKey, "Protected XP requirement/multiplier threshold (raising it would make leveling harder).")
                    continue
                }
                if (tokenSet.any { it in lifetimeTokens } && !options.includeLifetimeCounters) {
                    skipped += SkippedKeyNote(displayKey, "Lifetime XP counter (enable 'Include Lifetime / Total Earned Counters' to modify).")
                    continue
                }
                if (options.includeXp && xpNum != null) {
                    val formatted = formatNumberForEntry(xpNum, entry.valueType)
                    if (formatted != null && curValTrim != formatted && seenIds.add(id)) {
                        candidates += AutoModCandidate(
                            id = id,
                            entry = entry,
                            displayKey = displayKey,
                            bucket = AutoModBucket.XP_EXPERIENCE,
                            currentValue = entry.value,
                            proposedValue = formatted,
                            reason = "Experience points key — boosts current XP progress toward your next rank/level."
                        )
                    }
                }
                continue
            }

            // 3. Coins & Currency bucket
            val hasCoinToken = exp.category == ValueCategory.CURRENCY || tokenSet.any { it in coinKeyTokens }
            if (hasCoinToken) {
                if (tokenSet.any { it in costOrMultiplierTokens }) {
                    skipped += SkippedKeyNote(displayKey, "Protected price/cost or multiplier key (so upgrades don't become expensive).")
                    continue
                }
                if (exp.seriesCount >= 2 && tokenSet.any { it in setOf("star", "stars", "medal", "medals", "trophy", "trophies") }) {
                    skipped += SkippedKeyNote(displayKey, "Per-stage star/medal counter (part of ${exp.seriesCount}-key stage series).")
                    continue
                }
                if (tokenSet.any { it in lifetimeTokens } && !options.includeLifetimeCounters) {
                    skipped += SkippedKeyNote(displayKey, "Lifetime earned/spent counter (enable 'Include Lifetime / Total Earned Counters' to include).")
                    continue
                }
                if (options.includeCoins && coinsNum != null) {
                    val formatted = formatNumberForEntry(coinsNum, entry.valueType)
                    if (formatted != null && curValTrim != formatted && seenIds.add(id)) {
                        candidates += AutoModCandidate(
                            id = id,
                            entry = entry,
                            displayKey = displayKey,
                            bucket = AutoModBucket.COINS_CURRENCY,
                            currentValue = entry.value,
                            proposedValue = formatted,
                            reason = "Spendable currency balance — sets wallet balance directly so you can buy upgrades and items."
                        )
                    }
                }
                continue
            }

            // 4. Level & Stage bucket
            val hasLevelToken = (exp.category == ValueCategory.PROGRESSION || tokenSet.any { it in levelKeyTokens }) &&
                tokenSet.none { it in levelFalsePositiveTokens }
            if (hasLevelToken) {
                if (tokenSet.any { it in loopPrestigeTokens }) {
                    skipped += SkippedKeyNote(displayKey, "Loop/prestige cycle counter (kept unchanged so stage rotation stays normal).")
                    continue
                }
                if (exp.seriesCount >= 2) {
                    skipped += SkippedKeyNote(displayKey, "Per-level history array (${exp.seriesCount} keys) — only active/unlocked level pointers are modified.")
                    continue
                }
                if (tokenSet.any { it in costOrMultiplierTokens }) {
                    skipped += SkippedKeyNote(displayKey, "Protected level requirement/cost key.")
                    continue
                }
                val isMaxOrUnlocked = tokenSet.any { it in maxOrUnlockedTokens }
                if (isMaxOrUnlocked && !options.syncMaxAndCompanions) {
                    skipped += SkippedKeyNote(displayKey, "Max/unlocked level key (enable 'Sync Max & Companion Keys' to raise alongside active level).")
                    continue
                }
                if (options.includeLevel && levelNum != null) {
                    // Never lower a MaxLevel that is already higher than the target level
                    if (isMaxOrUnlocked && curDouble >= levelNum) {
                        continue
                    }
                    val formatted = formatNumberForEntry(levelNum, entry.valueType)
                    if (formatted != null && curValTrim != formatted && seenIds.add(id)) {
                        candidates += AutoModCandidate(
                            id = id,
                            entry = entry,
                            displayKey = displayKey,
                            bucket = AutoModBucket.LEVEL_STAGE,
                            currentValue = entry.value,
                            proposedValue = formatted,
                            reason = if (isMaxOrUnlocked) {
                                "Highest unlocked level pointer — synced with active level so the game doesn't revert your jump."
                            } else {
                                "Active progression level/stage pointer — sets which level or stage loads next."
                            }
                        )
                    }
                }
                continue
            }

            // 5. Optional Items & Boosters bucket
            if (options.includeItems && itemsNum != null) {
                val hasItemToken = exp.category == ValueCategory.INVENTORY || tokenSet.any { it in itemBoosterTokens }
                if (hasItemToken &&
                    tokenSet.none { it in costOrMultiplierTokens } &&
                    tokenSet.none { it in equippedIdTokens } &&
                    exp.seriesCount < 2
                ) {
                    val formatted = formatNumberForEntry(itemsNum, entry.valueType)
                    if (formatted != null && curValTrim != formatted && seenIds.add(id)) {
                        candidates += AutoModCandidate(
                            id = id,
                            entry = entry,
                            displayKey = displayKey,
                            bucket = AutoModBucket.ITEMS_BOOSTERS,
                            currentValue = entry.value,
                            proposedValue = formatted,
                            reason = "Countable item/booster stack — refills in-game powerups, hints, or keys."
                        )
                    }
                }
            }
        }

        // 6. Auto-sync companion keys (e.g. mirrored string copies or paired max keys) if enabled
        if (options.syncMaxAndCompanions && candidates.isNotEmpty()) {
            val baseSnapshot = candidates.toList()
            for (cand in baseSnapshot) {
                val exp = explanationsByKey[cand.id] ?: SaveValueExplainer.explain(cand.entry)
                val companions = SaveValueExplainer.computeCompanionChanges(
                    primaryEntry = cand.entry,
                    primaryExplanation = exp,
                    rawNewValue = cand.proposedValue,
                    allEntries = entries
                )
                for (comp in companions) {
                    val compId = "${comp.targetEntry.relativePath}\u0000${comp.targetEntry.keyPath}"
                    if (comp.targetEntry.value.trim() != comp.proposedValue.trim() && seenIds.add(compId)) {
                        candidates += AutoModCandidate(
                            id = compId,
                            entry = comp.targetEntry,
                            displayKey = comp.displayKey,
                            bucket = cand.bucket,
                            currentValue = comp.currentValue,
                            proposedValue = comp.proposedValue,
                            reason = "Auto-synced companion key: ${comp.reason}",
                            isCompanion = true
                        )
                    }
                }
            }
        }

        val sortedCandidates = candidates.sortedWith(
            compareBy<AutoModCandidate> { it.bucket.ordinal }
                .thenBy { it.isCompanion }
                .then(Comparator { a, b -> SaveValueExplainer.naturalCompare(a.displayKey, b.displayKey) })
        )

        return AutoModPlan(
            candidates = sortedCandidates,
            skippedNotes = skipped.distinctBy { it.displayKey }.take(20),
            coinsCount = sortedCandidates.count { it.bucket == AutoModBucket.COINS_CURRENCY },
            levelCount = sortedCandidates.count { it.bucket == AutoModBucket.LEVEL_STAGE },
            xpCount = sortedCandidates.count { it.bucket == AutoModBucket.XP_EXPERIENCE },
            itemsCount = sortedCandidates.count { it.bucket == AutoModBucket.ITEMS_BOOSTERS },
            noAdsCount = sortedCandidates.count { it.bucket == AutoModBucket.NO_ADS_VIP }
        )
    }

    private fun parseTargetDouble(raw: String): Double? {
        val clean = raw.trim().replace(",", "")
        if (clean.isEmpty()) return null
        val d = clean.toDoubleOrNull() ?: return null
        return if (d.isFinite() && d >= 0.0) d else null
    }

    private fun formatNumberForEntry(target: Double, valueType: String): String? {
        if (!target.isFinite()) return null
        return when (valueType.lowercase(Locale.US)) {
            "int" -> target.roundToLong().coerceIn(0L, Int.MAX_VALUE.toLong()).toInt().toString()
            "long", "number" -> target.roundToLong().coerceAtLeast(0L).toString()
            "float", "double" -> {
                val whole = target.roundToLong()
                if (kotlin.math.abs(target - whole.toDouble()) < 1e-6) {
                    "$whole.0"
                } else {
                    target.toString()
                }
            }
            "string" -> {
                val whole = target.roundToLong()
                if (kotlin.math.abs(target - whole.toDouble()) < 1e-6) {
                    whole.toString()
                } else {
                    target.toString()
                }
            }
            else -> null
        }
    }

    private val camelLowerUpperRegex = Regex("([a-z])([A-Z])")
    private val camelAcronymRegex = Regex("([A-Z]+)([A-Z][a-z])")
    private val alphaNumRegex = Regex("([a-zA-Z])(\\d)")
    private val numAlphaRegex = Regex("(\\d)([a-zA-Z])")
    private val nonAlnumSplitRegex = Regex("[^a-zA-Z0-9]+")

    private fun tokenizeKey(input: String): List<String> {
        val withSpaces = input
            .replace(camelLowerUpperRegex, "$1 $2")
            .replace(camelAcronymRegex, "$1 $2")
            .replace(alphaNumRegex, "$1 $2")
            .replace(numAlphaRegex, "$1 $2")
        return withSpaces
            .split(nonAlnumSplitRegex)
            .filter { it.isNotEmpty() }
            .map { it.lowercase(Locale.US) }
    }
}
