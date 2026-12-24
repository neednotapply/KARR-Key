package com.karr.key.desktop

import java.util.Properties

/**
 * The installer's version, stamped into the build from `packageVersion`. Falls back to "dev" if the
 * generated resource is ever missing or blank, so a cosmetic version file can never crash the
 * version line — or, through the user agent, geolocation and map-tile loading.
 */
internal val DESKTOP_VERSION: String = runCatching {
    Properties().run {
        object {}.javaClass.getResourceAsStream("/karr-version.properties")?.use { load(it) }
        getProperty("version")?.takeIf { it.isNotBlank() }
    }
}.getOrNull() ?: "dev"

internal val DESKTOP_USER_AGENT = "KARR-Key/$DESKTOP_VERSION (+https://github.com/neednotapply/KARR-Key)"
