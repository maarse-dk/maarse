package dk.maarse.app

/** The account's one name (docs/maybe/account-name-design.md): the rules that need no screen. */
object AccountName {
    /** The longest name, in UTF-8 bytes. */
    const val MAX = 24

    /** [s] cut to at most [MAX] bytes, never inside a character. */
    fun fit(s: String): String {
        var bytes = 0
        var i = 0
        while (i < s.length) {
            val c = s.codePointAt(i)
            bytes += if (c < 0x80) 1 else if (c < 0x800) 2 else if (c < 0x10000) 3 else 4
            if (bytes > MAX) return s.substring(0, i)
            i += Character.charCount(c)
        }
        return s
    }

    /** The MeshCore rename for a chosen account name; null without one (version 0: the old MeshCore name stays). */
    fun meshcoreOp(names: Ev.Names?): String? {
        if (names == null || names.version <= 0 || names.account.isBlank()) return null
        return "set-name:${names.account.toByteArray().hex()}:${names.version}"
    }

    /**
     * The name an "@" mention of [addr] gets; empty for none. Another of our own devices is mentioned by the
     * account's name: its device name ([label]) is private, and a mention goes into the channel.
     */
    fun mentionName(names: Ev.Names?, addr: String, announced: String?, label: () -> String): String =
        if (names != null && names.devices.any { it.first == addr }) names.account.ifBlank { announced.orEmpty() }
        else announced?.takeIf { it.isNotBlank() } ?: label()

    /** What the question "What should others call you?" shows. */
    data class Question(val suggestion: String, val others: List<String>, val differ: Boolean)

    /**
     * The question, or null when the host does not ask (any more). [main] is the first device on the account's list;
     * a radio that is the node ([Mode.BLE]) is not part of the account. [force]: the person wants to set a
     * device name, which needs the account's name first, so it is asked even before the host does.
     */
    fun question(names: Ev.Names?, personState: Int?, mode: Mode, main: String?, force: Boolean = false): Question? {
        if (names == null || !(names.ask || force && names.version <= 0) || personState != PersonState.MEMBER || mode == Mode.BLE) return null
        val all = names.devices.map { it.second.trim() }.filter { it.isNotEmpty() }.distinct()
        val suggestion = names.devices.firstOrNull { it.first == main }?.second?.trim()?.takeIf { it.isNotEmpty() }
            ?: all.firstOrNull() ?: names.account
        return Question(fit(suggestion), all.filter { it != suggestion }.map { fit(it) }, all.size > 1)
    }
}
