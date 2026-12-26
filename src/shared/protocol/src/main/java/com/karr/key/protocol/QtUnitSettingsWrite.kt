package com.karr.key.protocol

/** Shown in every settings-write review: the write path has never been run against a unit. */
const val SETTINGS_WRITE_UNVERIFIED_NOTICE = "This write has not been verified on hardware."

/**
 * The WRITE_ALL_SETTINGS payload that applies the difference between [seed] and [edited] to
 * [baseline], the raw READ_ALL_SETTINGS bytes [seed] was parsed from. Null when [model] has no
 * recovered layout or [baseline] is too short to have been parsed.
 *
 * This is OUR fail-safe, not the original apps' behavior: they re-serialize the whole form, which
 * writes zero to every offset the layout does not model (bytes 8, 9 and 15 on DR1 CAN, for
 * example) and rewrites values that were clamped on read. Here every baseline byte is preserved
 * except the offsets where `serialize(seed)` and `serialize(edited)` differ, and bytes past what
 * the layout emits are kept. The payload grows past the baseline (QT6 BLUE's parking-light byte on
 * a unit that returned 22 bytes) only when the edit changed one of the appended bytes.
 */
fun QtUnitSettings.Companion.writePatch(
    baseline: ByteArray,
    seed: QtUnitSettings,
    edited: QtUnitSettings,
    model: KarrUnitModel,
): ByteArray? {
    // Too short to parse means it cannot be the read the editor was seeded from.
    if (parse(baseline, model) == null) return null
    val before = seed.serialize(model) ?: return null
    val after = edited.serialize(model) ?: return null
    fun changed(offset: Int) = offset >= before.size || before[offset] != after[offset]
    val grows = (baseline.size until after.size).any(::changed)
    val out = baseline.copyOf(if (grows) after.size else baseline.size)
    for (offset in after.indices) {
        if (offset < out.size && (offset >= baseline.size || changed(offset))) {
            out[offset] = after[offset]
        }
    }
    return out
}

/**
 * The offsets where [writePatch] differs from [baseline]. Empty means there is nothing to write,
 * including when no patch can be built.
 */
fun QtUnitSettings.Companion.writePatchChangedOffsets(
    baseline: ByteArray,
    seed: QtUnitSettings,
    edited: QtUnitSettings,
    model: KarrUnitModel,
): List<Int> {
    val patch = writePatch(baseline, seed, edited, model) ?: return emptyList()
    return settingsByteDiff(baseline, patch)
}

/** Offsets where [first] and [second] differ; an offset present in only one of them counts. */
fun settingsByteDiff(first: ByteArray, second: ByteArray): List<Int> =
    (0 until maxOf(first.size, second.size)).filter { offset ->
        first.getOrNull(offset) != second.getOrNull(offset)
    }

enum class SettingsWriteVerification { VERIFIED, DIFFERS, UNKNOWN }

/** Compares the payload that was sent with a fresh read; a null [reread] means none was obtained. */
fun verifySettingsWrite(intended: ByteArray, reread: ByteArray?): SettingsWriteVerification = when {
    reread == null -> SettingsWriteVerification.UNKNOWN
    reread.contentEquals(intended) -> SettingsWriteVerification.VERIFIED
    else -> SettingsWriteVerification.DIFFERS
}

/** The user-facing result of [verifySettingsWrite]. */
fun settingsWriteVerificationMessage(intended: ByteArray, reread: ByteArray?): String =
    when (verifySettingsWrite(intended, reread)) {
        SettingsWriteVerification.VERIFIED -> "Re-read matches what was written."
        SettingsWriteVerification.DIFFERS ->
            "Re-read differs at offsets: " +
                settingsByteDiff(intended, reread ?: ByteArray(0)).joinToString(", ") +
                ". The unit may normalize values; this write is not hardware-verified. " +
                "It was not repeated."
        SettingsWriteVerification.UNKNOWN -> "Could not re-read to verify."
    }

/**
 * Why a settings write must not be sent to a unit of [model] in [mode], or null when it may be.
 * The mode is never changed on the user's behalf for a write.
 */
fun settingsWriteBlockReason(model: KarrUnitModel?, mode: KarrDeviceMode?): String? {
    val required = RecoveredWorkflowCatalog.USER_OR_VALET_MODE
    return when {
        model == null || QtUnitSettings().serialize(model) == null ->
            "Writing settings is not supported for this unit model."
        mode == null || !required.supports(mode) ->
            "Switch to ${required.supportedDescription} to write settings."
        else -> null
    }
}
