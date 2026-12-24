package com.pocketmod.app

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.runtime.Immutable
import java.io.File

enum class LauncherIconStyle(
    val prefValue: String,
    val label: String,
    val subtitle: String,
    val aliasSuffix: String
) {
    CUSTOM(
        prefValue = "custom",
        label = "PocketMod (Custom)",
        subtitle = "Your custom PocketMod logo",
        aliasSuffix = ".MainActivityDefault"
    ),
    REGULAR(
        prefValue = "regular",
        label = "Regular Icon",
        subtitle = "Clean standard sliders icon (label: PocketMod)",
        aliasSuffix = ".MainActivityRegular"
    ),
    DISCREET(
        prefValue = "discreet",
        label = "Settings Icon",
        subtitle = "Plain Android Settings gear icon (label: Settings)",
        aliasSuffix = ".MainActivityDiscreet"
    );

    companion object {
        fun fromPref(value: String?): LauncherIconStyle {
            return entries.firstOrNull { it.prefValue == value } ?: CUSTOM
        }
    }
}

enum class ScanSpeedMode(
    val prefValue: String,
    val label: String,
    val description: String,
    val maxDepth: Int,
    val maxFileBytes: Int,
    val skipDatabases: Boolean
) {
    TURBO(
        prefValue = "turbo",
        label = "Turbo (Fastest)",
        description = "Scans shared_prefs & files (depth 3, <=256 KB), skips SQLite DBs & external data unless enabled.",
        maxDepth = 3,
        maxFileBytes = 262_144,
        skipDatabases = true
    ),
    BALANCED(
        prefValue = "balanced",
        label = "Balanced",
        description = "Scans shared_prefs, files & databases (depth 4, <=384 KB) with fast single-shell batching.",
        maxDepth = 4,
        maxFileBytes = 393_216,
        skipDatabases = false
    ),
    DEEP(
        prefValue = "deep",
        label = "Deep Scan",
        description = "Full recursive scan (depth 6, <=512 KB) across all internal & external save folders.",
        maxDepth = 6,
        maxFileBytes = 524_288,
        skipDatabases = false
    );

    companion object {
        fun fromPref(value: String?): ScanSpeedMode {
            return entries.firstOrNull { it.prefValue == value } ?: BALANCED
        }
    }
}

@Immutable
data class PocketModSettings(
    val iconStyle: LauncherIconStyle = LauncherIconStyle.CUSTOM,
    val nightModeEnabled: Boolean = true,
    val peakRefreshRate: Boolean = true,
    val liquidGlassIntensity: Int = 85,
    val scanSpeedMode: ScanSpeedMode = ScanSpeedMode.BALANCED,
    val scanExternalData: Boolean = false,
    val cacheScanResults: Boolean = true,
    val skipSdkFilesDuringScan: Boolean = true,
    val expandEmbeddedJson: Boolean = true,
    val hideSdkByDefault: Boolean = true,
    val removeBakOnSave: Boolean = true,
    val autoSyncCompanions: Boolean = true,
    val autoLaunchAfterSave: Boolean = false
)

object AppSettingsManager {

    private const val PREF_NAME = "pocketmod_settings"
    private const val KEY_ICON_STYLE = "icon_style"
    private const val KEY_NIGHT_MODE = "night_mode_enabled"
    private const val KEY_PEAK_HZ = "peak_refresh_rate"
    private const val KEY_GLASS_INTENSITY = "liquid_glass_intensity"
    private const val KEY_SCAN_SPEED_MODE = "scan_speed_mode"
    private const val KEY_SCAN_EXTERNAL = "scan_external_data"
    private const val KEY_CACHE_SCANS = "cache_scan_results"
    private const val KEY_SKIP_SDK_FILES = "skip_sdk_files_during_scan"
    private const val KEY_EXPAND_JSON = "expand_embedded_json"
    private const val KEY_HIDE_SDK = "hide_sdk_default"
    private const val KEY_REMOVE_BAK = "remove_bak_on_save"
    private const val KEY_AUTO_SYNC_COMPANIONS = "auto_sync_companions"
    private const val KEY_AUTO_LAUNCH_AFTER_SAVE = "auto_launch_after_save"

