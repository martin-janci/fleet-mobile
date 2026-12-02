package dev.claudefleet.mobile.data

/**
 * A scanned or typed pairing code, with the hub it names when it came from a QR.
 *
 * [base] is null when the input was a bare code — manual entry, where the
 * operator types the hub's address into its own field.
 */
data class PairTarget(val base: String?, val code: String) {

    companion object {
        /**
         * Crockford base32, exactly as the hub mints it: the digits and the
         * letters, less `I`, `L`, `O` and `U`.
         */
        private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

        /** The hub draws 8 characters: 8 × 5 = 40 bits. */
        private const val CODE_LENGTH = 8

        private const val PAIR_PATH = "/pair"

        /**
         * Read a scan or a typed entry.
         *
         * Two accepted shapes, and nothing else:
         *  - a full pair URL, `<base>/pair#<code>` — what `pair_url` builds and
         *    the QR encodes. The code rides in the *fragment*, which no browser
         *    puts on the wire and no access log ever sees, so it is the only
         *    place worth reading it from;
         *  - a bare code, for someone reading it off the operator's terminal.
         *
         * Null for anything else. Nothing here is thrown, so a camera pointed at
         * an arbitrary QR costs a null rather than an exception per frame.
         */
        fun parse(input: String): PairTarget? {
            val text = input.trim()
            if (text.isEmpty()) return null

            val hash = text.indexOf('#')
            if (hash < 0) return normalizeCode(text)?.let { PairTarget(null, it) }

            val code = normalizeCode(text.substring(hash + 1)) ?: return null
            val base = pairBase(text.substring(0, hash)) ?: return null
            return PairTarget(base, code)
        }

        /**
         * [parse], but throwing [NotAPairingCode] for the screens that owe the
         * person an explanation.
         *
         * The message never repeats the input: a pairing code is a credential
         * for the minutes it lives, and a refusal is exactly the sort of string
         * that ends up in a log or a screenshot.
         */
        fun require(input: String): PairTarget = parse(input)
            ?: throw NotAPairingCode(
                // A pair URL in every respect but plain http to a public name:
                // said as that, not as "not a pairing code" (review w41-6).
                if (refusesCleartextBase(input)) "that pairing code names its hub by plain http://, and $CLEARTEXT_REFUSED" else
                "that is not an Orbit Fleet pairing code. Scan the QR that " +
                    "`fleet-hub pair` shows, or type the 8-character code beneath it.",
            )

        /**
         * Fold a typed code to what the hub actually minted, or null.
         *
         * Spaces and hyphens are separators Crockford allows for readability, so
         * they come out. `I` and `L` become `1` and `O` becomes `0` — the hub
         * never mints those letters, so folding them can recover a misread
         * character without any chance of turning one valid code into another.
         * `U` is excluded too but has no digit to fold to, so it is a refusal.
         */
        fun normalizeCode(raw: String): String? {
            val cleaned = raw.trim()
                .uppercase()
                .filter { it != '-' && it != ' ' }
                .map {
                    when (it) {
                        'I', 'L' -> '1'
                        'O' -> '0'
                        else -> it
                    }
                }
            if (cleaned.size != CODE_LENGTH) return null
            if (cleaned.any { it !in ALPHABET }) return null
            return cleaned.joinToString("")
        }

        /**
         * `https://host[:port][/prefix]/pair` → the base, or null.
         *
         * Strips the route and hands the rest to [hubBase], which is the one
         * place the scheme / authority / userinfo rules live — the typed
         * address on the Pair screen goes through the same function.
         */
        private fun refusesCleartextBase(input: String): Boolean {
            val text = input.trim()
            val hash = text.indexOf('#')
            if (hash < 0 || normalizeCode(text.substring(hash + 1)) == null) return false
            val withoutSlash = text.substring(0, hash).trim().trimEnd('/')
            if (!withoutSlash.lowercase().endsWith(PAIR_PATH)) return false
            return refusesCleartext(withoutSlash.dropLast(PAIR_PATH.length).trimEnd('/'))
        }

        private fun pairBase(url: String): String? {
            // A trailing slash on `/pair/` is the same route.
            val withoutSlash = url.trim().trimEnd('/')
            if (!withoutSlash.lowercase().endsWith(PAIR_PATH)) return null
            return hubBase(withoutSlash.dropLast(PAIR_PATH.length).trimEnd('/'))
        }
    }
}

/**
 * The scan or the typed entry was not a claude-fleet pairing code.
 *
 * Its message is written for a person and carries no part of the input, which
 * is the property that lets a screen show it — see `ui/Explain.kt`.
 */
class NotAPairingCode(message: String) : Exception(message) {
    companion object {
        /**
         * A code that is a perfectly good code but names no hub.
         *
         * A constant rather than a string thrown at the point of failure,
         * because the Pair screen refuses this case *before* it calls anything
         * — a camera aimed at the right QR would otherwise post to nowhere
         * thirty times a second — and two wordings for one condition is how a
         * screen and its backing code start disagreeing.
         */
        const val NO_HUB: String =
            "that code does not say which hub it belongs to. Scan the QR " +
                "instead, or type the hub's address — starting http:// or " +
                "https:// and with no user@ in it."
    }
}
