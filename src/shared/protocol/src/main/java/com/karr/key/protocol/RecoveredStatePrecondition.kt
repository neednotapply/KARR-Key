package com.karr.key.protocol

/**
 * A precondition on the connected unit's live state (from the status poll), evaluated PROACTIVELY in
 * the UI so an operation the unit would refuse in the current vehicle state is disabled with a reason
 * before it is ever sent. Distinct from [RecoveredActionPreflight], which confirms reactively at send
 * time with a fresh read; this one only reads the already-polled [LiveUnitStatus] and never sends.
 */
enum class RecoveredStatePrecondition {
    /**
     * The action is not accepted while the ignition is on. Confirmed on a real DR1 CAN unit, which
     * refused LOCK_DOORS arming with the engine running (owner field observation, 2026-12-25); arming
     * a running vehicle is never intended, so it is applied as a safety precondition. Blocks only when
     * the live status positively reports ignition on; an unknown (null) ignition state does not block,
     * leaving the unit's own rejection as the backstop.
     */
    IGNITION_OFF;

    /** A human-readable block reason if [status] violates this precondition, else null. */
    fun blockReason(status: LiveUnitStatus?): String? = when (this) {
        IGNITION_OFF ->
            if (status?.ignitionOn == true) {
                "Switch the ignition off first."
            } else {
                null
            }
    }
}
