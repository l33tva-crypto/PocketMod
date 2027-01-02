package com.pocketmod.app.editor

import android.util.Base64
import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

enum class ValueCategory(val label: String, val isGameplay: Boolean, val priority: Int) {
    CURRENCY("Currency", true, 0),
    PROGRESSION("Level / XP", true, 1),
    UNLOCK("Unlock / IAP", true, 2),
    STATS("Stats", true, 3),
    INVENTORY("Items / Gear", true, 4),
    PLAYTIME("Playtime", true, 5),
    ENERGY_TIMER("Energy / Timer", true, 6),
    SCORE("Score / Record", true, 7),
    SETTINGS("Settings", true, 8),
    PROFILE("Save / Profile", true, 9),
    UNKNOWN("General", true, 10),
    SDK_SYSTEM("SDK / System", false, 11)
}

enum class RiskLevel(val label: String) {
    LOW("Safe to try"),
    MEDIUM("Use caution"),
    HIGH("Avoid editing")
}

enum class TimestampUnit { SECONDS, MILLIS }

enum class PlaytimeUnit(val label: String) {
    SECONDS("Seconds"),
    MILLISECONDS("Millis"),
    MINUTES("Minutes"),
    HOURS("Hours"),
    HMS_STRING("HH:MM:SS")
}

@Immutable
data class DurationParts(
    val days: Long,
    val hours: Long,
    val minutes: Long,
    val seconds: Long
)

@Immutable
data class SeriesInfo(
    val pattern: String,
    val prefix: String,
    val suffix: String,
    val index: Long,
    val indexText: String
)

@Immutable
data class ValueExplanation(
    val displayKey: String,
    val readableName: String,
    val category: ValueCategory,
    val risk: RiskLevel,
    val shortSummary: String,
    val whatItDoes: String,
    val howToGetValue: String,
    val whatItChanges: String,
    val changeGuidance: String,
    val relatedKeys: List<String> = emptyList(),
    val seriesPattern: String? = null,
    val seriesPrefix: String? = null,
    val seriesSuffix: String? = null,
    val seriesIndex: Long? = null,
    val seriesCount: Int = 0,
    val isTimestamp: Boolean = false,
    val timestampUnit: TimestampUnit? = null,
    val isPlaytime: Boolean = false,
    val playtimeUnit: PlaytimeUnit? = null,
    val isInvertedToggle: Boolean = false,
    val isLowerBetter: Boolean = false
)

@Immutable
data class ChangePreview(
    val isValid: Boolean,
    val hasChanged: Boolean,
    val headline: String,
    val effectDescription: String,
    val warning: String? = null
)

@Immutable
data class BulkParseResult(
    val mutations: List<BatchEntryMutation>,
    val updatedCount: Int,
    val addedCount: Int,
    val unchangedCount: Int,
    val previewLines: List<String>,
    val errors: List<String>
) {
    val isValid: Boolean get() = errors.isEmpty()
    val totalChanges: Int get() = updatedCount + addedCount
}

@Immutable
data class CompanionChange(
    val id: String,
    val targetEntry: SaveEntry,
    val displayKey: String,
    val currentValue: String,
    val proposedValue: String,
    val reason: String,
    val recommendedByDefault: Boolean = true
)

private data class FileScanContext(
    val seriesCounts: Map<String, Int>,
    val activeLevelEntries: List<SaveEntry>,
    val maxLevelEntries: List<SaveEntry>,
    val loopEntries: List<SaveEntry>,
    val currencyBalanceEntries: List<SaveEntry>,
    val energyMaxEntries: List<SaveEntry>,
    val checksumKeys: List<String>,
    val seriesByPrefix: Map<String, List<SaveEntry>>
)

object SaveValueExplainer {

    private val numberFormat: NumberFormat
        get() = NumberFormat.getNumberInstance(Locale.US)

