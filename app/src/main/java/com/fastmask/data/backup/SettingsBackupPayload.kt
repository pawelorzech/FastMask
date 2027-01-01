package com.fastmask.data.backup

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Versioned JSON payload stored inside an encrypted `.fastmask-backup` archive.
 *
 * Deliberately excludes the Fastmail API token, offline JMAP mask cache, biometric
 * app lock flag, and Play Pro entitlement.
 */
@Serializable
internal data class SettingsBackupPayload(
    @SerialName("version") val version: Int = CURRENT_SCHEMA_VERSION,
    @SerialName("created_at_epoch_ms") val createdAtEpochMs: Long,
    @SerialName("preferences") val preferences: SettingsBackupPreferences,
    @SerialName("pinned_masks") val pinnedMasks: PinnedMasksBackup,
    @SerialName("watched_masks") val watchedMasks: WatchedMasksBackup,
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1

        /**
         * Number of portable preference fields carried by [SettingsBackupPreferences]:
         * accent, theme mode, sort field, sort direction, row tap action,
         * swipe start-to-end, swipe end-to-start, confirm before disable,
         * widget show-addresses, watch check interval, app language, default mask prefix,
         * and visible row metadata fields.
         */
        const val PORTABLE_PREFERENCES_COUNT = 13
    }
}

@Serializable
internal data class SettingsBackupPreferences(
    @SerialName("accent") val accent: String,
    @SerialName("theme_mode") val themeMode: String? = null,
    @SerialName("sort_field") val sortField: String,
    @SerialName("sort_direction") val sortDirection: String,
    @SerialName("row_tap_action") val rowTapAction: String? = null,
    @SerialName("swipe_start_to_end") val swipeStartToEnd: String,
    @SerialName("swipe_end_to_start") val swipeEndToStart: String,
    @SerialName("confirm_before_disable") val confirmBeforeDisable: Boolean? = null,
    @SerialName("widget_show_addresses") val widgetShowAddresses: Boolean,
    @SerialName("watch_check_interval") val watchCheckInterval: String,
    @SerialName("language_code") val languageCode: String? = null,
    @SerialName("default_mask_prefix") val defaultMaskPrefix: String? = null,
    @SerialName("row_metadata_fields") val rowMetadataFields: String? = null,
)

@Serializable
internal data class PinnedMasksBackup(
    @SerialName("owner_hash") val ownerHash: String? = null,
    @SerialName("pinned_ids") val pinnedIds: List<String> = emptyList(),
)

@Serializable
internal data class WatchedMasksBackup(
    @SerialName("owner_hash") val ownerHash: String? = null,
    @SerialName("watermarks") val watermarks: Map<String, Long> = emptyMap(),
)

internal object SettingsBackupSerializer {
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    fun encode(payload: SettingsBackupPayload): ByteArray =
        json.encodeToString(payload).toByteArray(Charsets.UTF_8)

    fun decode(bytes: ByteArray): SettingsBackupPayload {
        val text = bytes.toString(Charsets.UTF_8)
        return json.decodeFromString<SettingsBackupPayload>(text)
    }
}