    fun load(context: Context): PocketModSettings {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val detectedIcon = detectActiveIconStyle(context)
            ?: LauncherIconStyle.fromPref(prefs.getString(KEY_ICON_STYLE, LauncherIconStyle.CUSTOM.prefValue))
        return PocketModSettings(
            iconStyle = detectedIcon,
            nightModeEnabled = prefs.getBoolean(KEY_NIGHT_MODE, true),
            peakRefreshRate = prefs.getBoolean(KEY_PEAK_HZ, true),
            liquidGlassIntensity = prefs.getInt(KEY_GLASS_INTENSITY, 85).coerceIn(30, 100),
            scanSpeedMode = ScanSpeedMode.fromPref(prefs.getString(KEY_SCAN_SPEED_MODE, ScanSpeedMode.BALANCED.prefValue)),
            scanExternalData = prefs.getBoolean(KEY_SCAN_EXTERNAL, false),
            cacheScanResults = prefs.getBoolean(KEY_CACHE_SCANS, true),
            skipSdkFilesDuringScan = prefs.getBoolean(KEY_SKIP_SDK_FILES, true),
            expandEmbeddedJson = prefs.getBoolean(KEY_EXPAND_JSON, true),
            hideSdkByDefault = prefs.getBoolean(KEY_HIDE_SDK, true),
            removeBakOnSave = prefs.getBoolean(KEY_REMOVE_BAK, true),
            autoSyncCompanions = prefs.getBoolean(KEY_AUTO_SYNC_COMPANIONS, true),
            autoLaunchAfterSave = prefs.getBoolean(KEY_AUTO_LAUNCH_AFTER_SAVE, false)
        )
    }

    fun save(context: Context, settings: PocketModSettings) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_ICON_STYLE, settings.iconStyle.prefValue)
            .putBoolean(KEY_NIGHT_MODE, settings.nightModeEnabled)
            .putBoolean(KEY_PEAK_HZ, settings.peakRefreshRate)
            .putInt(KEY_GLASS_INTENSITY, settings.liquidGlassIntensity.coerceIn(30, 100))
            .putString(KEY_SCAN_SPEED_MODE, settings.scanSpeedMode.prefValue)
            .putBoolean(KEY_SCAN_EXTERNAL, settings.scanExternalData)
            .putBoolean(KEY_CACHE_SCANS, settings.cacheScanResults)
            .putBoolean(KEY_SKIP_SDK_FILES, settings.skipSdkFilesDuringScan)
            .putBoolean(KEY_EXPAND_JSON, settings.expandEmbeddedJson)
            .putBoolean(KEY_HIDE_SDK, settings.hideSdkByDefault)
            .putBoolean(KEY_REMOVE_BAK, settings.removeBakOnSave)
            .putBoolean(KEY_AUTO_SYNC_COMPANIONS, settings.autoSyncCompanions)
            .putBoolean(KEY_AUTO_LAUNCH_AFTER_SAVE, settings.autoLaunchAfterSave)
            .apply()
    }

    fun clearAllCaches(context: Context): Long {
        var freed = 0L
        val dirs = listOf(
            File(context.cacheDir, "scan_cache"),
            File(context.cacheDir, "patched"),
            File(context.cacheDir, "modstudio")
        )
        for (dir in dirs) {
            if (dir.exists()) {
                dir.walkBottomUp().forEach { f ->
                    if (f.isFile) freed += f.length()
                }
                dir.deleteRecursively()
            }
        }
        return freed
    }

    fun applyLauncherIcon(context: Context, target: LauncherIconStyle): Result<Unit> {
        return runCatching {
            val pm = context.packageManager
            val pkg = context.packageName

            val targetComp = ComponentName(pkg, "$pkg${target.aliasSuffix}")
            pm.setComponentEnabledSetting(
                targetComp,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )

            for (style in LauncherIconStyle.entries) {
                if (style == target) continue
                val otherComp = ComponentName(pkg, "$pkg${style.aliasSuffix}")
                pm.setComponentEnabledSetting(
                    otherComp,
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP
                )
            }
        }
    }

    private fun detectActiveIconStyle(context: Context): LauncherIconStyle? {
        val pm = context.packageManager
        val pkg = context.packageName
        for (style in LauncherIconStyle.entries) {
            val comp = ComponentName(pkg, "$pkg${style.aliasSuffix}")
            val state = runCatching { pm.getComponentEnabledSetting(comp) }.getOrNull()
            if (state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                return style
            }
        }
        return null
    }
}
