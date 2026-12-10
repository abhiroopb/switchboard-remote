package app.pmosinbox

/**
 * The script the wmux tab's compose bar runs in the wmux console page: it puts the phone's text into wmux's own
 * composer box (React's value setter plus an input event, so React sees it) and presses its send button, so the
 * text goes through wmux's own cleaning and bracketed paste to the focused pane. The text is passed as a JSON string
 * literal, so nothing in it can break out of the string. Pure Kotlin, unit-tested.
 */
object Js {
    fun quote(s: String): String {
        val sb = StringBuilder("\"")
        for (ch in s) {
            when {
                ch == '"' -> sb.append("\\\"")
                ch == '\\' -> sb.append("\\\\")
                ch == '\n' -> sb.append("\\n")
                ch == '\r' -> sb.append("\\r")
                ch == '\t' -> sb.append("\\t")
                ch == '<' -> sb.append("\\u003c")           // never closes a <script> context
                ch == ' ' || ch == ' ' || ch.code < 0x20 || ch.code in 0x7f..0x9f ->
                    sb.append(String.format("\\u%04x", ch.code))
                else -> sb.append(ch)
            }
        }
        return sb.append('"').toString()
    }

    /** Returns "sent", "no-composer" or "no-send" to the evaluateJavascript callback. */
    fun composeAndSend(text: String): String = """
        (function(t){
          var box = document.querySelector('textarea.rc-composer__box');
          if (!box) return 'no-composer';
          var set = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value').set;
          set.call(box, t);
          box.dispatchEvent(new Event('input', {bubbles: true}));
          var btn = document.querySelector('[class*="rc-composer__send"]');
          if (!btn) return 'no-send';
          setTimeout(function(){ btn.click(); }, 60);
          return 'sent';
        })(${quote(text)})
    """.trimIndent()
}
