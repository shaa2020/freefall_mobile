package app.freefall.mobile.data

/**
 * Incremental Server-Sent Events parser (the subset the API uses: `event:`,
 * `data:`, comments and blank-line dispatch). Feed it one line at a time,
 * without the line terminator; it returns an event when a blank line ends one.
 */
class SseParser {
    data class Event(val name: String, val data: String)

    private var name: String? = null
    private val data = StringBuilder()
    private var hasData = false

    fun feed(line: String): Event? {
        if (line.isEmpty()) return dispatch()
        if (line.startsWith(":")) return null // comment / keep-alive
        val colon = line.indexOf(':')
        val field = if (colon < 0) line else line.substring(0, colon)
        var value = if (colon < 0) "" else line.substring(colon + 1)
        if (value.startsWith(" ")) value = value.substring(1)
        when (field) {
            "event" -> name = value
            "data" -> {
                if (hasData) data.append('\n')
                data.append(value)
                hasData = true
            }
            else -> Unit // id, retry: unused
        }
        return null
    }

    /** Call at end of stream: a final event without a trailing blank line still counts. */
    fun finish(): Event? = dispatch()

    private fun dispatch(): Event? {
        val event = if (hasData) Event(name ?: "message", data.toString()) else null
        name = null
        data.setLength(0)
        hasData = false
        return event
    }
}
