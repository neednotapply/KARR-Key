package com.karr.key.protocol

sealed interface AuthenticationAction {
    data object None : AuthenticationAction

    data class Send(
        val command: QtCommand,
        val payload: ByteArray = byteArrayOf(),
    ) : AuthenticationAction

    data class Authenticated(
        val unitModel: KarrUnitModel?,
        val unitMode: KarrDeviceMode,
        /** Armed state from the handshake READ_MODE; null if that response was too short. */
        val armed: QtSecurityState?,
        /** Unit version from the handshake READ_MODE; null if that response was too short. */
        val unitVersion: Int?,
    ) : AuthenticationAction

    data class Failed(val reason: String) : AuthenticationAction
}

class KarrAuthenticationSession(
    private val authenticator: DeviceAuthenticator,
) {
    private var challenge: ByteArray? = null
    private var awaitingResult = false
    private var unitModel: KarrUnitModel? = null
    private var unitMode: KarrDeviceMode? = null
    private var armed: QtSecurityState? = null
    private var unitVersion: Int? = null

    suspend fun onPacket(
        unitSerial: String,
        packet: QtPacket,
    ): AuthenticationAction = when (packet.command) {
        QtCommand.REQUEST_AUTH -> begin(packet.payload)
        QtCommand.READ_MODE -> answer(unitSerial, packet)
        QtCommand.AUTH_SUCCESS -> complete()
        QtCommand.AUTH_FAILED -> reject()
        else -> AuthenticationAction.None
    }

    fun reset() {
        challenge?.fill(0)
        challenge = null
        awaitingResult = false
        unitModel = null
        unitMode = null
        armed = null
        unitVersion = null
    }

    private fun begin(payload: ByteArray): AuthenticationAction {
        reset()
        if (payload.size != LEGACY_CHALLENGE_BYTES) {
            return AuthenticationAction.Failed(
                "This unit requested unsupported ${payload.size}-byte authentication. " +
                    "The locally provisioned legacy flow requires an 8-byte challenge.",
            )
        }
        challenge = payload.copyOf()
        return AuthenticationAction.Send(QtCommand.READ_MODE)
    }

    private suspend fun answer(
        unitSerial: String,
        packet: QtPacket,
    ): AuthenticationAction {
        val payload = packet.payload
        val activeChallenge = challenge ?: return AuthenticationAction.None
        if (payload.isEmpty()) {
            reset()
            return AuthenticationAction.Failed(
                "The unit returned an empty mode response during authentication.",
            )
        }

        val mode = KarrDeviceMode.fromStatusByte(payload[0])
        unitMode = mode
        unitModel = payload.getOrNull(1)?.let(KarrUnitModel::fromTypeByte)
        val decoded = QtResponseDecoder.decode(packet)
        armed = decoded?.securityState
        unitVersion = decoded?.unitVersion
        val response = authenticator.answerChallenge(
            unitSerial = unitSerial,
            challenge = activeChallenge,
            mode = mode,
        ).getOrElse { failure ->
            reset()
            return AuthenticationAction.Failed(
                failure.message ?: "The local challenge response could not be generated.",
            )
        }
        activeChallenge.fill(0)
        challenge = null
        awaitingResult = true
        return AuthenticationAction.Send(
            command = QtCommand.PROVIDE_AUTH,
            payload = response,
        )
    }

    private fun complete(): AuthenticationAction {
        if (!awaitingResult) {
            return AuthenticationAction.None
        }
        val authenticatedUnitModel = unitModel
        val authenticatedUnitMode = unitMode ?: return AuthenticationAction.Failed(
            "The unit operating mode was unavailable after authentication.",
        ).also { reset() }
        val authenticatedArmed = armed
        val authenticatedUnitVersion = unitVersion
        reset()
        return AuthenticationAction.Authenticated(
            unitModel = authenticatedUnitModel,
            unitMode = authenticatedUnitMode,
            armed = authenticatedArmed,
            unitVersion = authenticatedUnitVersion,
        )
    }

    private fun reject(): AuthenticationAction {
        if (challenge == null && !awaitingResult) {
            return AuthenticationAction.None
        }
        reset()
        return AuthenticationAction.Failed(
            "KARR application authentication was rejected. " +
                "Verify the provisioned key matches this unit, then scan again.",
        )
    }

    private companion object {
        const val LEGACY_CHALLENGE_BYTES = 8
    }
}