    private val dateFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)

    private val uuidRegex =
        Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    private val hexHashRegex = Regex("^[0-9a-fA-F]{32,128}$")
    private val base64LikeRegex = Regex("^[A-Za-z0-9+/=_-]{40,}$")

    // Series detection regexes
    private val trailingSepNumRegex = Regex("^(.+[_.-])(\\d{1,6})$")
    private val middleSepNumRegex = Regex("^(.+[_.-])(\\d{1,6})([_.-].+)$")
    private val compactIndexedRegex = Regex("^(level|lvl|stage|world|chapter|wave|mission|quest|slot|item|hero|card|skin|pack|chest|arena)(\\d{1,6})$", RegexOption.IGNORE_CASE)

    // XML paste detection regexes (for Bulk Copy/Paste)
    private val xmlAttrTagRegex = Regex("""<(int|long|float|boolean)\s+[^>]*name="([^"]+)"[^>]*value="([^"]*)"[^>]*/?>""")
    private val xmlStringTagRegex = Regex("""<string\s+[^>]*name="([^"]+)"[^>]*>(.*?)</string>""")

    private val sdkPathMarkers = listOf(
        "com.google.android.gms", "google_app_measurement", "admob", "firebase", "crashlytics",
        "com.facebook", "applovin", "ironsource", "unity3d.ads", "unity.services",
        "vungle", "chartboost", "mbridge", "mintegral", "fyber", "pangle", "bytedance",
        "appsflyer", "adjust", "singular", "branch", "amplitude", "mixpanel", "onesignal",
        "flurry", "tenjin", "kochava", "sentry", "bugsnag", "datadog", "iabtcf",
        "androidx.work", "webviewchromium", "play_billing", "fcm", "measurement", "supersonic"
    )

    private val sdkKeyPrefixes = listOf(
        "com.google.", "gms.", "firebase", "fcm_", "ga_", "gtm_", "admob", "applovin",
        "ironsource", "unity.", "unityads", "iabtcf_", "gad_", "af_", "appsflyer",
        "adjust_", "branch_", "fb_", "facebook", "mbridge", "pangle_", "vungle_",
        "onesignal", "amplitude", "mixpanel", "crashlytics", "androidx.", "aw_"
    )

    private val checksumTokens = setOf(
        "hash", "checksum", "crc", "crc32", "hmac", "sig", "signature", "digest",
        "md5", "sha", "sha1", "sha256", "integrity", "anticheat", "tamper", "verify", "salt"
    )

    private val authIdTokens = setOf(
        "uuid", "guid", "deviceid", "installid", "androidid", "gaid", "aaid",
        "advertisingid", "sessionid", "auth", "jwt", "secret", "apikey", "fcm",
        "push", "instanceid", "clientid", "userid", "playerid", "accountid", "uid"
    )

    private val currencyTokens = setOf(
        "coin", "coins", "gold", "gem", "gems", "diamond", "diamonds", "crystal", "crystals",
        "cash", "money", "dollar", "dollars", "buck", "bucks", "credit", "credits", "currency",
        "silver", "ruby", "rubies", "emerald", "emeralds", "pearl", "pearls", "star", "stars",
        "ticket", "tickets", "chip", "chips", "medal", "medals", "trophy", "trophies",
        "crown", "crowns", "shard", "shards", "essence", "soul", "souls", "rune", "runes",
        "voucher", "vouchers", "bank", "wallet", "balance", "dough", "orb", "orbs", "jewel", "jewels"
    )

    private val premiumCurrencyTokens = setOf(
        "gem", "gems", "diamond", "diamonds", "crystal", "crystals", "ruby", "rubies",
        "emerald", "emeralds", "pearl", "pearls", "crown", "crowns", "hard", "premium"
    )

    private val historyModifierTokens = setOf(
        "spent", "spend", "used", "total", "lifetime", "earned", "collected", "gained", "lost", "cumulative"
    )

    private val progressionTokens = setOf(
        "level", "levels", "lvl", "xp", "exp", "experience", "rank", "tier", "stage",
        "wave", "chapter", "world", "zone", "floor", "mission", "quest", "progress",
        "prestige", "rebirth", "ascension", "milestone", "mastery", "act", "episode",
        "arena", "league", "dungeon", "map", "area", "region", "boss", "loop"
    )

    private val unlockTokens = setOf(
        "unlock", "unlocked", "noads", "adfree", "vip", "premium", "pro", "paid",
        "purchased", "bought", "owned", "skin", "skins", "character", "hero", "heroes",
        "pet", "pets", "mount", "dlc", "bundle", "pass", "battlepass", "tutorial",
        "completed", "finished", "cheat", "debug", "godmode", "infinite", "unlimited",
        "iap", "removeads", "adsdisabled", "adsenabled", "showads", "starter"
    )

    private val statsTokens = setOf(
        "hp", "health", "maxhp", "life", "lives", "heart", "hearts", "mana", "mp",
        "shield", "armor", "armour", "atk", "attack", "dmg", "damage", "dps",
        "def", "defense", "defence", "spd", "speed", "crit", "critical", "luck",
        "strength", "dexterity", "intellect", "intelligence", "agility", "vitality",
        "power", "might", "range", "ammo", "clip", "bullet", "bullets", "reload",
        "cooldown", "firerate", "multiplier", "mult", "boost", "bonus", "rate",
        "capacity", "cap", "slots", "skill", "skills", "stat", "stats", "upgrade", "upgrades"
    )

    private val lowerIsBetterTokens = setOf(
        "cooldown", "reload", "delay", "interval", "cost", "price", "wait", "penalty"
    )

    private val inventoryTokens = setOf(
        "item", "items", "inv", "inventory", "bag", "chest", "chests", "crate", "crates",
        "box", "boxes", "key", "keys", "potion", "potions", "elixir", "scroll", "scrolls",
        "bomb", "bombs", "hint", "hints", "booster", "boosters", "powerup", "powerups",
        "card", "cards", "egg", "eggs", "food", "wood", "stone", "iron", "metal", "ore",
        "brick", "oil", "water", "seed", "seeds", "material", "materials", "part", "parts",
        "gear", "equip", "equipped", "loadout", "weapon", "weapons", "ammo", "loot", "pack", "packs"
    )

    private val playtimeDirectTokens = setOf(
        "playtime", "timeplayed", "totalplaytime", "sessiontime", "sessionduration",
        "elapsedtime", "elapsed", "duration", "gametime", "runtime", "activetime",
        "timespent", "totaltime", "ingametime", "playduration", "survivaltime",
        "matchtime", "cleartime", "besttime", "completiontime", "playseconds",
        "playminutes", "playhours", "playedseconds", "playedminutes", "playedhours"
    )

    private val playtimeUnitHintTokens = setOf(
        "sec", "secs", "second", "seconds", "min", "mins", "minute", "minutes",
        "hr", "hrs", "hour", "hours", "ms", "millis", "millisecond", "milliseconds"
    )

    private val hmsRegex = Regex("""^(?:(\d+)d\s+)?(\d{1,4}):(\d{1,2})(?::(\d{1,2}))?(?:\.\d+)?$""", RegexOption.IGNORE_CASE)

    private val energyTimerTokens = setOf(
        "energy", "fuel", "stamina", "bolt", "bolts", "lightning", "refill", "recharge",
        "timer", "time", "timestamp", "daily", "streak", "reward", "offline", "expire",
        "expires", "expiry", "lastlogin", "lastclaim", "lastplayed", "nextfree", "epoch", "date"
    )

    private val scoreTokens = setOf(
        "score", "highscore", "best", "record", "combo", "kill", "kills", "death", "deaths",
        "win", "wins", "loss", "losses", "match", "matches", "run", "runs", "distance",
        "meter", "meters", "point", "points", "pts", "total", "count", "counter", "achievement", "achievements"
    )

    private val settingsTokens = setOf(
        "sound", "sfx", "music", "bgm", "audio", "volume", "vol", "mute", "muted",
        "vibrate", "vibration", "haptic", "haptics", "fps", "quality", "graphics",
        "resolution", "shadow", "shadows", "bloom", "antialias", "sensitivity", "sens",
        "invert", "control", "controls", "joystick", "language", "lang", "locale",
        "theme", "dark", "notification", "notifications", "camera", "fov", "brightness", "gfx"
    )

    private val profileTokens = setOf(
        "name", "username", "playername", "nickname", "nick", "avatar", "icon", "frame",
        "title", "clan", "guild", "team", "version", "schema", "created", "launch",
        "profile", "save", "slot"
    )

    fun explainAll(entries: List<SaveEntry>): List<Pair<SaveEntry, ValueExplanation>> {
        val contextsByFile = buildFileContexts(entries)
        return entries.map { entry ->
            entry to explainInternal(entry, contextsByFile[entry.relativePath])
        }
    }

    fun explainForFile(entriesInFile: List<SaveEntry>): List<Pair<SaveEntry, ValueExplanation>> {
        if (entriesInFile.isEmpty()) return emptyList()
        val contextsByFile = buildFileContexts(entriesInFile)
        return entriesInFile.map { entry ->
            entry to explainInternal(entry, contextsByFile[entry.relativePath])
        }
    }

    fun explain(entry: SaveEntry): ValueExplanation = explainInternal(entry, null)

    private fun buildFileContexts(entries: List<SaveEntry>): Map<String, FileScanContext> {
        val byFile = entries.groupBy { it.relativePath }
        val result = HashMap<String, FileScanContext>(byFile.size)

        for ((filePath, fileEntries) in byFile) {
            val seriesCounts = HashMap<String, Int>()
            val seriesByPrefix = HashMap<String, MutableList<SaveEntry>>()
            val activeLevels = mutableListOf<SaveEntry>()
            val maxLevels = mutableListOf<SaveEntry>()
            val loops = mutableListOf<SaveEntry>()
            val currencyBalances = mutableListOf<SaveEntry>()
            val energyMax = mutableListOf<SaveEntry>()
            val checksums = mutableListOf<String>()

            for (e in fileEntries) {
                val dk = decodeDisplayKey(e.keyPath)
                val tokens = tokenize(dk)
                val tokenSet = tokens.toSet()
                val compact = tokens.joinToString("")
                val series = detectSeriesInfo(dk)

                if (series != null) {
                    seriesCounts[series.pattern] = (seriesCounts[series.pattern] ?: 0) + 1
                    seriesByPrefix.getOrPut(series.pattern) { mutableListOf() }.add(e)
                }

                if (tokenSet.any { it in checksumTokens } || compact.contains("checksum") || compact.contains("anticheat")) {
                    checksums += dk
                }

                if (series == null) {
                    val hasLevelWord = tokenSet.any { it in setOf("level", "lvl", "stage", "chapter", "wave", "world", "floor", "mission") }
                    val isPlayedOrHistory = tokenSet.any { it in setOf("played", "attempts", "tries", "fails", "deaths", "restarts", "spent") }
                    if (hasLevelWord && !isPlayedOrHistory) {
                        when {
                            tokenSet.any { it in setOf("max", "highest", "reached", "unlocked", "best", "top") } -> maxLevels += e
                            tokenSet.any { it in setOf("loop", "cycle", "prestige", "rebirth", "ascension") } -> loops += e
                            tokenSet.any { it in setOf("current", "curr", "active", "cur", "index", "num", "number") } ||
                                tokens.size <= 2 -> activeLevels += e
                        }
                    } else if (tokenSet.any { it in setOf("loop", "cycle", "prestige", "rebirth") }) {
                        loops += e
                    }

                    if (tokenSet.any { it in currencyTokens } &&
                        tokenSet.none { it in historyModifierTokens || it in lowerIsBetterTokens }
                    ) {
                        currencyBalances += e
                    }

                    if (tokenSet.contains("max") && tokenSet.any { it in setOf("energy", "stamina", "fuel", "life", "lives", "heart", "hearts") }) {
                        energyMax += e
                    }
                }
            }

            result[filePath] = FileScanContext(
                seriesCounts = seriesCounts,
                activeLevelEntries = activeLevels.take(5),
                maxLevelEntries = maxLevels.take(5),
                loopEntries = loops.take(4),
                currencyBalanceEntries = currencyBalances.take(6),
                energyMaxEntries = energyMax.take(4),
                checksumKeys = checksums.take(3),
                seriesByPrefix = seriesByPrefix
            )
        }
        return result
    }

    private fun explainInternal(entry: SaveEntry, fileCtx: FileScanContext?): ValueExplanation {
        val displayKey = decodeDisplayKey(entry.keyPath)
        val tokens = tokenize(displayKey)
        val tokenSet = tokens.toSet()
        val keyLower = displayKey.lowercase(Locale.US)
        val compactKey = tokens.joinToString("")
        val pathLower = entry.relativePath.lowercase(Locale.US)
        val readableName = tokens.joinToString(" ") { it.replaceFirstChar { c -> c.uppercaseChar() } }
            .ifBlank { displayKey }

        val series = detectSeriesInfo(displayKey)
        val seriesCount = if (series != null) (fileCtx?.seriesCounts?.get(series.pattern) ?: 1) else 0
        val effectiveSeries = if (series != null && seriesCount >= 2) series else null

        val storageInfo = describeStorageTarget(entry, displayKey, fileCtx)
        val timestampUnit = detectTimestampUnit(entry.value, entry.valueType, tokenSet, compactKey)
        val isInverted = isInvertedToggleKey(tokenSet, compactKey)
        val isLowerBetter = tokenSet.any { it in lowerIsBetterTokens }
        val checksumNote = if (fileCtx != null && fileCtx.checksumKeys.isNotEmpty() && !tokenSet.any { it in checksumTokens }) {
            "\n• Integrity note: this file also contains ${fileCtx.checksumKeys.joinToString(", ")}. If the game resets your edit on launch, that key may be checking for tampering."
        } else ""

        // 1. Checksum / Integrity / Anti-tamper keys
        if (tokenSet.any { it in checksumTokens } || keyLower.contains("checksum") || keyLower.contains("anticheat")) {
            return ValueExplanation(
                displayKey = displayKey,
                readableName = readableName,
                category = ValueCategory.SDK_SYSTEM,
                risk = RiskLevel.HIGH,
                shortSummary = "Integrity hash/signature — editing can reject or wipe the save.",
                whatItDoes = "This looks like a checksum, hash, or anti-tamper signature used to verify that save values weren't modified outside the game.",
                howToGetValue = "• Leave this key untouched unless you know the exact hashing formula.\n• If editing other keys in this file gets reverted on launch, this hash is likely why.",
                whatItChanges = storageInfo,
                changeGuidance = "Avoid changing this directly. If the game detects a mismatch, it may ignore your edits or reset your save."
            )
        }

        // 2. Ad / Analytics / Google / Firebase SDK files & prefixes
        val isSdkFile = sdkPathMarkers.any { pathLower.contains(it) }
        val isSdkKey = sdkKeyPrefixes.any { keyLower.startsWith(it) }
        if (isSdkFile || isSdkKey) {
            val sdkSource = detectSdkSource(pathLower, keyLower)
            return ValueExplanation(
                displayKey = displayKey,
                readableName = readableName,
                category = ValueCategory.SDK_SYSTEM,
                risk = RiskLevel.HIGH,
                shortSummary = "$sdkSource internal setting — does not change gameplay.",
                whatItDoes = "Stored by $sdkSource for ads, analytics, consent, or background services rather than your game progress.",
                howToGetValue = "• Skip this key — changing it will not grant coins, levels, or unlocks.\n• Tap 'Hide SDK' in the toolbar to filter these out and focus on real game keys.",
                whatItChanges = storageInfo,
                changeGuidance = "Editing SDK keys can reset consent popups or break background services without helping gameplay."
            )
        }

        // 3. Auth / Device IDs / UUIDs / Hex hashes
        if (tokenSet.any { it in authIdTokens } || compactKey.contains("deviceid") ||
            compactKey.contains("sessionid") || compactKey.contains("installid") ||
            uuidRegex.matches(entry.value.trim()) || hexHashRegex.matches(entry.value.trim())
        ) {
            return ValueExplanation(
                displayKey = displayKey,
                readableName = readableName,
                category = ValueCategory.SDK_SYSTEM,
                risk = RiskLevel.HIGH,
                shortSummary = "Device/account ID or hash — usually breaks links if edited.",
                whatItDoes = "Stores an internal identifier, token, or hash tied to your installation or profile rather than a gameplay stat.",
                howToGetValue = "• Leave this unchanged unless you intentionally want to reset a local install ID.\n• Changing it will not unlock items or resources.",
                whatItChanges = storageInfo,
                changeGuidance = "Avoid editing; changing it can disconnect local progress or cloud sync."
            )
        }

        // 4. Encoded Base64 / embedded JSON strings
        val stringBlobNote = inspectEncodedString(entry)
        if (stringBlobNote != null && !tokenSet.any { it in currencyTokens || it in progressionTokens }) {
            return ValueExplanation(
                displayKey = displayKey,
                readableName = readableName,
                category = ValueCategory.PROFILE,
                risk = RiskLevel.MEDIUM,
                shortSummary = stringBlobNote.short,
                whatItDoes = stringBlobNote.what,
                howToGetValue = stringBlobNote.how + checksumNote,
                whatItChanges = storageInfo,
                changeGuidance = stringBlobNote.tip
            )
        }

        // 5. Indexed per-level / per-stage series keys (e.g. level_played_10, level_10_stars, stage_3_unlocked)
        if (series != null && tokenSet.any { it in progressionTokens || it in setOf("played", "attempt", "attempts", "star", "stars", "cleared", "completed", "won", "unlocked") }) {
            return buildIndexedProgressionExplanation(
                entry = entry,
                displayKey = displayKey,
                readableName = readableName,
                tokens = tokens,
                tokenSet = tokenSet,
                series = series,
                seriesCount = seriesCount,
                effectiveSeries = effectiveSeries,
                fileCtx = fileCtx,
                storageInfo = storageInfo,
                checksumNote = checksumNote
            )
        }

        // 6. Currency (distinguishing active balance vs earned/spent/cost history)
        if (tokenSet.any { it in currencyTokens }) {
            val isPremium = tokenSet.any { it in premiumCurrencyTokens }
            val kind = if (isPremium) "premium currency" else "in-game currency"
            val isHistory = tokenSet.any { it in historyModifierTokens }
            val isCost = tokenSet.any { it in lowerIsBetterTokens }
            val balancePeers = fileCtx?.currencyBalanceEntries
                ?.filter { it.keyPath != entry.keyPath }
                ?.map { decodeDisplayKey(it.keyPath) }
                .orEmpty()

            val (short, what, how, tip) = when {
                isCost -> Quad(
                    "Price/cost for $readableName (currently ${entry.value}) — lower makes it cheaper.",
                    "Stores the price or cost of an upgrade/item rather than your wallet balance.",
                    "• Make it free or cheap: lower this to `0` or `1`.\n• Want more spending money instead? Look for your main wallet key${if (balancePeers.isNotEmpty()) " (${balancePeers.take(2).joinToString(", ")})" else " (coins/gems/gold)"}." + checksumNote,
                    "Lowering a cost to 0 can make upgrades free, though some games recalculate prices from upgrade levels on launch."
                )
                isHistory -> Quad(
                    "Lifetime/history counter ($readableName = ${entry.value}) — usually NOT your spendable balance.",
                    "Tracks how much $readableName you have earned or spent over time for stats or achievements. Editing this alone usually won't change what you can spend in the shop.",
                    "• To actually get more spendable currency: check your wallet balance key instead${if (balancePeers.isNotEmpty()) " — found in this file: ${balancePeers.take(3).joinToString(", ")}" else ""}.\n• Only edit this key if you want to trigger a 'total earned/spent' milestone or match a balance edit." + checksumNote,
                    "If a game verifies balance against total earned minus spent, raise both the balance key and this total key together."
                )
                else -> {
                    val curNum = entry.value.trim().toLongOrNull()
                    val exampleTarget = when {
                        curNum == null -> "999999"
                        curNum < 1000 -> "50000"
                        curNum < 100000 -> "999999"
                        else -> "9999999"
                    }
                    Quad(
                        "Spendable $kind balance ($readableName = ${entry.value}). Set directly to the amount you want.",
                        "Stores how much $readableName ($kind) you currently have available to spend on upgrades, shop items, or unlocks.",
                        "• To get exact $readableName: replace `${entry.value}` with the exact amount you want (e.g., `$exampleTarget`) and tap Save.\n• Stay well under `2147483647` on 32-bit ints so earning more in-game won't wrap around into a negative number." +
                            (if (effectiveSeries != null) "\n• Part of a $seriesCount-key series (${effectiveSeries.pattern}) — tap Bulk Edit below to copy/paste or change all of them together." else "") +
                            checksumNote,
                        "PocketMod backs up the file and force-stops the game automatically so your new balance loads cleanly."
                    )
                }
            }

            return ValueExplanation(
                displayKey = displayKey,
                readableName = readableName,
                category = ValueCategory.CURRENCY,
                risk = RiskLevel.LOW,
                shortSummary = short,
                whatItDoes = what,
                howToGetValue = how,
                whatItChanges = storageInfo,
                changeGuidance = tip,
                relatedKeys = balancePeers.take(5),
                seriesPattern = effectiveSeries?.pattern,
                seriesPrefix = effectiveSeries?.prefix,
                seriesSuffix = effectiveSeries?.suffix,
                seriesIndex = effectiveSeries?.index,
                seriesCount = if (effectiveSeries != null) seriesCount else 0,
                isLowerBetter = isCost
            )
        }

        // 7. Unlocks / IAP / Ads / Feature flags
        if (tokenSet.any { it in unlockTokens } || compactKey.contains("noads") ||
            compactKey.contains("removeads") || compactKey.contains("adfree") ||
            compactKey.contains("godmode")
        ) {
            val adRelated = compactKey.contains("ads") || compactKey.contains("adfree")
            val tutRelated = tokenSet.contains("tutorial")
            val isBool = entry.valueType.equals("boolean", ignoreCase = true)
            val onVal = if (isBool) "true" else "1"
            val offVal = if (isBool) "false" else "0"

            val (short, what, how) = when {
                adRelated && isInverted -> Triple(
                    "Ads-enabled flag (currently ${entry.value}). Set to `$offVal` to turn ads OFF.",
                    "Controls whether ads are still enabled in the game. Because this key is inverted, `$onVal` shows ads and `$offVal` disables them.",
                    "• To disable ads: set this value to `$offVal`.\n• To turn ads back on: set it to `$onVal`.\n• Note: online ad SDKs may still serve ads if the game checks Google Play receipts instead of this local flag." + checksumNote
                )
                adRelated -> Triple(
                    "Ad-free / Remove Ads entitlement (currently ${entry.value}). Set to `$onVal` to disable ads.",
                    "Stores whether the local 'No Ads' / 'Remove Ads' purchase is active on this save.",
                    "• To remove ads: set this value to `$onVal`.\n• To revert back: set it to `$offVal`.\n• If ads still appear, check if another key like `ads_enabled` or `vip` also needs changing." + checksumNote
                )
                tutRelated -> Triple(
                    "Tutorial progress/completion flag (currently ${entry.value}).",
                    "Tracks whether you have completed the tutorial (or which tutorial step you're currently on).",
                    "• To skip the tutorial: set to `$onVal` (for a boolean/0-1 flag) or a higher step number.\n• To replay the tutorial from scratch: set to `$offVal`." + checksumNote
                )
                else -> Triple(
                    "Unlock / feature toggle for $readableName (currently ${entry.value}). Set to `${if (isInverted) offVal else onVal}` to unlock.",
                    "Controls whether a feature, character, pack, skin, or mode ($readableName) is unlocked or active in your save.",
                    (if (isInverted) {
                        "• To unlock/remove restriction: set this to `$offVal` (this key is inverted).\n• To lock again: set to `$onVal`."
                    } else {
                        "• To unlock/enable $readableName: set this to `$onVal`.\n• To lock/disable it: set this to `$offVal`."
                    }) + (if (effectiveSeries != null) "\n• Part of $seriesCount `${effectiveSeries.pattern}` keys — use Bulk Edit below to unlock all of them at once." else "") + checksumNote
                )
            }

            return ValueExplanation(
                displayKey = displayKey,
                readableName = readableName,
                category = ValueCategory.UNLOCK,
                risk = RiskLevel.LOW,
                shortSummary = short,
                whatItDoes = what,
                howToGetValue = how,
                whatItChanges = storageInfo,
                changeGuidance = if (isInverted) {
                    "Inverted flag: `$offVal` turns the restriction OFF, `$onVal` turns it ON."
                } else {
                    "Standard flag: `$onVal` unlocks/enables, `$offVal` locks/disables."
                },
                seriesPattern = effectiveSeries?.pattern,
                seriesPrefix = effectiveSeries?.prefix,
                seriesSuffix = effectiveSeries?.suffix,
                seriesIndex = effectiveSeries?.index,
                seriesCount = if (effectiveSeries != null) seriesCount else 0,
                isInvertedToggle = isInverted
            )
        }

        // 7b. In-Game Playtime & Duration keys (non-timestamp)
        if (timestampUnit == null && isPlaytimeKey(entry, tokenSet, compactKey)) {
            val inferredUnit = inferPlaytimeUnit(entry, tokenSet, compactKey)
            val parsedSec = parsePlaytimeToSeconds(entry.value, inferredUnit)
            val readableDur = parsedSec?.let { formatDurationHuman(it) } ?: entry.value
            val isRecordTime = tokenSet.any { it in setOf("best", "fastest", "record", "clear", "completion") }
            val short = if (isRecordTime) {
                "Completion/best time ($readableDur as ${inferredUnit.label}) — tap to edit in Days/Hours/Min/Sec."
            } else {
                "In-game playtime ($readableDur as ${inferredUnit.label}) — tap to edit in Days/Hours/Min/Sec."
            }
            val what = if (isRecordTime) {
                "Stores a completion or best run duration for $readableName. Currently equals $readableDur (stored as ${entry.value} in ${inferredUnit.label})."
            } else {
                "Tracks how long you have played ($readableName) inside the game's save file. Currently equals $readableDur (stored as ${entry.value} in ${inferredUnit.label})."
            }
            val how = buildString {
                append("• Use the Playtime Editor boxes (Days / Hours / Min / Sec) or `+15m`, `+1h`, `+10h`, `Reset 0s` buttons below — PocketMod converts automatically back into ${inferredUnit.label}.\n")
                append("• If `$readableDur` doesn't match what you see in-game, tap a different Unit chip (`Seconds`, `Millis`, `Minutes`, `Hours`, `HH:MM:SS`) until the decoded time matches.\n")
                if (isRecordTime) {
                    append("• For speedrun/best-time records, lower values are usually better.")
                } else {
                    append("• Raise playtime to unlock time-played milestones/achievements, or reset to `0` to clear tracked playtime.")
                }
                append(checksumNote)
            }
            return ValueExplanation(
                displayKey = displayKey,
                readableName = readableName,
                category = ValueCategory.PLAYTIME,
                risk = RiskLevel.LOW,
                shortSummary = short,
                whatItDoes = what,
                howToGetValue = how,
                whatItChanges = storageInfo,
                changeGuidance = "Match the unit chip against the time shown in-game before saving.",
                isPlaytime = true,
                playtimeUnit = inferredUnit,
                isLowerBetter = isRecordTime
            )
        }

        // 8. Energy & Timers
        if (timestampUnit != null || tokenSet.any { it in energyTimerTokens }) {
            val maxPeers = fileCtx?.energyMaxEntries
                ?.filter { it.keyPath != entry.keyPath }
                ?.map { decodeDisplayKey(it.keyPath) }
                .orEmpty()

            if (timestampUnit != null) {
                val curNum = entry.value.trim().toLongOrNull()
                val formatted = formatTimestamp(curNum, timestampUnit)
                val dayStep = if (timestampUnit == TimestampUnit.MILLIS) 86_400_000L else 86_400L
                val targetMinus24 = curNum?.let { (it - dayStep).toString() } ?: "smaller number"
                return ValueExplanation(
                    displayKey = displayKey,
                    readableName = readableName,
                    category = ValueCategory.ENERGY_TIMER,
                    risk = RiskLevel.MEDIUM,
                    shortSummary = "Timestamp ($formatted) — subtract 24h to finish wait timers or claim daily rewards.",
                    whatItDoes = "Stores a Unix date/time timestamp for $readableName (currently $formatted). The game compares this against your phone clock to check if cooldowns, refills, or daily rewards are ready.",
                    howToGetValue = "• To skip a 24-hour wait / claim again right now: tap `-24h (Skip wait)` below (sets it to `$targetMinus24`), which makes the game think 24 hours have already passed.\n• To skip a multi-day timer: tap `-7d`.\n• Avoid setting it to `0` or a negative number, which can reset the timer instead of finishing it." + checksumNote,
                    whatItChanges = storageInfo,
                    changeGuidance = "Smaller timestamp = further in the past (timers finish sooner). Larger timestamp = further in the future.",
                    relatedKeys = maxPeers,
                    isTimestamp = true,
                    timestampUnit = timestampUnit
                )
            } else {
                val isWait = tokenSet.any { it in setOf("timer", "cooldown", "wait", "refill", "recharge", "remaining", "left") }
                val how = if (isWait) {
                    "• To finish this wait timer immediately: set it to `0` (or `1`).\n• If the game refills based on a timestamp key instead, also search for `time` or `last` in this save." + checksumNote
                } else {
                    "• To refill or overfill $readableName: set this to a higher number (e.g., `999`)." +
                        (if (maxPeers.isNotEmpty()) "\n• If the game caps it back down on launch, also raise ${maxPeers.joinToString(", ")}." else "") +
                        checksumNote
                }
                return ValueExplanation(
                    displayKey = displayKey,
                    readableName = readableName,
                    category = ValueCategory.ENERGY_TIMER,
                    risk = RiskLevel.LOW,
                    shortSummary = if (isWait) {
                        "Wait/refill timer ($readableName = ${entry.value}). Lower toward `0` to finish sooner."
                    } else {
                        "Energy/stamina pool ($readableName = ${entry.value}). Raise to play longer without waiting."
                    },
                    whatItDoes = "Tracks your $readableName pool, streak, or countdown used to gate actions, rewards, or refills.",
                    howToGetValue = how,
                    whatItChanges = storageInfo,
                    changeGuidance = if (isWait) "Lower toward 0 to clear remaining wait time." else "Raise to add more plays/energy.",
                    relatedKeys = maxPeers,
                    isLowerBetter = isWait
                )
            }
        }

        // 9. Progression / Levels / XP (non-series: CurrentLevel, LevelLoop, MaxLevel, XP, etc.)
        if (tokenSet.any { it in progressionTokens }) {
            return buildGeneralProgressionExplanation(
                entry = entry,
                displayKey = displayKey,
                readableName = readableName,
                tokenSet = tokenSet,
                fileCtx = fileCtx,
                storageInfo = storageInfo,
                checksumNote = checksumNote
            )
        }

        // 10. Stats / Combat / Multipliers
        if (tokenSet.any { it in statsTokens }) {
            val curNum = entry.value.trim().toDoubleOrNull()
            val how = if (isLowerBetter) {
                val suggested = if (curNum != null && curNum > 1.0) "0.1 or 1" else "0"
                "• To make $readableName faster or cheaper: lower it from `${entry.value}` toward `$suggested`.\n• Avoid negative numbers, which can invert timers or freeze animations." + checksumNote
            } else {
                val suggested = when {
                    curNum == null -> "100"
                    curNum <= 0.0 -> "10"
                    curNum < 10.0 -> "${(curNum * 5).toInt()}"
                    else -> "${(curNum * 10).toLong()}"
                }
                "• To boost $readableName: raise it from `${entry.value}` (try `$suggested` first to verify the game doesn't clamp or break physics/combat scaling).\n• If this is an upgrade tier (like level 1–10), raising it past the game's max upgrade table can cause errors — step up gradually." + checksumNote
            }
            return ValueExplanation(
                displayKey = displayKey,
                readableName = readableName,
                category = ValueCategory.STATS,
                risk = RiskLevel.LOW,
                shortSummary = if (isLowerBetter) {
                    "Stat ($readableName = ${entry.value}) — lower values are better (faster/cheaper)."
                } else {
                    "Gameplay stat/upgrade ($readableName = ${entry.value}) — raise to strengthen."
                },
                whatItDoes = if (isLowerBetter) {
                    "Controls the $readableName delay, cost, or cooldown. Smaller values reduce wait time or cost."
                } else {
                    "Controls your $readableName attribute, upgrade tier, or multiplier during gameplay."
                },
                howToGetValue = how,
                whatItChanges = storageInfo,
                changeGuidance = if (isLowerBetter) {
                    "Lower toward 0, avoiding negative values."
                } else {
                    "Increase gradually first so you don't exceed internal upgrade caps."
                },
                seriesPattern = effectiveSeries?.pattern,
                seriesPrefix = effectiveSeries?.prefix,
                seriesSuffix = effectiveSeries?.suffix,
                seriesIndex = effectiveSeries?.index,
                seriesCount = if (effectiveSeries != null) seriesCount else 0,
                isLowerBetter = isLowerBetter
            )
        }

        // 11. Inventory / Items / Materials
        if (tokenSet.any { it in inventoryTokens }) {
            val isEquippedId = tokenSet.any { it in setOf("equip", "equipped", "selected", "active", "current", "id") }
            val how = if (isEquippedId) {
                "• This appears to be an equipped/selected item ID rather than a stack count.\n• Only change it to a valid item ID/name the game recognizes, or the slot may appear empty." + checksumNote
            } else {
                "• To get more $readableName: enter the exact quantity you want (e.g., `99` or `999`).\n• To clear it out: set to `0`." +
                    (if (effectiveSeries != null) "\n• Part of $seriesCount `${effectiveSeries.pattern}` keys — tap Bulk Edit below to update multiple items together." else "") +
                    checksumNote
            }
            return ValueExplanation(
                displayKey = displayKey,
                readableName = readableName,
                category = ValueCategory.INVENTORY,
                risk = if (isEquippedId) RiskLevel.MEDIUM else RiskLevel.LOW,
                shortSummary = if (isEquippedId) {
                    "Selected/equipped item ID ($readableName = ${entry.value})."
                } else {
                    "Item/resource count ($readableName = ${entry.value}). Raise for more."
                },
                whatItDoes = "Stores the amount, selection, or state of an item, booster, chest, or crafting material ($readableName) in your save.",
                howToGetValue = how,
                whatItChanges = storageInfo,
                changeGuidance = if (isEquippedId) "Use a valid ID the game knows." else "Raise for more items; keep below 32-bit int max.",
                seriesPattern = effectiveSeries?.pattern,
                seriesPrefix = effectiveSeries?.prefix,
                seriesSuffix = effectiveSeries?.suffix,
                seriesIndex = effectiveSeries?.index,
                seriesCount = if (effectiveSeries != null) seriesCount else 0
            )
        }

        // 12. Score / Highscore / Counters
        if (tokenSet.any { it in scoreTokens }) {
            return ValueExplanation(
                displayKey = displayKey,
                readableName = readableName,
                category = ValueCategory.SCORE,
                risk = RiskLevel.LOW,
                shortSummary = "Score/counter ($readableName = ${entry.value}). Updates stats & milestones.",
                whatItDoes = "Records your $readableName metric (high score, wins, kills, distance, or total count) shown on stats screens or checked for achievements/milestones.",
                howToGetValue = "• To change your recorded $readableName: set it directly to your desired number (e.g., `99999`).\n• To reset a counter or personal best: set to `0`." +
                    (if (effectiveSeries != null) "\n• Part of $seriesCount `${effectiveSeries.pattern}` keys — tap Bulk Edit below to edit all of them at once." else "") +
                    checksumNote,
                whatItChanges = storageInfo,
                changeGuidance = "Updates your saved stat/record on next launch.",
                seriesPattern = effectiveSeries?.pattern,
                seriesPrefix = effectiveSeries?.prefix,
                seriesSuffix = effectiveSeries?.suffix,
                seriesIndex = effectiveSeries?.index,
                seriesCount = if (effectiveSeries != null) seriesCount else 0
            )
        }

        // 13. Audio / Graphics / Settings
        if (tokenSet.any { it in settingsTokens }) {
            val isUnitFloat = entry.valueType == "float" ||
                (entry.valueType == "number" && entry.value.toDoubleOrNull()?.let { it in 0.0..1.0 } == true)
            val isBool = entry.valueType.equals("boolean", ignoreCase = true)
            val how = when {
                tokenSet.contains("mute") || tokenSet.contains("muted") ->
                    "• Mute audio: set to `${if (isBool) "true" else "1"}`.\n• Unmute audio: set to `${if (isBool) "false" else "0"}`."
                isUnitFloat ->
                    "• Use a decimal between `0.0` (off/minimum) and `1.0` (full/maximum), or tap the `0.0` / `0.5` / `1.0` quick buttons below."
                isBool ->
                    "• Turn ON: `true` • Turn OFF: `false`."
                else ->
                    "• Change to your preferred numeric/text setting value; this only affects preferences, not progress."
            }
            return ValueExplanation(
                displayKey = displayKey,
                readableName = readableName,
                category = ValueCategory.SETTINGS,
                risk = RiskLevel.LOW,
                shortSummary = "App/game setting ($readableName = ${entry.value}).",
                whatItDoes = "Stores a game preference or configuration option ($readableName) such as audio, graphics, controls, or notifications.",
                howToGetValue = how,
                whatItChanges = storageInfo,
                changeGuidance = if (isUnitFloat) {
                    "Stay within 0.0 to 1.0 to avoid audio clipping or broken sensitivity."
                } else {
                    "Safe to adjust — does not affect game progress."
                },
                isInvertedToggle = isInverted
            )
        }

        // 14. Profile / Save version / Metadata
        if (tokenSet.any { it in profileTokens }) {
            val isVersion = tokenSet.contains("version") || tokenSet.contains("schema")
            return ValueExplanation(
                displayKey = displayKey,
                readableName = readableName,
                category = ValueCategory.PROFILE,
                risk = if (isVersion) RiskLevel.MEDIUM else RiskLevel.LOW,
                shortSummary = if (isVersion) {
                    "Save/app version tag (${entry.value}) — changing may trigger save reset."
                } else {
                    "Player profile or save metadata ($readableName = ${entry.value})."
                },
                whatItDoes = if (isVersion) {
                    "Records the save format or app version ($readableName). Games check this to decide whether to migrate or wipe older saves."
                } else {
                    "Stores player profile details or general save metadata ($readableName)."
                },
                howToGetValue = if (isVersion) {
                    "• Usually leave this alone — changing version tags can make the game think your save is outdated and overwrite it."
                } else {
                    "• Type your preferred text/value directly (e.g., player nickname) and tap Save."
                },
                whatItChanges = storageInfo,
                changeGuidance = if (isVersion) {
                    "Use caution: changing save version numbers can re-initialize your save."
                } else {
                    "Safe to edit; keep text formatting simple."
                }
            )
        }

        // 15. Smart fallback based on type & series shape
        val seriesHint = if (effectiveSeries != null) {
            " Part of $seriesCount `${effectiveSeries.pattern}` keys."
        } else ""

        val (fallbackShort, fallbackDoes, fallbackHow, fallbackTip) = when (entry.valueType.lowercase(Locale.US)) {
            "boolean" -> Quad(
                "On/off switch for \"$readableName\" (currently ${entry.value}).$seriesHint",
                "A boolean flag named \"$readableName\". Switching between `true` and `false` toggles whatever feature or state the game checks under this key.",
                "• Flip it to `${if (entry.value.equals("true", true)) "false" else "true"}` to see what toggles on next launch.\n• PocketMod backs up the original file automatically if you want to revert." + checksumNote,
                "Toggle between true and false."
            )
            "int", "long", "number" -> Quad(
                "Numeric value for \"$readableName\" (currently ${entry.value}).$seriesHint",
                "Stores a number under \"$readableName\". Depending on the game, this could be a resource count, level/ID, counter, or 0/1 toggle.",
                "• First check if `${entry.value}` matches a number currently shown on screen in the game.\n• If it's `0` or `1`, it may be an off/on flag — try flipping it.\n• If it's a count, enter the target number you want." +
                    (if (effectiveSeries != null) "\n• Use 'Bulk Edit ${effectiveSeries.pattern}' below to copy/paste or change all $seriesCount keys at once." else "") +
                    checksumNote,
                "Match the current number against an in-game number before making big jumps."
            )
            "float" -> Quad(
                "Decimal value for \"$readableName\" (currently ${entry.value}).$seriesHint",
                "Stores a decimal number under \"$readableName\", commonly used for multipliers, timers, positions, or 0.0–1.0 settings.",
                "• Stay on the same scale as `${entry.value}` (e.g., if it's `0.5`, try `1.0` rather than `99999`)." + checksumNote,
                "Keep edits proportional to the original value."
            )
            else -> Quad(
                "Text string for \"$readableName\".$seriesHint",
                "Stores a text string under \"$readableName\" in this save file. Changing it replaces the stored string read by the game on next launch.",
                "• Use Copy/Paste below to inspect or edit this string carefully.\n• Keep any delimiters (commas, colons, JSON braces) intact so the game can still parse it." + checksumNote,
                "Watch for structured formats like JSON or comma-separated lists."
            )
        }

        return ValueExplanation(
            displayKey = displayKey,
            readableName = readableName,
            category = ValueCategory.UNKNOWN,
            risk = RiskLevel.MEDIUM,
            shortSummary = fallbackShort,
            whatItDoes = fallbackDoes,
            howToGetValue = fallbackHow,
            whatItChanges = storageInfo,
            changeGuidance = fallbackTip,
            seriesPattern = effectiveSeries?.pattern,
            seriesPrefix = effectiveSeries?.prefix,
            seriesSuffix = effectiveSeries?.suffix,
            seriesIndex = effectiveSeries?.index,
            seriesCount = if (effectiveSeries != null) seriesCount else 0
        )
    }

    private fun buildIndexedProgressionExplanation(
        entry: SaveEntry,
        displayKey: String,
        readableName: String,
        tokens: List<String>,
        tokenSet: Set<String>,
        series: SeriesInfo,
        seriesCount: Int,
        effectiveSeries: SeriesInfo?,
        fileCtx: FileScanContext?,
        storageInfo: String,
        checksumNote: String
    ): ValueExplanation {
        val lvlNum = series.indexText
        val activePeers = fileCtx?.activeLevelEntries.orEmpty().filter { it.keyPath != entry.keyPath }
        val maxPeers = fileCtx?.maxLevelEntries.orEmpty().filter { it.keyPath != entry.keyPath }
        val loopPeers = fileCtx?.loopEntries.orEmpty().filter { it.keyPath != entry.keyPath }

        val relatedKeys = (activePeers + maxPeers + loopPeers)
            .map { decodeDisplayKey(it.keyPath) }
            .distinct()
            .take(5)

        val activeHint = activePeers.firstOrNull()?.let {
            "`${decodeDisplayKey(it.keyPath)}` (currently ${it.value})"
        }
        val loopHint = loopPeers.firstOrNull()?.let {
            "`${decodeDisplayKey(it.keyPath)}` (currently ${it.value})"
        }
        val seriesLine = if (seriesCount >= 2) {
            "Part of $seriesCount `${series.pattern}` keys in this save."
        } else ""

        val isPlayed = tokenSet.any { it in setOf("played", "play", "plays", "attempt", "attempts", "tries", "try", "started", "count") }
        val isStars = tokenSet.any { it in setOf("star", "stars", "medal", "medals", "crown", "crowns") }
        val isCompleted = tokenSet.any { it in setOf("completed", "complete", "cleared", "clear", "won", "win", "beaten", "finished", "passed", "done") }
        val isUnlocked = tokenSet.any { it in setOf("unlock", "unlocked", "open", "opened") }
        val isScore = tokenSet.any { it in setOf("score", "best", "highscore", "points", "time") }
        val isBool = entry.valueType.equals("boolean", ignoreCase = true)
        val onVal = if (isBool) "true" else "1"
        val offVal = if (isBool) "false" else "0"

        val (short, what, how, tip) = when {
            isPlayed -> Quad(
                "Play/attempt count for Level $lvlNum (currently ${entry.value}) — NOT your active level. ${if (activeHint != null) "Edit $activeHint to jump levels." else seriesLine}".trim(),
                "Counts how many times you have started/played Level $lvlNum specifically (currently ${entry.value}). Games store one `${series.pattern}` key per level to track retries, adaptive difficulty, or stats — changing this does NOT move you to Level $lvlNum.",
                buildString {
                    if (activeHint != null) {
                        append("• To jump to a different level: edit $activeHint below instead of this key.\n")
                    } else {
                        append("• To jump to a different level: search for `current` or `level` (without `played`) to find your active level key.\n")
                    }
                    append("• To make Level $lvlNum look unplayed (reset attempts): set this to `0`.\n")
                    append("• To mark Level $lvlNum as already played: set this to `1` (or higher).\n")
                    if (seriesCount >= 2) {
                        append("• To copy, paste, edit, or add a whole range of `${series.pattern}` keys at once: tap 'Copy / Paste / Bulk Edit ${series.pattern}' below.")
                    }
                    if (loopHint != null) {
                        append("\n• Also see $loopHint if your game loops levels after finishing all stages.")
                    }
                    append(checksumNote)
                },
                "Edit Stats/CurrentLevel to move levels; use Bulk Edit if you want to set or add many ${series.pattern} entries together."
            )
            isStars -> Quad(
                "Stars/rating earned on Level $lvlNum (currently ${entry.value}). $seriesLine".trim(),
                "Stores how many stars or medals you earned on Level $lvlNum (typically 0 to 3).",
                "• To give yourself max stars on Level $lvlNum: set to `3` (or whatever the game's max stars per level is).\n• To clear stars on Level $lvlNum: set to `0`." +
                    (if (seriesCount >= 2) "\n• Want 3 stars on every level? Tap 'Bulk Edit ${series.pattern}' below and use Set All = `3`." else "") +
                    checksumNote,
                "Stick to valid star counts (usually 0–3) so level select badges render cleanly."
            )
            isCompleted -> Quad(
                "Completion flag for Level $lvlNum (currently ${entry.value}). Set to `$onVal` to mark cleared.",
                "Tracks whether Level $lvlNum has been completed/beaten in your save.",
                "• To mark Level $lvlNum completed: set to `$onVal`.\n• To mark it unfinished: set to `$offVal`." +
                    (if (activeHint != null) "\n• Also check $activeHint to move your active pointer to the next level." else "") +
                    (if (seriesCount >= 2) "\n• Tap 'Bulk Edit ${series.pattern}' below to mark all $seriesCount levels cleared in one save." else "") +
                    checksumNote,
                "Boolean/0-1 completion flag for a single stage."
            )
            isUnlocked -> Quad(
                "Unlock flag for Level $lvlNum (currently ${entry.value}). Set to `$onVal` to unlock.",
                "Controls whether Level $lvlNum is unlocked and playable on the level select screen.",
                "• To unlock Level $lvlNum: set to `$onVal`.\n• To lock it again: set to `$offVal`." +
                    (if (seriesCount >= 2) "\n• Tap 'Bulk Edit ${series.pattern}' below to unlock all $seriesCount levels at once." else "") +
                    checksumNote,
                "Unlock flag for stage $lvlNum."
            )
            isScore -> Quad(
                "Best score/record on Level $lvlNum (currently ${entry.value}). $seriesLine".trim(),
                "Stores your personal best score or completion time on Level $lvlNum.",
                "• Set this directly to the score/record you want recorded for Level $lvlNum." + checksumNote,
                "Updates your recorded best for Level $lvlNum."
            )
            else -> Quad(
                "Per-level data for Level $lvlNum ($readableName = ${entry.value}). $seriesLine".trim(),
                "Stores a value tied specifically to Level $lvlNum rather than your global current level.",
                buildString {
                    if (activeHint != null) {
                        append("• To change which level you are currently on: check $activeHint below.\n")
                    }
                    append("• Edit this key to change Level $lvlNum's stored state (`0` usually resets it, `1`+ marks/raises it).")
                    if (seriesCount >= 2) {
                        append("\n• Tap 'Bulk Edit ${series.pattern}' below to view, copy/paste, or edit all $seriesCount matching keys together.")
                    }
                    append(checksumNote)
                },
                "Per-stage value for index $lvlNum."
            )
        }

        return ValueExplanation(
            displayKey = displayKey,
            readableName = readableName,
            category = ValueCategory.PROGRESSION,
            risk = RiskLevel.LOW,
            shortSummary = short,
            whatItDoes = what,
            howToGetValue = how,
            whatItChanges = storageInfo,
            changeGuidance = tip,
            relatedKeys = relatedKeys,
            seriesPattern = effectiveSeries?.pattern,
            seriesPrefix = effectiveSeries?.prefix,
            seriesSuffix = effectiveSeries?.suffix,
            seriesIndex = effectiveSeries?.index,
            seriesCount = if (effectiveSeries != null) seriesCount else 0
        )
    }

    private fun buildGeneralProgressionExplanation(
        entry: SaveEntry,
        displayKey: String,
        readableName: String,
        tokenSet: Set<String>,
        fileCtx: FileScanContext?,
        storageInfo: String,
        checksumNote: String
    ): ValueExplanation {
        val activePeers = fileCtx?.activeLevelEntries.orEmpty().filter { it.keyPath != entry.keyPath }
        val maxPeers = fileCtx?.maxLevelEntries.orEmpty().filter { it.keyPath != entry.keyPath }
        val loopPeers = fileCtx?.loopEntries.orEmpty().filter { it.keyPath != entry.keyPath }
        val relatedKeys = (activePeers + maxPeers + loopPeers)
            .map { decodeDisplayKey(it.keyPath) }
            .distinct()
            .take(5)

        val isLoop = tokenSet.any { it in setOf("loop", "cycle", "prestige", "rebirth", "ascension") }
        val isXp = tokenSet.any { it in setOf("xp", "exp", "experience") }
        val isMax = tokenSet.any { it in setOf("max", "highest", "reached", "unlocked", "best", "top") }
        val curNum = entry.value.trim().toLongOrNull()

        val largestLevelSeries = fileCtx?.seriesCounts?.entries
            ?.filter { it.key.contains("level", true) || it.key.contains("stage", true) }
            ?.maxByOrNull { it.value }

        val (short, what, how, tip) = when {
            isLoop -> Quad(
                "Level loop / cycle count ($readableName = ${entry.value}). Tracks repeat cycles after beating all stages.",
                "Tracks how many times the game has looped back through its handcrafted levels (or your prestige/rebirth cycle). Many level-based games like puzzle shooters increment this after you pass the final unique stage.",
                buildString {
                    append("• To jump into a higher loop/cycle: increase this from `${entry.value}` (e.g., to `${(curNum ?: 0L) + 1L}`).\n")
                    append("• To return to the first pass of levels: set this to `0`.\n")
                    if (activePeers.isNotEmpty()) {
                        val p = activePeers.first()
                        append("• To pick the exact level number you play next, also edit `${decodeDisplayKey(p.keyPath)}` (currently ${p.value}) below.")
                    }
                    append(checksumNote)
                },
                "Change alongside your current level key if you want to control both the level and loop cycle."
            )
            isXp -> Quad(
                "Experience points ($readableName = ${entry.value}). Raise to level up faster.",
                "Stores your current XP/experience progress toward the next rank or level.",
                "• To trigger a level-up: raise this number above the XP required for your next level (e.g., `${(curNum ?: 0L) + 5000L}`).\n• Note: some games only check XP and award level-ups when you earn 1 more XP in-game after launching." +
                    (if (activePeers.isNotEmpty()) "\n• To jump straight to a level without waiting for an XP tick, edit `${decodeDisplayKey(activePeers.first().keyPath)}` below." else "") +
                    checksumNote,
                "Earn a tiny bit of XP in-game after editing if the level-up doesn't fire immediately on boot."
            )
            isMax -> Quad(
                "Highest unlocked level ($readableName = ${entry.value}). Raise to unlock later stages.",
                "Records the furthest level, stage, or chapter you have unlocked so far.",
                "• To unlock up to Level X: set this to X (e.g., `50`)." +
                    (if (activePeers.isNotEmpty()) "\n• To jump right into Level X immediately on launch, also set `${decodeDisplayKey(activePeers.first().keyPath)}` (currently ${activePeers.first().value}) to the same number." else "") +
                    checksumNote,
                "Avoid setting this above the total number of levels built into the game."
            )
            else -> {
                val nextTarget = (curNum ?: 1L) + 10L
                Quad(
                    "Active/current progression pointer ($readableName = ${entry.value}). Change this to jump levels.",
                    "Controls your active level, stage, or chapter ($readableName). This is normally the primary key the game reads to decide which level to load next.",
                    buildString {
                        val trimmedVal = entry.value.trim()
val isJsonBlob = (trimmedVal.startsWith("{") && trimmedVal.endsWith("}")) ||
    (trimmedVal.startsWith("[") && trimmedVal.endsWith("]"))
val isRemoteCfg = entry.keyPath.contains("RemoteConfig", ignoreCase = true) ||
    entry.keyPath.contains("remote_config", ignoreCase = true)

if (isJsonBlob) {
    append("• JSON object detected — DO NOT replace the whole value with a single number like `$nextTarget` or you will corrupt it and the game will ignore/reset it.\n")
    append("• Edit only the specific numeric field inside the braces (keeping quotes, colons, and commas intact) and tap Save.\n")
} else if (isRemoteCfg) {
    append("• This looks like a RemoteConfig/cached setting (`${entry.keyPath}`). Games often ignore edits to these or overwrite them on launch.\n")
} else {
    append("• To jump straight to a level (e.g., Level $nextTarget): change `${entry.value}` to `$nextTarget` and tap Save.\n")
}
                        if (maxPeers.isNotEmpty()) {
                            val m = maxPeers.first()
                            append("• If the game pushes you back on launch: also raise `${decodeDisplayKey(m.keyPath)}` (currently ${m.value}) to match.\n")
                        }
                        if (loopPeers.isNotEmpty()) {
                            val l = loopPeers.first()
                            append("• If levels appear to repeat or wrap around: also check `${decodeDisplayKey(l.keyPath)}` (currently ${l.value}).\n")
                        }
                        if (largestLevelSeries != null && largestLevelSeries.value >= 2) {
                            append("• Note: this save also has ${largestLevelSeries.value} `${largestLevelSeries.key}` per-level counters — you normally only need to change those if the game checks per-level history.")
                        } else {
                            append("• Avoid jumping way past the last level designed in the game, which can crash or loop the stage loader.")
                        }
                        append(checksumNote)
                    },
                    "If the game snaps back after changing this, check max/unlocked level or loop keys in the same file."
                )
            }
        }

        return ValueExplanation(
            displayKey = displayKey,
            readableName = readableName,
            category = ValueCategory.PROGRESSION,
            risk = RiskLevel.LOW,
            shortSummary = short,
            whatItDoes = what,
            howToGetValue = how,
            whatItChanges = storageInfo,
            changeGuidance = tip,
            relatedKeys = relatedKeys
        )
    }

    fun previewChange(entry: SaveEntry, explanation: ValueExplanation, rawNewValue: String): ChangePreview {
        val newValue = rawNewValue.trim()
        val oldValue = entry.value.trim()
        val type = entry.valueType.lowercase(Locale.US)

        if (rawNewValue == entry.value) {
            return ChangePreview(
                isValid = true,
                hasChanged = false,
                headline = "No changes yet",
                effectDescription = "Edit or paste a value above to preview exactly what will change in ${entry.relativePath}.",
                warning = if (explanation.risk == RiskLevel.HIGH) {
                    "Caution: ${explanation.shortSummary}"
                } else null
            )
        }

        val validationError = validateValueForType(type, rawNewValue)
        if (validationError != null) {
            return ChangePreview(
                isValid = false,
                hasChanged = true,
                headline = "Invalid $type value",
                effectDescription = "PocketMod won't write this until it matches the expected <$type> format.",
                warning = validationError
            )
        }

        if (type == "boolean") {
            val oldBool = oldValue.lowercase(Locale.US).toBooleanStrictOrNull()
            val newBool = newValue.lowercase(Locale.US).toBooleanStrictOrNull() ?: false
            val stateWord = when {
                explanation.isInvertedToggle && !newBool -> "Restriction OFF / Disabled"
                explanation.isInvertedToggle && newBool -> "Restriction ON / Enabled"
                newBool -> "Enabled / Unlocked"
                else -> "Disabled / Locked"
            }
            val effect = when (explanation.category) {
                ValueCategory.UNLOCK -> if (explanation.isInvertedToggle) {
                    if (!newBool) "Turns OFF \"${explanation.readableName}\" (e.g., disables ads/restrictions) on next game launch."
                    else "Turns ON \"${explanation.readableName}\" on next game launch."
                } else {
                    if (newBool) "Unlocks or enables \"${explanation.readableName}\" on next game launch."
                    else "Locks or turns off \"${explanation.readableName}\" on next game launch."
                }
                ValueCategory.SETTINGS -> if (newBool) {
                    "Turns ON the \"${explanation.readableName}\" setting."
                } else {
                    "Turns OFF the \"${explanation.readableName}\" setting."
                }
                else -> if (newBool) {
                    "Flips \"${explanation.readableName}\" from ${oldBool ?: oldValue} to true (ON)."
                } else {
                    "Flips \"${explanation.readableName}\" from ${oldBool ?: oldValue} to false (OFF)."
                }
            }
            return ChangePreview(
                isValid = true,
                hasChanged = true,
                headline = "$oldValue → $newBool ($stateWord)",
                effectDescription = effect,
                warning = if (explanation.risk == RiskLevel.HIGH) {
                    "High-risk key: belongs to ${explanation.category.label} and probably won't help gameplay."
                } else null
            )
        }

        if (explanation.isTimestamp && explanation.timestampUnit != null) {
            val oldNum = oldValue.toLongOrNull()
            val newNum = newValue.toLongOrNull()
            if (oldNum != null && newNum != null) {
                val unit = explanation.timestampUnit
                val oldDate = formatTimestamp(oldNum, unit)
                val newDate = formatTimestamp(newNum, unit)
                val diffSec = if (unit == TimestampUnit.MILLIS) (newNum - oldNum) / 1000L else (newNum - oldNum)
                val shiftText = formatDurationShift(diffSec)
                val effect = when {
                    diffSec < 0 -> "Moves \"${explanation.readableName}\" $shiftText earlier ($oldDate → $newDate) so wait timers or daily rewards think more time has passed."
                    diffSec > 0 -> "Moves \"${explanation.readableName}\" $shiftText later ($oldDate → $newDate), pushing timers further into the future."
                    else -> "Keeps the timestamp unchanged."
                }
                return ChangePreview(
                    isValid = true,
                    hasChanged = true,
                    headline = "$oldDate → $newDate",
                    effectDescription = effect,
                    warning = if (newNum < 0) "Negative timestamps may reset or break timer logic." else null
                )
            }
        }

        if (explanation.isPlaytime && explanation.playtimeUnit != null) {
            val unit = explanation.playtimeUnit
            val oldSec = parsePlaytimeToSeconds(oldValue, unit)
            val newSec = parsePlaytimeToSeconds(newValue, unit)
            if (oldSec != null && newSec != null) {
                val oldDur = formatDurationHuman(oldSec)
                val newDur = formatDurationHuman(newSec)
                val diffSec = newSec - oldSec
                val sign = if (diffSec >= 0.0) "+" else "-"
                val diffDur = sign + formatDurationHuman(abs(diffSec))
                val effect = when {
                    newSec == 0.0 -> "Resets \"${explanation.readableName}\" playtime to 0s."
                    diffSec > 0.0 -> "Increases \"${explanation.readableName}\" from $oldDur to $newDur ($diffDur) in ${unit.label}."
                    diffSec < 0.0 -> "Decreases \"${explanation.readableName}\" from $oldDur to $newDur ($diffDur) in ${unit.label}."
                    else -> "Keeps playtime duration unchanged ($newDur)."
                }
                val warn = when {
                    newSec < 0.0 -> "Negative playtime values can break stats screens or reset timers."
                    type == "int" && (newValue.toDoubleOrNull() ?: 0.0) > 1_500_000_000.0 ->
                        "Close to 32-bit Int limit (2,147,483,647); if stored in milliseconds this is ~24.8 days max."
                    else -> null
                }
                return ChangePreview(
                    isValid = true,
                    hasChanged = true,
                    headline = "$oldDur → $newDur ($diffDur)",
                    effectDescription = effect,
                    warning = warn
                )
            }
        }

        if (type in setOf("int", "long", "float", "number")) {
            val oldNum = oldValue.toDoubleOrNull()
            val newNum = newValue.toDoubleOrNull()
            if (oldNum != null && newNum != null) {
                val delta = newNum - oldNum
                val deltaStr = formatSignedNumber(delta, type == "int" || type == "long")
                val ratioStr = if (oldNum > 0.0 && newNum > 0.0) {
                    val ratio = newNum / oldNum
                    if (ratio >= 1.05 || ratio <= 0.95) String.format(Locale.US, " • %.1f×", ratio) else ""
                } else ""

                val oldFmt = formatPlainNumber(oldNum, type == "int" || type == "long")
                val newFmt = formatPlainNumber(newNum, type == "int" || type == "long")
                val headline = "$oldFmt → $newFmt ($deltaStr$ratioStr)"

                val effect = buildNumericEffect(explanation, oldNum, newNum, deltaStr)
                val warnings = mutableListOf<String>()

                if (explanation.risk == RiskLevel.HIGH) {
                    warnings += "High-risk ${explanation.category.label} key — editing this rarely helps gameplay."
                }
                if (newNum < 0 && explanation.category in setOf(
                        ValueCategory.CURRENCY, ValueCategory.PROGRESSION,
                        ValueCategory.INVENTORY, ValueCategory.ENERGY_TIMER, ValueCategory.SCORE
                    )
                ) {
                    warnings += "Negative value: many games clamp to 0 or glitch when balances/levels go below 0."
                }
                if (type == "int" && newNum > 1_000_000_000.0) {
                    warnings += "Close to 32-bit Int limit (2,147,483,647): earning more in-game could overflow into a negative number."
                }
                if (explanation.category == ValueCategory.SETTINGS && oldNum in 0.0..1.0 && (newNum < 0.0 || newNum > 1.0)) {
                    warnings += "Original setting was in the 0.0–1.0 range; values outside it may be clamped or distort audio/controls."
                }

                return ChangePreview(
                    isValid = true,
                    hasChanged = true,
                    headline = headline,
                    effectDescription = effect,
                    warning = warnings.takeIf { it.isNotEmpty() }?.joinToString("\n")
                )
            }
        }

        val warnings = mutableListOf<String>()
        if (explanation.risk == RiskLevel.HIGH) {
            warnings += "High-risk ${explanation.category.label} key — changing this may break sync, ads, or save integrity."
        }
        val origTrim = entry.value.trim()
        val newTrim = rawNewValue.trim()
        if (origTrim.startsWith("{") && origTrim.endsWith("}")) {
            if (runCatching { JSONObject(newTrim) }.isFailure) {
                warnings += "The original string contained a JSON object, but your edited text is not valid JSON — the game may fail to load it."
            }
        } else if (origTrim.startsWith("[") && origTrim.endsWith("]")) {
            if (runCatching { JSONArray(newTrim) }.isFailure) {
                warnings += "The original string contained a JSON array, but your edited text is not valid JSON."
            }
        }
        if (entry.value.isNotEmpty() && rawNewValue.isEmpty()) {
            warnings += "Clearing this string to empty may reset the field or cause the game to fall back to defaults."
        }

        val previewOld = if (entry.value.length > 24) entry.value.take(24) + "…" else entry.value
        val previewNew = if (rawNewValue.length > 24) rawNewValue.take(24) + "…" else rawNewValue
        val effect = "Replaces the stored text for \"${explanation.readableName}\" in ${entry.relativePath} (${entry.value.length} → ${rawNewValue.length} chars) and restarts the game so it reads the new string."

        return ChangePreview(
            isValid = true,
            hasChanged = true,
            headline = "\"$previewOld\" → \"$previewNew\"",
            effectDescription = effect,
            warning = warnings.takeIf { it.isNotEmpty() }?.joinToString("\n")
        )
    }

    // ---- Auto-Sync Companion Key Engine ----

    private val genericPrefixTokens = setOf(
        "stats", "stat", "player", "user", "game", "save", "data", "my", "cur", "current", "active", "local", "pref", "prefs"
    )

    private val levelBaseTokens = setOf(
        "level", "lvl", "stage", "chapter", "wave", "world", "floor", "mission"
    )

    private val maxLevelModifiers = setOf(
        "max", "highest", "reached", "unlocked", "best", "top", "furthest", "farthest"
    )

    private val lifetimeCurrencyModifiers = setOf(
        "total", "lifetime", "earned", "collected", "gained", "cumulative", "alltime", "max", "highest"
    )

    private val energyCapBaseTokens = setOf(
        "energy", "stamina", "fuel", "life", "lives", "heart", "hearts", "hp", "health", "mana", "mp"
    )

    fun computeCompanionChanges(
        primaryEntry: SaveEntry,
        primaryExplanation: ValueExplanation,
        rawNewValue: String,
        allEntries: List<SaveEntry>
    ): List<CompanionChange> {
        if (allEntries.size <= 1) return emptyList()
        if (rawNewValue == primaryEntry.value) return emptyList()
        val primaryType = primaryEntry.valueType.lowercase(Locale.US)
        if (validateValueForType(primaryType, rawNewValue) != null) return emptyList()
        if (primaryExplanation.risk == RiskLevel.HIGH || !primaryExplanation.category.isGameplay) return emptyList()

        val newTrim = rawNewValue.trim()
        val oldTrim = primaryEntry.value.trim()
        val oldNum = oldTrim.toDoubleOrNull()
        val newNum = newTrim.toDoubleOrNull()
        val primaryLeaf = extractLeafName(primaryEntry)
        val primaryLeafTokens = tokenize(primaryLeaf)
        val primaryCoreTokens = primaryLeafTokens.filterNot { it in genericPrefixTokens }
        val primaryAllTokens = tokenize(primaryExplanation.displayKey).toSet()
        val primaryKeyId = "${primaryEntry.relativePath}\u0000${primaryEntry.keyPath}"

        val scalarChanges = mutableListOf<CompanionChange>()
        val seriesChanges = mutableListOf<CompanionChange>()
        val seenIds = HashSet<String>().apply { add(primaryKeyId) }

        fun addChange(
            candidate: SaveEntry,
            proposed: String,
            reason: String,
            recommended: Boolean = true,
            isSeriesItem: Boolean = false
        ) {
            val cid = "${candidate.relativePath}\u0000${candidate.keyPath}"
            if (cid in seenIds) return
            val candType = candidate.valueType.lowercase(Locale.US)
            if (validateValueForType(candType, proposed) != null) return
            if (candidate.value.trim() == proposed.trim()) return
            seenIds.add(cid)
            val change = CompanionChange(
                id = cid,
                targetEntry = candidate,
                displayKey = decodeDisplayKey(candidate.keyPath),
                currentValue = candidate.value,
                proposedValue = proposed,
                reason = reason,
                recommendedByDefault = recommended
            )
            if (isSeriesItem) seriesChanges += change else scalarChanges += change
        }

        val parentXmlKeyOfPrimary = if (primaryEntry.format == SaveFormat.XML_EMBEDDED_JSON) {
            primaryEntry.keyPath.substringBefore(SaveValueEngine.EMBEDDED_JSON_SEP)
        } else null

        val candidates = allEntries.filter { c ->
            val cid = "${c.relativePath}\u0000${c.keyPath}"
            if (cid == primaryKeyId) return@filter false
            if (parentXmlKeyOfPrimary != null &&
                c.relativePath == primaryEntry.relativePath &&
                c.format == SaveFormat.XML_PREF &&
                c.keyPath == parentXmlKeyOfPrimary
            ) return@filter false
            if (primaryEntry.format == SaveFormat.XML_PREF &&
                c.relativePath == primaryEntry.relativePath &&
                c.format == SaveFormat.XML_EMBEDDED_JSON &&
                c.keyPath.startsWith("${primaryEntry.keyPath}${SaveValueEngine.EMBEDDED_JSON_SEP}")
            ) return@filter false
            !isLikelySdkOrChecksum(c)
        }

        val explainCache = HashMap<String, ValueExplanation>()
        fun getExplanation(c: SaveEntry): ValueExplanation {
            val cid = "${c.relativePath}\u0000${c.keyPath}"
            return explainCache.getOrPut(cid) { explain(c) }
        }

        // ---- Rule 1: Mirror / Duplicate Save Copies (across files or XML <-> Embedded JSON) ----
        val primaryCompactLeaf = primaryLeafTokens.joinToString("")
        val primaryCompactCore = primaryCoreTokens.joinToString("")
        if (primaryCompactLeaf.length >= 3) {
            for (c in candidates) {
                if (!areTypesCompatible(primaryType, c.valueType.lowercase(Locale.US))) continue
                if (!valuesMatch(oldTrim, oldNum, c.value.trim())) continue

                val candLeaf = extractLeafName(c)
                val candLeafTokens = tokenize(candLeaf)
                val candCompactLeaf = candLeafTokens.joinToString("")
                val candCompactCore = candLeafTokens.filterNot { it in genericPrefixTokens }.joinToString("")

                val exactLeafMatch = candCompactLeaf == primaryCompactLeaf
                val crossLocationCoreMatch =
                    (c.relativePath != primaryEntry.relativePath || c.format != primaryEntry.format) &&
                        primaryCompactCore.length >= 3 &&
                        candCompactCore == primaryCompactCore

                if (exactLeafMatch || crossLocationCoreMatch) {
                    val formatted = formatValueForTargetType(newTrim, newNum, c.valueType.lowercase(Locale.US))
                    val locNote = if (c.relativePath != primaryEntry.relativePath) {
                        "in ${c.relativePath.substringAfterLast('/')}"
                    } else if (c.format == SaveFormat.XML_EMBEDDED_JSON || primaryEntry.format == SaveFormat.XML_EMBEDDED_JSON) {
                        "embedded JSON copy"
                    } else {
                        "duplicate key"
                    }
                    addChange(
                        candidate = c,
                        proposed = formatted,
                        reason = "Mirror $locNote holding the same value (${c.value}) — keeps both copies in sync.",
                        recommended = true
                    )
                }
            }
        }

        // ---- Rule 2: Full Progression / Level / XP Auto-Sync ----
        if (primaryExplanation.category == ValueCategory.PROGRESSION && newNum != null) {
            val xpTokens = setOf("xp", "exp", "experience")
            val loopTokens = setOf("loop", "cycle", "prestige", "rebirth", "ascension")
            val chapterFamilyTokens = setOf("world", "chapter", "zone", "area", "act", "episode", "map", "biome", "region")
            val nonLevelPointerTokens = setOf(
                "attempts", "tries", "deaths", "fails", "retries", "time", "duration",
                "sec", "seconds", "millis", "ms", "timestamp", "date", "seed", "version", "ver",
                "cost", "price", "reward", "bonus", "mult", "multiplier", "rate", "speed",
                "stars", "star", "score", "points", "kills", "damage", "hp", "health",
                "enemy", "bot", "npc", "min", "req", "required", "need", "needed", "target", "goal"
            )
            val completedCounterTokens = setOf("completed", "complete", "cleared", "passed", "beaten", "won", "finished")
            val indexTokens = setOf("index", "idx")

            val isPrimaryPerLevel = primaryExplanation.seriesIndex != null
            val isPrimaryXp = !isPrimaryPerLevel && primaryAllTokens.any { it in xpTokens }
            val isPrimaryLoop = !isPrimaryPerLevel && primaryAllTokens.any { it in loopTokens }
            val isPrimaryMax = !isPrimaryPerLevel && !isPrimaryXp && !isPrimaryLoop &&
                primaryAllTokens.any { it in maxLevelModifiers }
            val isPrimaryChapter = !isPrimaryPerLevel && !isPrimaryXp && !isPrimaryLoop &&
                primaryAllTokens.any { it in chapterFamilyTokens } &&
                primaryAllTokens.none { it in setOf("level", "lvl", "lev", "stage", "mission", "wave", "floor") }
            val isPrimaryLevel = !isPrimaryPerLevel && !isPrimaryXp && !isPrimaryLoop &&
                (primaryAllTokens.any { it in levelBaseTokens } || primaryAllTokens.any { it in chapterFamilyTokens })
            val primaryIsZeroBasedIdx = primaryAllTokens.any { it in indexTokens }
            val targetLevelLong = newNum.toLong()

            if (isPrimaryLevel && targetLevelLong >= 0L) {
                for (c in candidates) {
                    val cType = c.valueType.lowercase(Locale.US)
                    val cDisplay = decodeDisplayKey(c.keyPath)
                    val cTokens = tokenize(cDisplay).toSet()
                    val cSeries = detectSeriesInfo(cDisplay)
                    val cNum = c.value.trim().toDoubleOrNull()

                    // 2a. Mark tutorial complete when jumping past Level 1
                    if (targetLevelLong >= 2L && cTokens.contains("tutorial") &&
                        cTokens.none { it in setOf("step", "index", "count") }
                    ) {
                        val isFalseFlag = c.value.trim().equals("false", true) || c.value.trim() == "0"
                        if (isFalseFlag && (cType == "boolean" || cType in setOf("int", "long", "number"))) {
                            val proposed = formatBoolForTargetType(true, cType)
                            addChange(
                                candidate = c,
                                proposed = proposed,
                                reason = "Marks tutorial complete so the game doesn't lock you in the Level 1 tutorial.",
                                recommended = true
                            )
                        }
                        continue
                    }

                    // 2b. Per-level unlock/completion keys (e.g., level_1_unlocked .. level_N_unlocked)
                    if (cSeries != null && !isPrimaryChapter && targetLevelLong >= 1L) {
                        val isUnlockSeries = cTokens.any { it in setOf("unlocked", "unlock") }
                        val isCompleteSeries = cTokens.any { it in setOf("completed", "complete", "cleared", "won", "played", "passed", "beaten") }
                        val inRange = when {
                            isUnlockSeries -> cSeries.index in 1L..targetLevelLong
                            isCompleteSeries -> if (isPrimaryMax) cSeries.index in 1L..targetLevelLong else cSeries.index in 1L until targetLevelLong
                            else -> false
                        }
                        if (inRange && cTokens.any { it in levelBaseTokens }) {
                            val isZeroOrFalse = c.value.trim() == "0" || c.value.trim().equals("false", true)
                            if (isZeroOrFalse && (cType == "boolean" || cType in setOf("int", "long", "number"))) {
                                val proposed = formatBoolForTargetType(true, cType)
                                addChange(
                                    candidate = c,
                                    proposed = proposed,
                                    reason = "Marks Level ${cSeries.index} unlocked/completed to stay consistent with Level $targetLevelLong.",
                                    recommended = true,
                                    isSeriesItem = true
                                )
                            }
                        }
                        continue
                    }

                    // 2c. All scalar level / progression keys across files
                    if (cSeries != null || cNum == null) continue
                    if (cType == "boolean") continue
                    if (cTokens.any { it in xpTokens || it in loopTokens }) continue
                    if (cTokens.any { it in nonLevelPointerTokens && it !in primaryAllTokens }) continue

                    val candIsChapterOnly = cTokens.any { it in chapterFamilyTokens } &&
                        cTokens.none { it in setOf("level", "lvl", "lev", "stage", "mission", "wave", "floor") }
                    if (isPrimaryChapter != candIsChapterOnly) continue

                    val hasLevelToken = cTokens.any { it in levelBaseTokens } || cTokens.any { it in chapterFamilyTokens }
                    val cExp = if (hasLevelToken) getExplanation(c) else continue
                    if (cExp.category != ValueCategory.PROGRESSION || cExp.risk == RiskLevel.HIGH || cExp.isTimestamp || cExp.isPlaytime) {
                        continue
                    }

                    val candIsMax = cTokens.any { it in maxLevelModifiers }
                    val candIsCompletedCount = cTokens.any { it in completedCounterTokens } && !candIsMax
                    val candIsZeroBasedIdx = cTokens.any { it in indexTokens }

                    when {
                        candIsCompletedCount -> {
                            val targetCompleted = if (isPrimaryMax) targetLevelLong.toDouble() else (targetLevelLong - 1L).coerceAtLeast(0L).toDouble()
                            if (cNum < targetCompleted) {
                                val proposed = formatNumberForTargetType(targetCompleted, cType)
                                addChange(
                                    candidate = c,
                                    proposed = proposed,
                                    reason = "Updates completed-levels counter (${c.value} → $proposed) to match Level $targetLevelLong.",
                                    recommended = true
                                )
                            }
                        }
                        candIsMax -> {
                            if (isPrimaryMax || cNum < newNum) {
                                val proposed = formatNumberForTargetType(newNum, cType)
                                addChange(
                                    candidate = c,
                                    proposed = proposed,
                                    reason = "Syncs max/unlocked level cap (${c.value} → $proposed) so the game accepts Level $targetLevelLong.",
                                    recommended = true
                                )
                            }
                        }
                        else -> {
                            val adjustedTarget = when {
                                !primaryIsZeroBasedIdx && candIsZeroBasedIdx && oldNum != null && cNum == oldNum - 1.0 && newNum >= 1.0 ->
                                    (newNum - 1.0).coerceAtLeast(0.0)
                                primaryIsZeroBasedIdx && !candIsZeroBasedIdx && oldNum != null && cNum == oldNum + 1.0 ->
                                    newNum + 1.0
                                else -> newNum
                            }
                            if (!isPrimaryMax || cNum < adjustedTarget) {
                                val proposed = formatNumberForTargetType(adjustedTarget, cType)
                                addChange(
                                    candidate = c,
                                    proposed = proposed,
                                    reason = "Auto-syncs related level value (${c.value} → $proposed) so all level keys stay matched.",
                                    recommended = true
                                )
                            }
                        }
                    }
                }
            } else if (isPrimaryXp) {
                for (c in candidates) {
                    val cType = c.valueType.lowercase(Locale.US)
                    if (cType == "boolean") continue
                    val cNum = c.value.trim().toDoubleOrNull() ?: continue
                    val cDisplay = decodeDisplayKey(c.keyPath)
                    val cTokens = tokenize(cDisplay).toSet()
                    if (cTokens.none { it in xpTokens }) continue
                    if (cTokens.any { it in setOf("max", "need", "needed", "next", "req", "required", "cost", "price", "spent", "mult", "multiplier", "bonus", "rate") }) continue
                    val cExp = getExplanation(c)
                    if (cExp.risk == RiskLevel.HIGH || cExp.isTimestamp || cExp.isPlaytime) continue

                    val isLifetime = cTokens.any { it in lifetimeCurrencyModifiers }
                    val targetXp = if (isLifetime && oldNum != null && newNum > oldNum) {
                        maxOf(cNum + (newNum - oldNum), newNum)
                    } else if (isLifetime && cNum >= newNum) {
                        continue
                    } else {
                        newNum
                    }
                    val proposed = formatNumberForTargetType(targetXp, cType)
                    addChange(
                        candidate = c,
                        proposed = proposed,
                        reason = "Auto-syncs related XP key (${c.value} → $proposed).",
                        recommended = true
                    )
                }
            } else if (isPrimaryLoop) {
                for (c in candidates) {
                    val cType = c.valueType.lowercase(Locale.US)
                    if (cType == "boolean") continue
                    if (c.value.trim().toDoubleOrNull() == null) continue
                    val cDisplay = decodeDisplayKey(c.keyPath)
                    val cTokens = tokenize(cDisplay).toSet()
                    if (cTokens.none { it in loopTokens }) continue
                    if (cTokens.any { it in nonLevelPointerTokens && it !in primaryAllTokens }) continue
                    val cExp = getExplanation(c)
                    if (cExp.risk == RiskLevel.HIGH || cExp.isTimestamp || cExp.isPlaytime) continue

                    val proposed = formatNumberForTargetType(newNum, cType)
                    addChange(
                        candidate = c,
                        proposed = proposed,
                        reason = "Auto-syncs related prestige/loop key (${c.value} → $proposed).",
                        recommended = true
                    )
                }
            } else if (isPrimaryPerLevel) {
                val lvlIdx = primaryExplanation.seriesIndex
                val setTruthy = newNum >= 1.0
                if (lvlIdx != null && lvlIdx >= 1L && setTruthy) {
                    for (c in candidates) {
                        val cType = c.valueType.lowercase(Locale.US)
                        val cDisplay = decodeDisplayKey(c.keyPath)
                        val cTokens = tokenize(cDisplay).toSet()
                        val cSeries = detectSeriesInfo(cDisplay)
                        val cNum = c.value.trim().toDoubleOrNull()

                        if (cSeries == null && cNum != null && cType != "boolean" &&
                            cTokens.any { it in levelBaseTokens } &&
                            cTokens.none { it in xpTokens || it in loopTokens || it in nonLevelPointerTokens } &&
                            cNum < lvlIdx.toDouble()
                        ) {
                            val cExp = getExplanation(c)
                            if (cExp.category != ValueCategory.PROGRESSION || cExp.risk == RiskLevel.HIGH) continue
                            val isMaxKey = cTokens.any { it in maxLevelModifiers }
                            val proposed = formatNumberForTargetType(lvlIdx.toDouble(), cType)
                            addChange(
                                candidate = c,
                                proposed = proposed,
                                reason = if (isMaxKey) {
                                    "Raises max/unlocked level to $lvlIdx so Level $lvlIdx is reachable."
                                } else {
                                    "Jumps active level to $lvlIdx to match this per-level key."
                                },
                                recommended = true
                            )
                        }
                    }
                }
            }
        }

        // ---- Rule 3: Spendable Currency -> Sibling Wallet Keys, Caps & Lifetime Totals ----
        if (primaryExplanation.category == ValueCategory.CURRENCY &&
            newNum != null &&
            primaryAllTokens.none { it in historyModifierTokens || it in lowerIsBetterTokens }
        ) {
            val primaryCurrencyRoots = primaryAllTokens
                .filter { it in currencyTokens }
                .map { normalizeSingular(it) }
                .toSet()

            if (primaryCurrencyRoots.isNotEmpty()) {
                val delta = if (oldNum != null) newNum - oldNum else 0.0
                val skipCurrencyModifiers = setOf(
                    "spent", "spend", "used", "cost", "price", "lost", "per", "rate",
                    "mult", "multiplier", "bonus", "reward", "drop", "income", "min", "req", "required", "need"
                )
                for (c in candidates) {
                    val cType = c.valueType.lowercase(Locale.US)
                    if (cType == "boolean") continue
                    val cNum = c.value.trim().toDoubleOrNull() ?: continue
                    val cDisplay = decodeDisplayKey(c.keyPath)
                    val cTokens = tokenize(cDisplay).toSet()
                    if (cTokens.any { it in skipCurrencyModifiers }) continue

                    val cRoots = cTokens.filter { it in currencyTokens }.map { normalizeSingular(it) }.toSet()
                    if (cRoots.none { it in primaryCurrencyRoots }) continue

                    val cExp = getExplanation(c)
                    if (cExp.category != ValueCategory.CURRENCY || cExp.risk == RiskLevel.HIGH || cExp.isTimestamp) continue

                    val isLifetime = cTokens.any { it in lifetimeCurrencyModifiers }
                    val isCap = cTokens.any { it in setOf("max", "cap", "limit") }

                    when {
                        isLifetime -> {
                            if (delta > 0.0 && cNum < newNum) {
                                val targetTotal = maxOf(cNum + delta, newNum)
                                val proposed = formatNumberForTargetType(targetTotal, cType)
                                addChange(
                                    candidate = c,
                                    proposed = proposed,
                                    reason = "Raises lifetime/earned total (${c.value} → $proposed) so balance sanity checks pass.",
                                    recommended = true
                                )
                            }
                        }
                        isCap -> {
                            if (cNum < newNum) {
                                val proposed = formatNumberForTargetType(newNum, cType)
                                addChange(
                                    candidate = c,
                                    proposed = proposed,
                                    reason = "Raises currency cap (${c.value} → $proposed) so the game doesn't clamp your balance.",
                                    recommended = true
                                )
                            }
                        }
                        else -> {
                            val proposed = formatNumberForTargetType(newNum, cType)
                            addChange(
                                candidate = c,
                                proposed = proposed,
                                reason = "Auto-syncs related currency key (${c.value} → $proposed).",
                                recommended = true
                            )
                        }
                    }
                }
            }
        }

        // ---- Rule 4: Stats / Energy / Lives / HP -> Sibling Stat Keys & Max Caps ----
        val statSyncTokens = energyCapBaseTokens + setOf(
            "attack", "atk", "damage", "dmg", "defense", "def", "armor", "shield",
            "power", "strength", "str", "speed", "spd", "agility", "agi", "crit", "luck", "ammo"
        )
        if (newNum != null &&
            !primaryExplanation.isTimestamp &&
            !primaryExplanation.isPlaytime &&
            primaryAllTokens.any { it in statSyncTokens } &&
            primaryAllTokens.none { it in setOf("timer", "refill", "recharge", "time", "cooldown", "cost", "price") }
        ) {
            val primaryResRoots = primaryAllTokens
                .filter { it in statSyncTokens }
                .map { normalizeSingular(it) }
                .toSet()
            val primaryIsCap = primaryAllTokens.any { it in setOf("max", "cap", "limit") }
            val skipStatTokens = setOf(
                "timer", "refill", "recharge", "time", "cooldown", "cost", "price",
                "spent", "used", "drain", "decay", "mult", "multiplier", "bonus", "enemy", "boss", "npc"
            )

            for (c in candidates) {
                val cType = c.valueType.lowercase(Locale.US)
                if (cType == "boolean") continue
                val cNum = c.value.trim().toDoubleOrNull() ?: continue
                val cTokens = tokenize(decodeDisplayKey(c.keyPath)).toSet()
                if (cTokens.any { it in skipStatTokens && it !in primaryAllTokens }) continue
                val cRoots = cTokens.filter { it in statSyncTokens }.map { normalizeSingular(it) }.toSet()
                if (cRoots.none { it in primaryResRoots }) continue

                val cExp = getExplanation(c)
                if (cExp.risk == RiskLevel.HIGH || cExp.isTimestamp || cExp.isPlaytime) continue

                val candIsCap = cTokens.any { it in setOf("max", "cap", "limit") }
                if (candIsCap) {
                    if (primaryIsCap || cNum < newNum) {
                        val proposed = formatNumberForTargetType(newNum, cType)
                        addChange(
                            candidate = c,
                            proposed = proposed,
                            reason = "Raises max cap (${c.value} → $proposed) so the game doesn't clamp it back down.",
                            recommended = true
                        )
                    }
                } else if (!primaryIsCap || cNum < newNum) {
                    val proposed = formatNumberForTargetType(newNum, cType)
                    addChange(
                        candidate = c,
                        proposed = proposed,
                        reason = "Auto-syncs related stat key (${c.value} → $proposed).",
                        recommended = true
                    )
                }
            }
        }

        // ---- Rule 5: Score / High Score Auto-Sync ----
        if (primaryExplanation.category == ValueCategory.SCORE && newNum != null) {
            val scoreTokens = setOf("score", "highscore", "bestscore", "topscore", "points", "record")
            val skipScoreTokens = setOf("min", "target", "goal", "req", "required", "mult", "multiplier", "bonus", "cost", "price")
            for (c in candidates) {
                val cType = c.valueType.lowercase(Locale.US)
                if (cType == "boolean") continue
                val cNum = c.value.trim().toDoubleOrNull() ?: continue
                val cTokens = tokenize(decodeDisplayKey(c.keyPath)).toSet()
                if (cTokens.none { it in scoreTokens }) continue
                if (cTokens.any { it in skipScoreTokens }) continue
                val cExp = getExplanation(c)
                if (cExp.category != ValueCategory.SCORE || cExp.risk == RiskLevel.HIGH) continue

                val isHighCap = cTokens.any { it in setOf("high", "best", "top", "max", "record") }
                if (!isHighCap || cNum < newNum) {
                    val proposed = formatNumberForTargetType(newNum, cType)
                    addChange(
                        candidate = c,
                        proposed = proposed,
                        reason = if (isHighCap) {
                            "Raises high score record (${c.value} → $proposed) to match."
                        } else {
                            "Auto-syncs related score key (${c.value} → $proposed)."
                        },
                        recommended = true
                    )
                }
            }
        }

        // ---- Rule 6: Ad-Free / VIP / Pro Unlock Sibling Flags ----
        val primaryCompact = primaryAllTokens.joinToString("")
        val primaryIsAdToggle = primaryExplanation.category == ValueCategory.UNLOCK &&
            (primaryCompact.contains("ads") || primaryCompact.contains("adfree"))
        val primaryIsVipToggle = primaryExplanation.category == ValueCategory.UNLOCK &&
            !primaryIsAdToggle &&
            primaryAllTokens.any { it in setOf("vip", "pro", "premium", "full", "plus", "supporter", "founder") }

        if (primaryIsAdToggle || primaryIsVipToggle) {
            val newTruthy = parseTruthyValue(newTrim)
            if (newTruthy != null) {
                val desiredPositive = if (primaryExplanation.isInvertedToggle) !newTruthy else newTruthy
                for (c in candidates) {
                    val cType = c.valueType.lowercase(Locale.US)
                    if (cType != "boolean" && !(cType in setOf("int", "long", "number") && c.value.trim() in setOf("0", "1"))) {
                        continue
                    }
                    val cDisplay = decodeDisplayKey(c.keyPath)
                    val cTokens = tokenize(cDisplay).toSet()
                    val cCompact = cTokens.joinToString("")

                    val matchesGroup = if (primaryIsAdToggle) {
                        cCompact.contains("noads") || cCompact.contains("removeads") ||
                            cCompact.contains("adfree") || cCompact.contains("adsdisabled") ||
                            cCompact.contains("adsenabled") || cCompact.contains("showads") ||
                            cCompact.contains("enableads")
                    } else {
                        cTokens.any { it in setOf("vip", "pro", "premium", "supporter", "founder") } &&
                            cTokens.none { it in setOf("level", "tier", "points", "xp", "days", "time", "expire", "expiry") }
                    }
                    if (!matchesGroup) continue

                    val candInverted = isInvertedToggleKey(cTokens, cCompact)
                    val desired = if (candInverted) !desiredPositive else desiredPositive
                    val proposed = formatBoolForTargetType(desired, cType)
                    addChange(
                        candidate = c,
                        proposed = proposed,
                        reason = if (primaryIsAdToggle && desiredPositive) {
                            "Syncs companion ad flag so ads remain disabled."
                        } else {
                            "Auto-syncs companion unlock flag to match your change."
                        },
                        recommended = true
                    )
                }
            }
        }

        val sortedSeries = seriesChanges
            .sortedWith { a, b -> naturalCompare(a.displayKey, b.displayKey) }
            .take((80 - scalarChanges.size).coerceAtLeast(0))

        return (scalarChanges.take(50) + sortedSeries)
    }
    private fun extractLeafName(entry: SaveEntry): String {
        val decoded = decodeDisplayKey(entry.keyPath)
        val afterSep = decoded.substringAfterLast(SaveValueEngine.EMBEDDED_JSON_SEP, decoded)
        return afterSep.substringAfterLast('.')
    }

    private fun isLikelySdkOrChecksum(entry: SaveEntry): Boolean {
        val pathLower = entry.relativePath.lowercase(Locale.US)
        val keyLower = decodeDisplayKey(entry.keyPath).lowercase(Locale.US)
        if (sdkPathMarkers.any { pathLower.contains(it) }) return true
        if (sdkKeyPrefixes.any { keyLower.startsWith(it) }) return true
        val tokens = tokenize(keyLower)
        if (tokens.any { it in checksumTokens || it in authIdTokens }) return true
        return false
    }

    private fun areTypesCompatible(t1: String, t2: String): Boolean {
        val numericTypes = setOf("int", "long", "float", "number")
        return when {
            t1 == t2 -> true
            t1 in numericTypes && t2 in numericTypes -> true
            else -> false
        }
    }

    private fun valuesMatch(oldTrim: String, oldNum: Double?, candTrim: String): Boolean {
        if (oldTrim == candTrim) return true
        if (oldNum != null) {
            val candNum = candTrim.toDoubleOrNull()
            if (candNum != null && abs(oldNum - candNum) < 1e-6) return true
        }
        return false
    }

    private fun formatValueForTargetType(rawTrim: String, parsedNum: Double?, targetType: String): String {
        return when (targetType) {
            "int", "long", "float", "number" -> {
                if (parsedNum != null) formatNumberForTargetType(parsedNum, targetType) else rawTrim
            }
            "boolean" -> {
                parseTruthyValue(rawTrim)?.toString() ?: rawTrim
            }
            else -> rawTrim
        }
    }

    private fun formatNumberForTargetType(num: Double, targetType: String): String {
        return when (targetType) {
            "int" -> num.toLong().coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toString()
            "long" -> num.toLong().toString()
            "float" -> {
                if (num % 1.0 == 0.0) String.format(Locale.US, "%.1f", num)
                else String.format(Locale.US, "%.2f", num)
            }
            "number" -> {
                if (num % 1.0 == 0.0) num.toLong().toString()
                else String.format(Locale.US, "%.2f", num)
            }
            else -> {
                if (num % 1.0 == 0.0) num.toLong().toString()
                else String.format(Locale.US, "%.2f", num)
            }
        }
    }

    private fun formatBoolForTargetType(flag: Boolean, targetType: String): String {
        return when (targetType) {
            "boolean" -> flag.toString()
            "float" -> if (flag) "1.0" else "0.0"
            else -> if (flag) "1" else "0"
        }
    }

    private fun parseTruthyValue(trimmed: String): Boolean? {
        return when (trimmed.lowercase(Locale.US)) {
            "true" -> true
            "false" -> false
            else -> trimmed.toDoubleOrNull()?.let { it != 0.0 }
        }
    }

    private fun normalizeSingular(word: String): String {
        return when {
            word == "lives" -> "life"
            word.endsWith("ies") && word.length > 4 -> word.dropLast(3) + "y"
            word.endsWith("s") && word.length > 3 && !word.endsWith("ss") -> word.dropLast(1)
            else -> word
        }
    }

    // ---- Bulk Copy / Paste / Multi-String Editing Helpers ----

    fun formatEntriesAsText(entries: List<SaveEntry>): String {
        return entries
            .sortedWith { a, b -> naturalCompare(a.keyPath, b.keyPath) }
            .joinToString("\n") { "${it.keyPath}=${it.value.replace("\n", "\\n")}" }
    }

    data class SetAllOutcome(
        val updatedText: String,
        val changedLines: Int,
        val skippedProtected: Int
    )

    fun setAllValuesInText(
        text: String,
        newValue: String,
        existingInFile: Map<String, SaveEntry> = emptyMap()
    ): SetAllOutcome {
        var changed = 0
        var skipped = 0
        val out = text.lines().joinToString("\n") { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("//")) {
                line
            } else {
                val parsed = parseSingleBulkLine(line)
                if (parsed == null) {
                    line
                } else {
                    val key = parsed.key.trim()
                    val curValTrim = parsed.value.trim()
                    val looksLikeJsonBlob = StringCodec.isEncodedBlob(curValTrim)

                    val existing = existingInFile[key]
                    val targetType = (existing?.valueType ?: parsed.explicitType)?.lowercase(Locale.US)
                    val typeCompatible = targetType == null || validateValueForType(targetType, newValue) == null

                    if (looksLikeJsonBlob || !typeCompatible) {
                        skipped++
                        line
                    } else {
                        changed++
                        "$key=$newValue"
                    }
                }
            }
        }
        return SetAllOutcome(updatedText = out, changedLines = changed, skippedProtected = skipped)
    }

    fun applyRangeToText(
        currentText: String,
        prefix: String,
        suffix: String,
        start: Int,
        end: Int,
        value: String
    ): String {
        val lo = minOf(start, end)
        val hi = maxOf(start, end).coerceAtMost(lo + 499) // Guard against accidental 1..1000000 freeze
        val ordered = LinkedHashMap<String, String>()
        val passthrough = mutableListOf<String>()

        for (line in currentText.lines()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val parsed = parseSingleBulkLine(line)
            if (parsed != null) {
                ordered[parsed.key] = parsed.value
            } else {
                passthrough += line
            }
        }

        for (i in lo..hi) {
            ordered["$prefix$i$suffix"] = value
        }

        val sortedKeys = ordered.keys.sortedWith(::naturalCompare)
        val out = mutableListOf<String>()
        out += passthrough
        for (k in sortedKeys) {
            out += "$k=${ordered[k].orEmpty()}"
        }
        return out.joinToString("\n")
    }

    fun parseBulkEditorText(
        text: String,
        existingInFile: Map<String, SaveEntry>,
        defaultNewKeyType: String
    ): BulkParseResult {
        val mutationsByKey = LinkedHashMap<String, BatchEntryMutation>()
        val previewLines = mutableListOf<String>()
        val errors = mutableListOf<String>()
        var updatedCount = 0
        var addedCount = 0
        var unchangedCount = 0

        val lines = text.lines()
        for ((idx, rawLine) in lines.withIndex()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("//")) continue

            val parsed = parseSingleBulkLine(rawLine)
            if (parsed == null) {
                errors += "Line ${idx + 1}: expected `key=value` (got \"${trimmed.take(36)}\")"
                continue
            }

            val key = parsed.key.trim()
            if (key.isEmpty()) {
                errors += "Line ${idx + 1}: empty key name before `=`"
                continue
            }

            val existing = existingInFile[key]
            val targetType = existing?.valueType ?: parsed.explicitType ?: defaultNewKeyType
            val decodedValue = if (targetType.equals("string", ignoreCase = true)) {
                parsed.value.replace("\\n", "\n")
            } else {
                parsed.value.trim()
            }

            val err = validateValueForType(targetType.lowercase(Locale.US), decodedValue)
            if (err != null) {
                errors += "Line ${idx + 1} ($key): $err"
                continue
            }

            if (existing != null) {
                if (existing.value == decodedValue) {
                    unchangedCount++
                } else {
                    val prev = mutationsByKey.put(
                        key,
                        BatchEntryMutation(
                            keyPath = key,
                            valueType = existing.valueType,
                            newValue = decodedValue,
                            isNewKey = false
                        )
                    )
                    if (prev == null) updatedCount++
                    if (previewLines.size < 8) {
                        previewLines += "• $key: ${existing.value} → $decodedValue"
                    }
                }
            } else {
                val prev = mutationsByKey.put(
                    key,
                    BatchEntryMutation(
                        keyPath = key,
                        valueType = targetType,
                        newValue = decodedValue,
                        isNewKey = true
                    )
                )
                if (prev == null) addedCount++
                if (previewLines.size < 8) {
                    previewLines += "+ NEW $key = $decodedValue ($targetType)"
                }
            }
        }

        return BulkParseResult(
            mutations = mutationsByKey.values.toList(),
            updatedCount = updatedCount,
            addedCount = addedCount,
            unchangedCount = unchangedCount,
            previewLines = previewLines,
            errors = errors
        )
    }

    private data class ParsedBulkLine(
        val key: String,
        val value: String,
        val explicitType: String? = null
    )

    private fun parseSingleBulkLine(rawLine: String): ParsedBulkLine? {
        val trimmed = rawLine.trim()
        if (trimmed.isEmpty()) return null

        // Support pasted Android SharedPreferences XML tags like <int name="level_played_15" value="1" />
        xmlAttrTagRegex.find(trimmed)?.let { m ->
            return ParsedBulkLine(
                key = m.groupValues[2],
                value = m.groupValues[3],
                explicitType = m.groupValues[1]
            )
        }
        xmlStringTagRegex.find(trimmed)?.let { m ->
            return ParsedBulkLine(
                key = m.groupValues[1],
                value = m.groupValues[2],
                explicitType = "string"
            )
        }

        val eqIdx = rawLine.indexOf('=')
        if (eqIdx > 0) {
            return ParsedBulkLine(
                key = rawLine.substring(0, eqIdx).trim(),
                value = rawLine.substring(eqIdx + 1)
            )
        }

        val colonIdx = rawLine.indexOf(':')
        if (colonIdx > 0) {
            return ParsedBulkLine(
                key = rawLine.substring(0, colonIdx).trim(),
                value = rawLine.substring(colonIdx + 1).trimStart()
            )
        }

        return null
    }

    fun validateValueForType(type: String, rawValue: String): String? {
        val trimmed = rawValue.trim()
        return when (type) {
            "int" -> {
                if (trimmed.toIntOrNull() != null) null
                else if (trimmed.toLongOrNull() != null) "Outside 32-bit Int range (-2,147,483,648 to 2,147,483,647)."
                else "Must be a whole number (no decimals or letters) for <int>."
            }
            "long" -> {
                if (trimmed.toLongOrNull() != null) null
                else "Must be a 64-bit whole number for <long>."
            }
            "float" -> {
                val f = trimmed.toFloatOrNull()
                if (f != null && f.isFinite()) null
                else "Must be a valid decimal number (like 1.5 or 100.0) for <float>."
            }
            "number" -> {
                val d = trimmed.toDoubleOrNull()
                if (d != null && d.isFinite()) null
                else "Must be a valid JSON number (like 500 or 2.5)."
            }
            "boolean" -> {
                if (trimmed.lowercase(Locale.US).toBooleanStrictOrNull() != null) null
                else "Must be either `true` or `false`."
            }
            else -> null
        }
    }

    fun detectSeriesInfo(displayKey: String): SeriesInfo? {
        trailingSepNumRegex.matchEntire(displayKey)?.let { m ->
            val prefix = m.groupValues[1]
            val idxStr = m.groupValues[2]
            val idx = idxStr.toLongOrNull() ?: return null
            return SeriesInfo(
                pattern = "${prefix}*",
                prefix = prefix,
                suffix = "",
                index = idx,
                indexText = idxStr
            )
        }
        middleSepNumRegex.matchEntire(displayKey)?.let { m ->
            val prefix = m.groupValues[1]
            val idxStr = m.groupValues[2]
            val suffix = m.groupValues[3]
            val idx = idxStr.toLongOrNull() ?: return null
            return SeriesInfo(
                pattern = "${prefix}*${suffix}",
                prefix = prefix,
                suffix = suffix,
                index = idx,
                indexText = idxStr
            )
        }
        compactIndexedRegex.matchEntire(displayKey)?.let { m ->
            val prefix = m.groupValues[1]
            val idxStr = m.groupValues[2]
            val idx = idxStr.toLongOrNull() ?: return null
            return SeriesInfo(
                pattern = "${prefix}*",
                prefix = prefix,
                suffix = "",
                index = idx,
                indexText = idxStr
            )
        }
        return null
    }

    /**
     * Natural human sort so level_played_2 comes before level_played_10 (instead of 1, 10, 11, 12, 149, 2).
     */
    fun naturalCompare(a: String, b: String): Int {
        var i = 0
        var j = 0
        val na = a.length
        val nb = b.length

        while (i < na && j < nb) {
            val ca = a[i]
            val cb = b[j]

            if (ca.isDigit() && cb.isDigit()) {
                val startA = i
                while (i < na && a[i].isDigit()) i++
                val startB = j
                while (j < nb && b[j].isDigit()) j++

                val numA = a.substring(startA, i).trimStart('0').ifEmpty { "0" }
                val numB = b.substring(startB, j).trimStart('0').ifEmpty { "0" }

                if (numA.length != numB.length) return numA.length.compareTo(numB.length)
                val cmp = numA.compareTo(numB)
                if (cmp != 0) return cmp
                // Tie-break by original digit length (e.g. 01 vs 1)
                val rawLenCmp = (i - startA).compareTo(j - startB)
                if (rawLenCmp != 0) return rawLenCmp
            } else {
                val la = ca.lowercaseChar()
                val lb = cb.lowercaseChar()
                if (la != lb) return la.compareTo(lb)
                i++
                j++
            }
        }
        return (na - i).compareTo(nb - j)
    }

    // ---- Playtime Detection & Conversion Helpers ----

    private fun isPlaytimeKey(entry: SaveEntry, tokens: Set<String>, compactKey: String): Boolean {
        val type = entry.valueType.lowercase(Locale.US)
        if (type == "boolean") return false

        // Explicit compound playtime keys
        if (tokens.any { it in playtimeDirectTokens }) return true
        if (compactKey.contains("playtime") || compactKey.contains("timeplayed") ||
            compactKey.contains("timespent") || compactKey.contains("totaltime") ||
            compactKey.contains("sessiontime") || compactKey.contains("gametime") ||
            compactKey.contains("elapsedtime") || compactKey.contains("ingametime") ||
            compactKey.contains("playduration") || compactKey.contains("survivaltime")
        ) return true

        // Combination of play/game/session/total/active + time/sec/min/hr
        val hasTimeOrUnit = tokens.contains("time") || tokens.any { it in playtimeUnitHintTokens }
        val hasPlayContext = tokens.any {
            it in setOf("play", "played", "playing", "session", "game", "ingame", "total", "active", "run", "match", "survival", "elapsed", "spent")
        }
        val isClockOrCooldown = tokens.any {
            it in setOf("last", "next", "expire", "expires", "expiry", "cooldown", "refill", "recharge", "daily", "timestamp", "epoch", "date", "created", "updated", "login", "claim")
        }
        if (hasTimeOrUnit && hasPlayContext && !isClockOrCooldown) return true

        // String formatted strictly as HH:MM:SS or Dd HH:MM:SS
        if (type == "string" && hmsRegex.matches(entry.value.trim()) && !isClockOrCooldown) return true

        return false
    }

    fun inferPlaytimeUnit(entry: SaveEntry): PlaytimeUnit {
        val tokens = tokenize(decodeDisplayKey(entry.keyPath))
        return inferPlaytimeUnit(entry, tokens.toSet(), tokens.joinToString(""))
    }

    private fun inferPlaytimeUnit(entry: SaveEntry, tokens: Set<String>, compactKey: String): PlaytimeUnit {
        val type = entry.valueType.lowercase(Locale.US)
        val trimmed = entry.value.trim()
        if (type == "string" && hmsRegex.matches(trimmed)) {
            return PlaytimeUnit.HMS_STRING
        }
        return when {
            tokens.any { it in setOf("ms", "millis", "millisecond", "milliseconds") } || compactKey.endsWith("ms") ->
                PlaytimeUnit.MILLISECONDS
            tokens.any { it in setOf("min", "mins", "minute", "minutes") } ->
                PlaytimeUnit.MINUTES
            tokens.any { it in setOf("hr", "hrs", "hour", "hours") } ->
                PlaytimeUnit.HOURS
            tokens.any { it in setOf("sec", "secs", "second", "seconds") } ->
                PlaytimeUnit.SECONDS
            else -> {
                val num = trimmed.toDoubleOrNull()
                // Large whole numbers (> 5,000,000, i.e. >57 days in seconds) are almost always milliseconds
                if (num != null && num >= 5_000_000.0 && type in setOf("long", "int", "number")) {
                    PlaytimeUnit.MILLISECONDS
                } else {
                    PlaytimeUnit.SECONDS
                }
            }
        }
    }

    fun parsePlaytimeToSeconds(rawValue: String, unit: PlaytimeUnit): Double? {
        val trimmed = rawValue.trim()
        if (trimmed.isEmpty()) return null
        if (unit == PlaytimeUnit.HMS_STRING) {
            val m = hmsRegex.matchEntire(trimmed) ?: return trimmed.toDoubleOrNull()
            val d = m.groupValues[1].toLongOrNull() ?: 0L
            val p1 = m.groupValues[2].toLongOrNull() ?: 0L
            val p2 = m.groupValues[3].toLongOrNull() ?: 0L
            val p3 = m.groupValues[4].toLongOrNull()
            return if (p3 != null) {
                (((d * 24L + p1) * 60L + p2) * 60L + p3).toDouble()
            } else {
                (((d * 24L * 60L) + p1) * 60L + p2).toDouble()
            }
        }
        val num = trimmed.toDoubleOrNull() ?: return null
        return when (unit) {
            PlaytimeUnit.SECONDS -> num
            PlaytimeUnit.MILLISECONDS -> num / 1000.0
            PlaytimeUnit.MINUTES -> num * 60.0
            PlaytimeUnit.HOURS -> num * 3600.0
            PlaytimeUnit.HMS_STRING -> num
        }
    }

    fun formatSecondsToRawValue(totalSeconds: Double, unit: PlaytimeUnit, valueType: String): String {
        val clamped = totalSeconds.coerceAtLeast(0.0)
        val type = valueType.lowercase(Locale.US)
        if (unit == PlaytimeUnit.HMS_STRING) {
            val whole = clamped.toLong()
            val hrs = whole / 3600L
            val mins = (whole % 3600L) / 60L
            val secs = whole % 60L
            return String.format(Locale.US, "%02d:%02d:%02d", hrs, mins, secs)
        }
        val converted = when (unit) {
            PlaytimeUnit.SECONDS -> clamped
            PlaytimeUnit.MILLISECONDS -> clamped * 1000.0
            PlaytimeUnit.MINUTES -> clamped / 60.0
            PlaytimeUnit.HOURS -> clamped / 3600.0
            PlaytimeUnit.HMS_STRING -> clamped
        }
        return when (type) {
            "int" -> converted.toLong().coerceIn(0L, Int.MAX_VALUE.toLong()).toString()
            "long" -> converted.toLong().coerceAtLeast(0L).toString()
            "float" -> {
                if (converted % 1.0 == 0.0) String.format(Locale.US, "%.1f", converted)
                else String.format(Locale.US, "%.2f", converted)
            }
            "number" -> {
                if (converted % 1.0 == 0.0) converted.toLong().toString()
                else String.format(Locale.US, "%.2f", converted)
            }
            else -> {
                if (converted % 1.0 == 0.0) converted.toLong().toString()
                else String.format(Locale.US, "%.2f", converted)
            }
        }
    }

    fun secondsToParts(totalSeconds: Double): DurationParts {
        val whole = totalSeconds.coerceAtLeast(0.0).toLong()
        val days = whole / 86_400L
        val hours = (whole % 86_400L) / 3_600L
        val minutes = (whole % 3_600L) / 60L
        val seconds = whole % 60L
        return DurationParts(days, hours, minutes, seconds)
    }

    fun partsToSeconds(days: Long, hours: Long, minutes: Long, seconds: Long): Double {
        val total = (days.coerceAtLeast(0L) * 86_400L) +
            (hours.coerceAtLeast(0L) * 3_600L) +
            (minutes.coerceAtLeast(0L) * 60L) +
            seconds.coerceAtLeast(0L)
        return total.toDouble()
    }

    fun formatDurationHuman(totalSeconds: Double): String {
        val p = secondsToParts(totalSeconds)
        val parts = mutableListOf<String>()
        if (p.days > 0L) parts += "${p.days}d"
        if (p.hours > 0L || p.days > 0L) parts += "${p.hours}h"
        if (p.minutes > 0L || p.hours > 0L || p.days > 0L) parts += "${p.minutes}m"
        parts += "${p.seconds}s"
        return parts.joinToString(" ")
    }

    fun tryPrettyPrintJson(raw: String): String? {
        val trimmed = raw.trim()
        return when {
            trimmed.startsWith("{") && trimmed.endsWith("}") ->
                runCatching { JSONObject(trimmed).toString(2) }.getOrNull()
            trimmed.startsWith("[") && trimmed.endsWith("]") ->
                runCatching { JSONArray(trimmed).toString(2) }.getOrNull()
            else -> null
        }
    }

    private fun buildNumericEffect(
        explanation: ValueExplanation,
        oldNum: Double,
        newNum: Double,
        deltaStr: String
    ): String {
        val name = explanation.readableName
        val increased = newNum > oldNum
        val isZero = newNum == 0.0

        return when (explanation.category) {
            ValueCategory.CURRENCY -> when {
                isZero -> "Resets your $name to 0."
                increased -> "Raises your $name by $deltaStr so you have more to spend next time you open the game."
                else -> "Reduces your $name by $deltaStr."
            }
            ValueCategory.PROGRESSION -> when {
                explanation.seriesIndex != null -> when {
                    isZero -> "Resets Level ${explanation.seriesIndex}'s stored value ($name) to 0."
                    increased -> "Raises Level ${explanation.seriesIndex}'s stored value ($name) by $deltaStr."
                    else -> "Lowers Level ${explanation.seriesIndex}'s stored value ($name) by $deltaStr."
                }
                isZero -> "Resets $name back to 0 (start of progression)."
                increased -> "Advances $name forward by $deltaStr."
                else -> "Moves $name backward by $deltaStr."
            }
            ValueCategory.UNLOCK -> when {
                newNum == 1.0 && oldNum == 0.0 ->
                    if (explanation.isInvertedToggle) "Switches $name from 0 to 1 (turns this restriction ON)."
                    else "Switches $name from 0 to 1 (typically unlocks or activates it)."
                newNum == 0.0 && oldNum == 1.0 ->
                    if (explanation.isInvertedToggle) "Switches $name from 1 to 0 (turns this restriction OFF)."
                    else "Switches $name from 1 to 0 (typically locks or disables it)."
                else -> "Updates unlock/flag counter $name by $deltaStr."
            }
            ValueCategory.STATS -> when {
                explanation.isLowerBetter && !increased -> "Lowers $name by $deltaStr — typically makes this cooldown/cost faster or cheaper."
                explanation.isLowerBetter && increased -> "Raises $name by $deltaStr — typically makes this cooldown/cost slower or more expensive."
                increased -> "Boosts your $name stat by $deltaStr."
                else -> "Lowers your $name stat by $deltaStr."
            }
            ValueCategory.INVENTORY -> when {
                isZero -> "Empties your $name count to 0."
                increased -> "Adds $deltaStr to your $name inventory count."
                else -> "Removes $deltaStr from your $name inventory count."
            }
            ValueCategory.ENERGY_TIMER -> when {
                isZero -> "Sets $name to 0 (clears a remaining timer or empties energy)."
                increased -> "Increases $name by $deltaStr."
                else -> "Decreases $name by $deltaStr."
            }
            ValueCategory.SCORE -> if (increased) {
                "Raises your recorded $name by $deltaStr."
            } else {
                "Lowers your recorded $name by $deltaStr."
            }
            ValueCategory.SETTINGS -> "Updates the $name setting by $deltaStr when the game restarts."
            else -> if (increased) {
                "Increases \"$name\" by $deltaStr in the save file."
            } else {
                "Decreases \"$name\" by $deltaStr in the save file."
            }
        }
    }

    private fun describeStorageTarget(entry: SaveEntry, displayKey: String, fileCtx: FileScanContext?): String {
        val isUnityPrefs = entry.relativePath.contains("playerprefs", ignoreCase = true)
        val isExternal = entry.relativePath.startsWith("ext:")
        val locTag = if (isExternal) "External Android/data • " else ""
        val formatLabel = locTag + when {
            entry.format == SaveFormat.XML_EMBEDDED_JSON -> "JSON inside XML <string> (${entry.valueType})"
            isUnityPrefs -> "Unity PlayerPrefs XML (<${entry.valueType}>)"
            entry.format == SaveFormat.XML_PREF -> "Android SharedPreferences XML (<${entry.valueType}>)"
            else -> "JSON save field (${entry.valueType})"
        }
        val keyLine = if (displayKey != entry.keyPath) {
            "Key: $displayKey (raw: ${entry.keyPath})"
        } else {
            "Key: ${entry.keyPath}"
        }
        val checksumLine = if (fileCtx != null && fileCtx.checksumKeys.isNotEmpty()) {
            "\nChecksum keys in file: ${fileCtx.checksumKeys.joinToString(", ")}"
        } else ""
        return "File: ${entry.relativePath}\nFormat: $formatLabel\n$keyLine$checksumLine\nOn save: PocketMod saves a local backup, force-stops the game so memory doesn't overwrite your edit, and writes the new value."
    }

    private data class BlobNote(val short: String, val what: String, val how: String, val tip: String)
    private data class Quad(val a: String, val b: String, val c: String, val d: String)

    private fun inspectEncodedString(entry: SaveEntry): BlobNote? {
        if (entry.valueType != "string") return null
        val v = entry.value.trim()
        if (v.length < 6) return null

        if ((v.startsWith("{") && v.endsWith("}")) || (v.startsWith("[") && v.endsWith("]"))) {
            return BlobNote(
                short = "Embedded JSON data inside a string key — unpacked into :: keys or tap Format JSON.",
                what = "This string packs structured JSON data (often multiple game stats, levels, or items) into a single preference key.",
                how = "• Look for unpacked `${entry.keyPath} :: ...` keys in the Saves list for 1-tap editing, or tap 'Format JSON' below to edit the JSON directly.\n• Keep all quotes, commas, and braces valid.",
                tip = "PocketMod warns you before saving if the JSON syntax becomes invalid."
            )
        }

        val codec = StringCodec.detectAndDecode(v)
        if (codec != null) {
            val previewSnippet = codec.decodedText.replace("\n", " ").trim().take(70)
            return if (codec.isJsonObject) {
                BlobNote(
                    short = "${codec.format.label}-encoded JSON (auto-decoded) — edit directly in the Decoded box or via :: keys.",
                    what = "Stores a ${codec.format.label}-encoded JSON save object. Decoded preview: `$previewSnippet`",
                    how = "• Edit individual fields using the unpacked `${entry.keyPath} :: ...` rows in Tab 2, OR edit the plain text directly inside the Auto-Decode panel below — PocketMod re-encodes it back to ${codec.format.label} automatically on save.",
                    tip = "PocketMod automatically preserves ${codec.format.label} encoding when saving."
                )
            } else {
                BlobNote(
                    short = "${codec.format.label}-encoded text (auto-decoded: \"$previewSnippet\").",
                    what = "This string is ${codec.format.label}-encoded text. Decoded value: `$previewSnippet`",
                    how = "• Edit the plain text inside the Auto-Decode panel below — PocketMod automatically re-encodes your edit back into ${codec.format.label} before saving.",
                    tip = "You can also switch formats (Base64, Base64 + Gzip, URL, Hex) inside the Decode panel."
                )
            }
        }

        if (v.length >= 40 && base64LikeRegex.matches(v) && v.length % 4 == 0) {
            return BlobNote(
                short = "Encrypted or binary Base64 blob — cannot decode to plain text automatically.",
                what = "Looks like encrypted or binary serialized data rather than readable Base64/Gzip text. Editing random characters will usually corrupt it.",
                how = "• Only replace this with a known backup string, or inspect related keys using the Shell tab's 'Binary Strings' preset.",
                tip = "Avoid random edits on encrypted blobs."
            )
        }
        return null
    }

    private fun detectTimestampUnit(
        value: String,
        valueType: String,
        tokens: Set<String>,
        compactKey: String
    ): TimestampUnit? {
        if (valueType !in setOf("long", "int", "number", "string")) return null
        val num = value.trim().toLongOrNull() ?: return null
        val timeHint = tokens.any {
            it in setOf("time", "timestamp", "date", "epoch", "login", "claim", "daily", "expire", "expires", "offline", "last", "next", "created", "updated")
        } || compactKey.contains("time") || compactKey.contains("date")

        if (num in 1_420_070_400_000L..2_145_916_800_000L) {
            return TimestampUnit.MILLIS
        }
        if (timeHint && num in 1_420_070_400L..2_145_916_800L) {
            return TimestampUnit.SECONDS
        }
        return null
    }

    private fun formatTimestamp(raw: Long?, unit: TimestampUnit): String {
        if (raw == null) return "unknown date"
        val millis = if (unit == TimestampUnit.SECONDS) raw * 1000L else raw
        return runCatching {
            Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(dateFormatter)
        }.getOrDefault(raw.toString())
    }

    private fun formatDurationShift(diffSeconds: Long): String {
        val s = abs(diffSeconds)
        return when {
            s < 60 -> "$s sec"
            s < 3600 -> "${s / 60} min"
            s < 86400 -> String.format(Locale.US, "%.1f hrs", s / 3600.0)
            else -> String.format(Locale.US, "%.1f days", s / 86400.0)
        }
    }

    private fun isInvertedToggleKey(tokens: Set<String>, compactKey: String): Boolean {
        return tokens.contains("mute") || tokens.contains("muted") ||
            tokens.contains("locked") || tokens.contains("disabled") ||
            compactKey.contains("adsenabled") || compactKey.contains("showads") ||
            compactKey.contains("enableads")
    }

    private fun detectSdkSource(pathLower: String, keyLower: String): String {
        val combined = "$pathLower $keyLower"
        return when {
            combined.contains("firebase") || combined.contains("fcm") -> "Firebase"
            combined.contains("admob") || combined.contains("gad_") -> "Google AdMob"
            combined.contains("google") || combined.contains("gms") -> "Google Play / GMS"
            combined.contains("applovin") -> "AppLovin Ads"
            combined.contains("ironsource") || combined.contains("supersonic") -> "ironSource Ads"
            combined.contains("unity") && (combined.contains("ads") || combined.contains("services")) -> "Unity Ads/Services"
            combined.contains("facebook") || combined.contains("fb_") -> "Meta / Facebook SDK"
            combined.contains("appsflyer") || combined.contains("adjust") -> "Attribution / Analytics SDK"
            combined.contains("iabtcf") || combined.contains("consent") -> "Ad Consent (TCF/GDPR)"
            combined.contains("crashlytics") || combined.contains("sentry") -> "Crash Reporting SDK"
            else -> "Third-Party / System SDK"
        }
    }

    fun decodeDisplayKey(rawKey: String): String {
        if (!rawKey.contains("%")) return rawKey
        return runCatching { URLDecoder.decode(rawKey, "UTF-8") }.getOrDefault(rawKey)
    }

    /**
     * Produces a concise, readable card title for long nested/encoded save keys
     * without altering the underlying raw key used by search and editing.
     */
    fun summarizeKeyTitle(rawKey: String, maxLen: Int = 34): String {
        val decoded = decodeDisplayKey(rawKey).trim()
        if (decoded.isEmpty()) return "(Unnamed key)"

        val nestedParts = decoded
            .split(" -> ", " :: ", " / ", "/")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val candidate = if (nestedParts.size >= 2) {
            val tail = nestedParts.takeLast(2).map { shortenSegment(it) }
            if (tail[0].equals(tail[1], ignoreCase = true)) tail[1] else "${tail[0]} › ${tail[1]}"
        } else {
            val dotParts = decoded.split('.').map { it.trim() }.filter { it.isNotEmpty() }
            if (dotParts.size >= 3) {
                val tail = dotParts.takeLast(2).map { shortenSegment(it) }
                if (tail[0].equals(tail[1], ignoreCase = true)) tail[1] else "${tail[0]} › ${tail[1]}"
            } else {
                shortenSegment(decoded)
            }
        }

        return truncateSmart(candidate, maxLen)
    }

    private fun shortenSegment(seg: String): String {
        val cleaned = seg
            .replace(Regex("""\[(\d+)\]"""), " #$1")
            .trim()
        if (cleaned.length <= 28 && cleaned.contains(' ')) return cleaned

        // Handle long hex hashes / UUIDs inside key names
        if (uuidRegex.matches(cleaned)) {
            return "ID ${cleaned.take(6)}…"
        }
        if (cleaned.length >= 24 && cleaned.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
            return "Hash ${cleaned.take(6)}…"
        }

        val words = cleaned
            .replace(Regex("([a-z0-9])([A-Z])"), "$1 $2")
            .replace(Regex("([A-Z]+)([A-Z][a-z])"), "$1 $2")
            .split(Regex("[_\\-.\\s]+"))
            .filter { it.isNotEmpty() }

        if (words.isEmpty()) return cleaned
        val noise = setOf("com", "org", "net", "pref", "prefs", "shared", "data", "game", "app", "default", "key")
        val trimmed = if (words.size >= 4) {
            words.dropWhile { it.lowercase(Locale.US) in noise }.ifEmpty { words }
        } else {
            words
        }
        val selected = if (trimmed.size > 4) trimmed.takeLast(4) else trimmed
        return selected.joinToString(" ") { w ->
            when {
                w.all { it.isUpperCase() } && w.length in 2..4 -> w
                else -> w.lowercase(Locale.US).replaceFirstChar { it.uppercaseChar() }
            }
        }
    }

    /**
     * Produces a short preview of a save value so long JSON, Base64, or hash blobs
     * do not crowd Save Editor cards.
     */
    fun summarizeValuePreview(rawValue: String, valueType: String, maxLen: Int = 26): String {
        val trimmed = rawValue.trim()
        if (trimmed.isEmpty()) return "(empty)"
        if (valueType.equals("boolean", ignoreCase = true)) {
            return if (trimmed.equals("true", ignoreCase = true)) "ON (true)" else "OFF (false)"
        }
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            val count = runCatching { JSONObject(trimmed).length() }.getOrNull()
            return if (count != null) "JSON ($count keys)" else "JSON (${trimmed.length} chars)"
        }
        if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            val count = runCatching { JSONArray(trimmed).length() }.getOrNull()
            return if (count != null) "List ($count items)" else "JSON list (${trimmed.length} chars)"
        }
        if (uuidRegex.matches(trimmed)) {
            return "ID ${trimmed.take(6)}…${trimmed.takeLast(4)}"
        }
        if (hexHashRegex.matches(trimmed)) {
            return "Hash (${trimmed.length} hex)"
        }
        if (trimmed.length >= 44 && !trimmed.contains(' ') && base64LikeRegex.matches(trimmed)) {
            return "Encoded (${trimmed.length} chars)"
        }
        val singleLine = trimmed.replace(Regex("\\s+"), " ")
        return truncateSmart(singleLine, maxLen)
    }

    fun shortFileName(relativePath: String): String {
        val file = relativePath.substringAfterLast('/')
        return file.ifBlank { relativePath }
    }

    private fun truncateSmart(text: String, maxLen: Int): String {
        if (text.length <= maxLen) return text
        val slice = text.take(maxLen - 1)
        val lastSpace = slice.lastIndexOf(' ')
        return if (lastSpace >= maxLen / 2) {
            slice.substring(0, lastSpace).trimEnd() + "…"
        } else {
            slice.trimEnd() + "…"
        }
    }

    private fun tokenize(input: String): List<String> {
        val spaced = input
            .replace(Regex("([a-z0-9])([A-Z])"), "$1 $2")
            .replace(Regex("([A-Z]+)([A-Z][a-z])"), "$1 $2")
        return spaced.split(Regex("[^A-Za-z0-9]+"))
            .map { it.lowercase(Locale.US) }
            .filter { it.isNotEmpty() }
    }

    private fun formatPlainNumber(value: Double, isWhole: Boolean): String {
        return if (isWhole || value % 1.0 == 0.0) {
            numberFormat.format(value.toLong())
        } else {
            String.format(Locale.US, "%,.2f", value)
        }
    }

    private fun formatSignedNumber(delta: Double, isWhole: Boolean): String {
        val sign = if (delta >= 0) "+" else "-"
        return sign + formatPlainNumber(abs(delta), isWhole)
    }
}
