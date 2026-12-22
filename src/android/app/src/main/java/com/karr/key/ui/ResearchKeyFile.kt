package com.karr.key.ui

import com.karr.key.protocol.ResearchKeyFile
import org.json.JSONException
import org.json.JSONObject

/**
 * Parses a key-delivery file of the form
 * `{"Customer_Key": "<16 hex bytes>", "Dealer_Key": "<16 hex bytes>"}` into a
 * [ResearchKeyFile], using Android's bundled `org.json` for the JSON layer only.
 *
 * All normalization, hex decoding, validation, and wipe-on-failure live in the platform-free
 * [ResearchKeyFile.fromEntries] so the Android app and the desktop host share one implementation;
 * this wrapper just turns the document's top-level entries into `(name, string value or null)`
 * pairs. Lives in the Android app module because it depends on the Android-bundled `org.json`.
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
