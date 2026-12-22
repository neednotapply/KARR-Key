package com.karr.key.desktop.ui

import com.karr.key.protocol.ResearchKeyFile
import org.json.JSONException
import org.json.JSONObject

/**
 * Parses a key-delivery file of the form
 * `{"Customer_Key": "<16 hex bytes>", "Dealer_Key": "<16 hex bytes>"}` into a
 * [ResearchKeyFile], using the desktop's `org.json` dependency for the JSON layer only.
 *
 * All normalization, hex decoding, validation, and wipe-on-failure live in the platform-free
 * [ResearchKeyFile.fromEntries], shared byte-for-byte with the Android app; this wrapper only turns
 * the document's top-level entries into `(name, string value or null)` pairs — the exact mirror of
 * the Android `org.json` wrapper.
 */
internal fun parseResearchKeyFile(json: String): Result<ResearchKeyFile> = runCatching {
    val root = try {
        JSONObject(json.trimStart('\uFEFF'))
    } catch (_: JSONException) {
        throw IllegalArgumentException("The file is not valid JSON.")
    }
    val entries = root.keys().asSequence()
        .map { name -> name to (root.opt(name) as? String) }
        .toList()
    ResearchKeyFile.fromEntries(entries).getOrThrow()
}
