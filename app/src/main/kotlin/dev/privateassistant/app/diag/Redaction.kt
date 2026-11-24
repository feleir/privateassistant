package dev.privateassistant.app.diag

/**
 * Removes anything private from text before it leaves the tablet in a diagnostics report.
 *
 * What counts as private: anything in quotes (that is how the app logs what was heard and said),
 * Bluetooth and Wi-Fi hardware addresses, IP addresses, e-mail addresses, long hex or base64 runs
 * (network keys, certificates, tokens), precise coordinates, and any literal the caller names
 * (the lights network, the TV's name and address, the town). The wake phrase is not private and
 * is kept even when quoted, so wake-word problems stay readable.
 */
object Redaction {
    const val MASK = "[redacted]"

    private val mac = Regex("""\b[0-9A-Fa-f]{2}(?:[:-][0-9A-Fa-f]{2}){5}\b""")
    private val ipv4 = Regex("""\b(?:\d{1,3}\.){3}\d{1,3}(?::\d{1,5})?\b""")
    private val ipv6 = Regex("""(?<![0-9A-Za-z:])(?:[0-9A-Fa-f]{0,4}:){2,7}[0-9A-Fa-f]{0,4}(?![0-9A-Za-z:])""")
    private val email = Regex("""\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b""")
    private val hexRun = Regex("""\b[0-9A-Fa-f]{24,}\b""")
    private val base64Run = Regex("""[A-Za-z0-9+/]{32,}={0,2}""")
    private val coordinate = Regex("""-?\b\d{1,3}\.\d{4,}\b""")

    /** Double quotes, curly quotes, and single quotes that open after a non-letter (so "didn't" is not a quote). */
    private val quoted = Regex(""""[^"\n]*"|“[^”\n]*”|‘[^’\n]*’|(?<![A-Za-z])'[^'\n]*'(?![A-Za-z])|«[^»\n]*»""")

    fun redact(text: String, keepPhrases: Collection<String> = emptyList(), secrets: Collection<String> = emptyList()): String {
        var out = text
        // Literal secrets first, longest first, so a name containing another is masked whole.
        for (s in secrets.filter { it.length >= 3 }.sortedByDescending { it.length }) {
            out = Regex("(?<![A-Za-z0-9])" + Regex.escape(s) + "(?![A-Za-z0-9])", RegexOption.IGNORE_CASE).replace(out, MASK)
        }
        val keep = keepPhrases.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        out = quoted.replace(out) { m ->
            val inner = m.value.substring(1, m.value.length - 1).trim().lowercase()
            if (inner in keep) m.value else m.value.first() + MASK + m.value.last()
        }
        out = mac.replace(out, MASK)
        out = email.replace(out, MASK)
        out = ipv4.replace(out, MASK)
        // A clock time (12:30:05) has two colons and no "::"; an IPv6 address has "::" or at least five colons.
        out = ipv6.replace(out) { m -> if ((m.value.count { it == ':' } >= 5 || "::" in m.value) && m.value.any { it.isLetterOrDigit() }) MASK else m.value }
        out = hexRun.replace(out, MASK)
        out = base64Run.replace(out) { m -> if (m.value.any { it.isDigit() } && m.value.any { it.isLetter() }) MASK else m.value }
        out = coordinate.replace(out, MASK)
        return out
    }
}
