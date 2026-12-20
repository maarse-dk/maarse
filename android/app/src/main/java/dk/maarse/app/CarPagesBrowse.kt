package dk.maarse.app

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Template

// Pages (maarse:// pages) in the car: only pages already on the phone (favourites and pages kept offline), read as
// plain text, a few lines at a time. Nothing is fetched over LoRa from here, and nothing is typed, edited or created.

/** The pages that can be shown: favourites' front pages first, then the other pages kept offline. */
internal object CarPagesData {
    class Entry(val url: Pages.Url, val markup: String, val favourite: Boolean)

    fun available(room: Int): List<Entry> {
        val keys = LinkedHashMap<String, Boolean>()
        Pages.favPages.forEach { keys["$it/index"] = true }
        Node.prefs.offlinePages.sorted().forEach { keys.putIfAbsent(it, false) }
        val out = ArrayList<Entry>()
        for ((key, fav) in keys) {
            if (out.size >= room) break
            val url = Pages.parse(key) ?: continue
            val markup = Pages.markup(url) ?: runCatching { Node.db.offlineLoad(key) }.getOrNull() ?: continue
            out += Entry(url, markup, fav)
        }
        return out
    }

    fun load(url: Pages.Url): String? = Pages.markup(url) ?: runCatching { Node.db.offlineLoad(url.key) }.getOrNull()

    fun title(e: Entry): String =
        CarPageText.title(e.markup).ifEmpty { Pages.siteName(e.url.addr) }.ifEmpty { e.url.addr.take(8) + (if (e.url.path != "index") "/" + e.url.path else "") }
}

class CarPagesScreen(carContext: CarContext) : CarListScreen(carContext, tr("Pages"), live = false) {
    override val empty get() = tr("No pages kept on this phone. Favourite or save a page on the phone first.")

    override fun rows(): List<Item> = CarPagesData.available(8).map { e ->
        val sub = (if (e.favourite) tr("Favourite") else tr("Saved")) + if (e.markup.contains("@board")) " · " + tr("notice board") else ""
        Item(CarPagesData.title(e), sub) { go(CarPageScreen(carContext, e.url, e.markup)) }
    }
}

/** One page as short screens of text with Previous/Next; the links that are already on the phone are under the header button. */
class CarPageScreen(carContext: CarContext, private val url: Pages.Url, markup: String) : Screen(carContext) {
    private val title = CarPageText.title(markup).ifEmpty { Pages.siteName(url.addr) }.ifEmpty { tr("Page") }
    private val screens = CarPageText.pages(CarPageText.plain(markup))
    private val links = CarPageText.links(markup, url).filter { CarPagesData.load(it.second) != null }
    private var at = 0

    override fun onGetTemplate(): Template {
        val head = Header.Builder().setStartHeaderAction(Action.BACK)
            .setTitle(if (screens.size > 1) "$title (${at + 1}/${screens.size})" else title)
        if (links.isNotEmpty()) head.addEndHeaderAction(
            Action.Builder().setTitle(tr("Links ({0})", links.size)).setOnClickListener { screenManager.push(CarPageLinksScreen(carContext, links)) }.build()
        )
        val m = MessageTemplate.Builder(screens[at].ifBlank { tr("This page has no text.") }).setHeader(head.build())
        if (at > 0) m.addAction(Action.Builder().setTitle(tr("Previous")).setOnClickListener { at--; invalidate() }.build())
        if (at < screens.size - 1) m.addAction(Action.Builder().setTitle(tr("Next")).setOnClickListener { at++; invalidate() }.build())
        return m.build()
    }
}

/** Only links to pages that are already kept on the phone: a tap never asks the network for anything. */
internal class CarPageLinksScreen(carContext: CarContext, private val links: List<Pair<String, Pages.Url>>) :
    CarListScreen(carContext, tr("Links"), live = false) {
    override fun rows(): List<Item> = links.take(6).map { (label, u) ->
        Item(label.ifBlank { u.toString() }, tr("Saved")) {
            val markup = CarPagesData.load(u)
            if (markup != null) { screenManager.pop(); screenManager.pop(); screenManager.push(CarPageScreen(carContext, u, markup)) }
        }
    }
}
