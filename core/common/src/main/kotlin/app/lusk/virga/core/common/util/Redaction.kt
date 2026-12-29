package app.lusk.virga.core.common.util

/**
 * Defensive redaction of strings that may carry data Virga keeps off-device — used by
 * the per-run log writer and the (opt-in) crash reporter so neither persists nor
 * transmits secrets/paths. Centralized here so the patterns can't drift between callers.
 *
 *  - [secrets] collapses `token`/`access_token`/`refresh_token`/`client_secret`/
 *    `password`/`pass`/`password2`/`secret_access_key`/`access_key_id`/`sas_url`/
 *    `connection_string` `=`/`:` values, `Authorization` header values and bare
 *    `Bearer` tokens to a marker. Used by the run-log writer.
 *  - [secretsAndPaths] additionally rewrites absolute filesystem paths and SAF
 *    `content://` URIs (which can encode local folder names / remote identifiers) to
 *    `<path>`, including local paths that contain spaces. Used by the crash reporter.
 *
 *  Remote names (the `name:` part of `name:path`) are NOT redacted: they can't be told
 *  apart from ordinary text, so callers must not claim they are stripped.
 */
object Redaction {
    private const val KEYS = "token|access_token|refresh_token|client_secret|password2|password|pass" +
        "|secret_access_key|access_key_id|sas_url|connection_string"

    // Optional surrounding quotes catch the JSON form `"access_token":"ya29..."` —
    // rclone stores tokens as JSON and error strings embed it, so the closing quote
    // sits between the keyword and the `:` and would otherwise defeat a bare `key:`.
    // A quoted value may contain spaces; an unquoted one runs to the next whitespace.
    private val SECRET = Regex(
        "(?i)[\"']?\\b($KEYS)\\b[\"']?\\s*[=:]\\s*(?:\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|\\S+)",
    )

    private const val NO_QUOTE = '\u0000'

    // A key whose value is a `{...}` object (rclone's `token = {"access_token": ...}`). The
    // value is consumed by a brace scan, because a regex cannot match nested braces.
    private val BRACE_KEY = Regex("(?i)[\"']?\\b($KEYS)\\b[\"']?\\s*[=:]\\s*(?=\\{)")
    private val AUTH_HEADER = Regex(
        "(?i)\\b(authorization)\\b[\"']?\\s*[=:]\\s*[\"']?(?:(?:bearer|basic|token)\\s+)?\\S+",
    )
    private val BEARER = Regex("(?i)\\bbearer\\s+[A-Za-z0-9._~+/=-]{8,}")

    // content:// URIs never contain raw spaces (they are percent-encoded). Filesystem
    // paths can, so they run to the end of the line or the next double quote, `|`, `<`,
    // `>`, `*`, `?`, or a `:` followed by whitespace ("path: error"). An apostrophe or an
    // inner `:` is part of a name, so a path may swallow a little trailing text; that
    // errs on the side of hiding more.
    private val URI = Regex("""content://\S*""")
    private val PATH = Regex("""(/storage/|/data/|/sdcard/)(?:(?:[^\n\t"<>|*?:]|:(?=\S))*[^\s"<>|*?:])?""")

    /** Index just past the `}` closing the object that opens at [start], or the end if it is cut off. */
    private fun braceValueEnd(text: String, start: Int): Int {
        var depth = 0
        var quote = NO_QUOTE
        var i = start
        while (i < text.length) {
            val c = text[i]
            if (quote != NO_QUOTE) {
                if (c == '\\') i++ else if (c == quote) quote = NO_QUOTE
            } else if (c == '"' || c == '\'') {
                quote = c
            } else {
                depth += braceDelta(c)
                if (depth == 0) return i + 1
            }
            i++
        }
        return text.length
    }

    private fun braceDelta(c: Char): Int = when (c) {
        '{' -> 1
        '}' -> -1
        else -> 0
    }

    private fun redactBraceValues(text: String): String {
        val out = StringBuilder()
        var from = 0
        while (true) {
            val m = BRACE_KEY.find(text, from) ?: break
            out.append(text, from, m.range.first).append(m.groupValues[1]).append("=<redacted>")
            from = braceValueEnd(text, m.range.last + 1)
        }
        return out.append(text, from, text.length).toString()
    }

    fun secrets(text: String): String {
        val noHeaders = AUTH_HEADER.replace(redactBraceValues(text)) { "${it.groupValues[1]}=<redacted>" }
        val noKeys = SECRET.replace(noHeaders) { "${it.groupValues[1]}=<redacted>" }
        return BEARER.replace(noKeys, "Bearer <redacted>")
    }

    fun secretsAndPaths(text: String): String =
        PATH.replace(URI.replace(secrets(text), "<path>"), "<path>")
}
