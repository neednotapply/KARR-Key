package com.karr.key.protocol

/**
 * Customer and/or Dealer research keys parsed from a key-delivery file of the form
 * `{"Customer_Key": "<16 hex bytes>", "Dealer_Key": "<16 hex bytes>"}`.
 *
 * The arrays hold raw key material; the caller owns them and should [wipe] once the keys have been
 * provisioned (or on any failure path). This type lives in the platform-free protocol module so the
 * Android app and the desktop host share one implementation of the normalization, hex decoding,
 * validation, and secure wipe-on-failure. JSON parsing itself stays host-side — each host extracts
 * the file's top-level entries with its own JSON library (Android's bundled `org.json`, the
 * desktop's `org.json` dependency) and passes them to [fromEntries].
 */
class ResearchKeyFile(val customer: ByteArray?, val dealer: ByteArray?) {
    fun wipe() {
        customer?.fill(0)
        dealer?.fill(0)
    }

    companion object {
        /**
         * Resolves a delivery file's already-extracted top-level entries (name -> value) into
         * Customer/Dealer keys. Each [entries] pair is a top-level key name and its string value,
         * or `null` when that name is present but its value is not a string — exactly what a host's
         * `JSONObject.keys()` + `opt(name) as? String` yields.
         *
         * Key names are matched case-insensitively and ignore every non-letter character, so
         * `Customer_Key`, `customer-key`, and `CUSTOMERKEY` all map to the Customer slot. A matched
         * name whose value is not a string is rejected. Either key may be omitted, but at least one
         * must be present. Each value must be 16 hex bytes ([ResearchKeyEncoding.parseLegacyHex]).
         * On any failure every array decoded so far is wiped before the error propagates.
         */
        fun fromEntries(entries: Iterable<Pair<String, String?>>): Result<ResearchKeyFile> =
            runCatching {
                var customer: ByteArray? = null
                var dealer: ByteArray? = null
                try {
                    entries.forEach { (name, value) ->
                        val slot = name.filter { character -> character.isLetter() }.lowercase()
                        if (slot != "customerkey" && slot != "dealerkey") return@forEach
                        val text = value
                            ?: throw IllegalArgumentException("$name must be a hex string.")
                        val bytes = ResearchKeyEncoding.parseLegacyHex(text).getOrElse { failure ->
                            throw IllegalArgumentException("$name: ${failure.message}")
                        }
                        if (slot == "customerkey") {
                            customer?.fill(0)
                            customer = bytes
                        } else {
                            dealer?.fill(0)
                            dealer = bytes
                        }
                    }
                    require(customer != null || dealer != null) {
                        "No Customer_Key or Dealer_Key found in the file."
                    }
                } catch (failure: Throwable) {
                    customer?.fill(0)
                    dealer?.fill(0)
                    throw failure
                }
                ResearchKeyFile(customer = customer, dealer = dealer)
            }
    }
}
