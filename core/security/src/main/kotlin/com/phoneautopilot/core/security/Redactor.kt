package com.phoneautopilot.core.security

/**
 * Masks sensitive personal data (phone numbers, emails, IDs, account numbers, message bodies)
 * before any debug diagnostic or log output can be emitted.
 */
object Redactor {
    private val phoneRegex = Regex("""(?:\+?82[-.\s]?|0)(?:1[016789]|2|[3-6][1-5]|70)[-.\s]?\d{3,4}[-.\s]?\d{4}""")
    private val compactMobileRegex = Regex("""\b01[016789]\d{7,8}\b""")
    private val emailRegex = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
    private val rrnRegex = Regex("""\b\d{6}[-\s]?[1-4]\d{6}\b""")
    private val longDigitsRegex = Regex("""\b\d{2,6}[-\s]\d{2,6}[-\s]\d{4,8}\b""")
    private val cardOrLongNumberRegex = Regex("""\b\d{10,19}\b""")
    private val messageFieldRegex =
        Regex(
            """(message|text|body|content|sender|recipient|수신자|발신자|내용)\s*([=:])\s*("[^"]*"|'[^']*'|[^\n,;]+)""",
            RegexOption.IGNORE_CASE,
        )

    /** Returns a copy of [input] with PII and message payload values replaced by redaction tags. */
    fun redact(input: String): String {
        if (input.isEmpty()) return input
        var output = input
        output = rrnRegex.replace(output, "[RRN]")
        output = emailRegex.replace(output, "[EMAIL]")
        output = phoneRegex.replace(output, "[PHONE]")
        output = compactMobileRegex.replace(output, "[PHONE]")
        output = cardOrLongNumberRegex.replace(output, "[NUM_REDACTED]")
        output = longDigitsRegex.replace(output, "[ACCOUNT_OR_NUM]")
        output =
            messageFieldRegex.replace(output) { match ->
                val key = match.groupValues[1]
                val sep = match.groupValues[2]
                "$key$sep[REDACTED]"
            }
        return output
    }
}
