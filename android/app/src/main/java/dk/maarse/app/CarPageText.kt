package dk.maarse.app

import dk.maarse.app.ui.Block
import dk.maarse.app.ui.MuBlock
import dk.maarse.app.ui.muParse

/**
 * A Page (Må:rse markup) as plain text for the car: no markup, no pictures, tables as "label: value" lines.
 * Pure functions, so they can be tested; the screens are in CarPagesBrowse.kt.
 */
object CarPageText {
    private val LINK = Regex("""\[([^\]]+)\]\(([^)\s]+)\)""")
    private val BRACE = Regex("""\{[!#a-zA-Z0-9 .\-]{1,60}:([^{}]*)\}""")
    private val WIDGET = Regex("""\{(?:clock|live)\}""")

    /** One line of markup without its emphasis, colours and link targets. */
    fun inline(text: String): String {
        var s = LINK.replace(text) { it.groupValues[1] }
        repeat(6) { val n = BRACE.replace(s) { m -> m.groupValues[1] }; if (n == s) return@repeat; s = n }
        s = WIDGET.replace(s, "")
        s = s.replace(Regex("""\*\*(.+?)\*\*"""), "$1").replace(Regex("""~~(.+?)~~"""), "$1")
            .replace(Regex("""\*([^*\s](?:[^*]*[^*\s])?)\*"""), "$1").replace(Regex("`([^`]+)`"), "$1")
        return s.trim()
    }

    /** The page's title, or "" when it has none. */
    fun title(markup: String) = Pages.title(markup)

    /** The whole page as text lines; blank lines separate blocks. */
    fun plain(markup: String): String {
        val lines = ArrayList<String>()
        fun gap() { if (lines.isNotEmpty() && lines.last().isNotEmpty()) lines += "" }
        fun walk(blocks: List<MuBlock>) {
            for (b in blocks) when (b) {
                is MuBlock.Heading -> { gap(); lines += inline(b.text); }
                is MuBlock.Para -> { gap(); lines += inline(b.text) }
                is MuBlock.Item -> lines += "• " + inline(b.text)
                is MuBlock.Quote -> { gap(); b.lines.forEach { lines += inline(it) } }
                is MuBlock.Code -> { gap(); lines += b.text }
                is MuBlock.Pic -> { gap(); lines += if (b.caption.isBlank()) "[picture]" else "[picture: ${inline(b.caption)}]" }
                is MuBlock.Table -> { gap(); lines += table(b.t) }
                is MuBlock.Rule -> gap()
                is MuBlock.Cols -> b.parts.forEach { walk(it) }
                is MuBlock.Cards -> b.cards.forEach { walk(it.second) }
                is MuBlock.Board -> {
                    gap()
                    if (b.notes.isEmpty()) lines += "(no notes)"
                    b.notes.forEach { (_, name, text) -> lines += "${inline(name)}: ${inline(text)}" }
                }
                is MuBlock.GridRow -> lines += inline(b.text)
            }
        }
        walk(muParse(markup.replace("\r", "").split("\n"), grid = false))
        return lines.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()
    }

    /** A table as one line per row: "first cell: head2 value, head3 value". */
    private fun table(t: Block.Table): List<String> = t.rows.map { row ->
        val cells = row.map(::inline)
        val rest = cells.drop(1).mapIndexedNotNull { i, v ->
            if (v.isBlank()) null else t.head?.getOrNull(i + 1)?.let(::inline)?.takeIf { it.isNotBlank() && cells.size > 2 }?.let { "$it $v" } ?: v
        }
        if (rest.isEmpty()) cells.firstOrNull().orEmpty() else cells.first() + ": " + rest.joinToString(", ")
    }

    /**
     * The text cut into screens of at most [size] characters at line or word ends, at most [max] of them. When
     * text is left over, the last screen ends with "…" so nobody thinks that was all of it.
     */
    fun pages(text: String, size: Int = 320, max: Int = 12): List<String> {
        val out = ArrayList<String>()
        var rest = text.trim()
        while (rest.isNotEmpty() && out.size < max) {
            if (rest.length <= size) { out += rest; rest = ""; break }
            var cut = rest.lastIndexOf('\n', size).takeIf { it > size / 2 } ?: rest.lastIndexOf(' ', size).takeIf { it > size / 2 } ?: size
            out += rest.substring(0, cut).trim()
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty() && out.isNotEmpty()) out[out.lastIndex] = out.last().trimEnd() + " …"
        return out.ifEmpty { listOf("") }
    }

    /** The pages this page links to (not anchors or web addresses), in order, once each. */
    fun links(markup: String, base: Pages.Url): List<Pair<String, Pages.Url>> {
        val seen = HashSet<String>()
        val out = ArrayList<Pair<String, Pages.Url>>()
        for (m in LINK.findAll(markup)) {
            if (m.groupValues[2].startsWith("#")) continue
            val u = Pages.parse(m.groupValues[2], base) ?: continue
            if (u.key != base.key && seen.add(u.key)) out += inline(m.groupValues[1]) to u
        }
        return out
    }
}
