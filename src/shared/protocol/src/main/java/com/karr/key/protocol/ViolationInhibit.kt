package com.karr.key.protocol

/**
 * The recovered violation-inhibit bitmask, shared by the READ parser and the WRITE builder so the
 * two can never drift.
 *
 * Bit positions are read first-hand from the preserved customer app's `ViolationViewModel`: the
 * `UpdateInhibit(word)` reader and the `GetInhibit()` writer, which agree exactly. The driver door
 * is the only model-dependent bit — QT6 CAN uses bit 4, every other model bit 1 — because
 * `EnumUnitTypes.QT6_CAN` is ordinal 0 and `GetInhibit` branches on `TypeEnum != 0`
 * (`!= 0 -> bit 1`, `== 0 -> bit 4`), while `UpdateInhibit` branches on `TypeEnum == QT6_CAN`.
 *
 * The mask is a 16-bit little-endian word; `WRITE_VIOLATION_INHIBIT` carries it as two bytes
 * (low, high), matching `BitConverter.GetBytes(ushort)` at the recovered caller.
 */
enum class ViolationInhibitInput(private val defaultLabel: String) {
    SHOCK("Shock sensor"),
    DRIVER_DOOR("Driver door"),
    HOOD("Hood"),
    TRUNK("Trunk"),
    FRONT_PASSENGER_DOOR("Front passenger door"),
    REAR_DRIVER_DOOR("Rear driver door"),
    REAR_PASSENGER_DOOR("Rear passenger door"),
    TILT("Tilt sensor");

    /**
     * The human label for this input on [unitModel]. Only the driver door differs: the recovered
     * reader labels the bit-1 form (every model but QT6 CAN) as the generic "Door input".
     */
    fun label(unitModel: KarrUnitModel?): String = when {
        this == DRIVER_DOOR && unitModel != KarrUnitModel.QT6_CAN -> "Door input"
        else -> defaultLabel
    }
}

object ViolationInhibit {
    /** Byte width of the on-wire mask (`BitConverter.GetBytes(ushort)` → 2 bytes LE). */
    const val MASK_BYTES = 2

    /** The bit index for [input] on [unitModel]; only the driver door is model-dependent. */
    fun bit(input: ViolationInhibitInput, unitModel: KarrUnitModel?): Int = when (input) {
        ViolationInhibitInput.SHOCK -> 0
        ViolationInhibitInput.DRIVER_DOOR -> if (unitModel == KarrUnitModel.QT6_CAN) 4 else 1
        ViolationInhibitInput.HOOD -> 2
        ViolationInhibitInput.TRUNK -> 3
        ViolationInhibitInput.FRONT_PASSENGER_DOOR -> 5
        ViolationInhibitInput.REAR_DRIVER_DOOR -> 6
        ViolationInhibitInput.REAR_PASSENGER_DOOR -> 7
        ViolationInhibitInput.TILT -> 8
    }

    /** Every mapped bit for [unitModel], used to detect unmapped (unknown) bits in a read. */
    fun knownMask(unitModel: KarrUnitModel?): Int =
        ViolationInhibitInput.entries.fold(0) { acc, input -> acc or (1 shl bit(input, unitModel)) }

    /** The inputs inhibited by [mask] on [unitModel], in declaration order. */
    fun parse(mask: Int, unitModel: KarrUnitModel?): Set<ViolationInhibitInput> =
        ViolationInhibitInput.entries
            .filterTo(linkedSetOf()) { input -> mask and (1 shl bit(input, unitModel)) != 0 }

    /** Bits set in [mask] that map to no known input (0 when fully recognized). */
    fun unmappedBits(mask: Int, unitModel: KarrUnitModel?): Int =
        mask and knownMask(unitModel).inv() and 0xffff

    /** The 16-bit mask for the given inhibited [inputs] on [unitModel]. */
    fun maskOf(inputs: Set<ViolationInhibitInput>, unitModel: KarrUnitModel?): Int =
        inputs.fold(0) { acc, input -> acc or (1 shl bit(input, unitModel)) }

    /**
     * The two-byte little-endian `WRITE_VIOLATION_INHIBIT` payload for [inputs] on [unitModel],
     * matching the recovered `BitConverter.GetBytes(GetInhibit())` caller.
     */
    fun payloadOf(inputs: Set<ViolationInhibitInput>, unitModel: KarrUnitModel?): List<Int> {
        val mask = maskOf(inputs, unitModel)
        return listOf(mask and 0xff, (mask ushr 8) and 0xff)
    }
}
