package app.pmosinbox

/**
 * Whether words he typed say a password or a code outright. It hides nothing (Abhi, Wed Dec 30 2026: "just show everything"). It only
 * decides what may wait in a file on the phone while the laptop is out of reach: a password never does. Every repeat below is bounded,
 * so the time grows with the length alone.
 */
object TypedSecret {
    private const val PASS = "(?:pass(?:word|code|phrase)s?|passwd|pwd)"
    private const val NOT_A_CODE = "(?<!zip |post |postal |area |error |promo |discount |coupon |voucher |status |country |dress |source )"
    /** One said outright: its name, then the thing itself. */
    private val SAID = listOf(
        "\\b(?:$PASS|pass|pw)[ \\t]{0,3}(?:\\([^()\\n]{0,30}\\)[ \\t]{0,3})?[:=][ \\t\\n]{0,6}\\S",
        "\\b(?:$PASS|pw)[ \\t]{1,3}[-\u2013\u2014][ \\t]{1,3}\\S",
        "\\b$PASS[ \\t]{1,3}is[ \\t]{1,3}(?!(?:now|not|being|about|required|incorrect|wrong|changed|case|at|no|the|a|an|too|set|reset|updated|expired|expiring|due|safe|still)\\b)\\S",
        "(?m)^[ \\t]{0,6}(?:(?:new|temporary|your|current) ){0,2}$PASS[ \\t]{0,3}\\n[ \\t\\n]{0,6}\\S{3,64}[ \\t]{0,3}$",
        "\\buser(?:name|[ -]?id)?[ \\t:]{1,3}(?!(?:or|and)\\b)\\S{2,40}[ \\t,;]{1,4}$PASS[ \\t:]{1,3}\\S{3}",
        "\\b$NOT_A_CODE(?:codes?|pin|otp)[ \\t]{0,3}(?:is|are|:|=)[ \\t\\n]{0,6}\\d{3,10}\\b",
        "\\b$NOT_A_CODE(?:codes?|pin|otp|cvv|cvc)[ \\t\\n#-]{1,4}(?!(?:19|20)\\d\\d\\b)\\d{3,10}\\b",
        "\\b$NOT_A_CODE(?:codes?|pin|otp)[ \\t]{0,3}(?:is|are|:|=)[ \\t\\n]{0,6}(?-i:(?=[A-Z0-9-]{4,40}\\b)[A-Z0-9]{2,12}(?:-[A-Z0-9]{2,12}){0,5})\\b",
        "\\b(?:enter|use|type)[ \\t\\n]{1,3}\\d[\\d -]{2,8}\\d[ \\t\\n]{1,3}(?:to|as|when|on|at|in)\\b",
        "\\b(?:recovery|seed|secret|backup)[ \\t]{1,3}(?:phrase|words)[ \\t]{0,3}(?::|is\\b|\\n)",
        "\\bkeys?[ \\t]{0,3}(?::|=|is\\b)[ \\t\\n]{0,6}(?=\\S{0,63}\\d)\\S{6,64}").map { Regex(it, RegexOption.IGNORE_CASE) }
    /** Every kind of space as a plain one: Android and the tests' Java disagree on whether a hard space is a space. */
    private val SPACES = Regex("[\\u00a0\\u1680\\u2000-\\u200a\\u202f\\u205f\\u3000\\r]")
    private const val MOST = 60_000

    fun says(words: String): Boolean = words.length > MOST || words.replace(SPACES, " ").let { w -> SAID.any { it.containsMatchIn(w) } }
}
