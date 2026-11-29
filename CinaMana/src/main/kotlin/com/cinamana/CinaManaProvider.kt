package com.cinamana

import com.lagradost.cloudstream3.AnimeSearchResponse
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.MovieSearchResponse
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.TvSeriesSearchResponse
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.fixUrl
import com.lagradost.cloudstream3.fixUrlNull
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.newAnimeSearchResponse
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.toNewSearchResponseList
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.utils.loadExtractor
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * CinaMana (cinamana.online — سينمانا شبكتي) provider, v8 SUBTITLE GEAR.
 *
 * - v8 (subtitle gear, user order 2026-11-30 «أضف ترس الترجمة»):
 *   settings gear with three subtitle modes — «العربية» / «الإنجليزية» /
 *   «العربية + الإنجليزية» (default dual), stored in SharedPreferences
 *   "cinamana_prefs". loadLinks emits subtitles FIRST (best-effort,
 *   never blocks video): title (+year) -> IMDb suggest (key-free) ->
 *   OpenSubtitles v3 Strem endpoint (series tt:S:E / movie tt) ->
 *   best AR + EN files (sync-first ranking). Dual mode merges the
 *   ready AR + EN via the relay GET /relay/mergesubs (checked for a
 *   real WEBVTT answer); if the relay fails, a LOCAL merge (fetch
 *   both files, merge cues, POST the VTT to /relay/store) is the
 *   fallback; if neither merge works, the AR and EN singles are
 *   emitted separately. No machine translation (ready tracks only).
 *   Subtitles are global per loadLinks, not per source. The
 *   loadLinks data packs url + title + season + episode (Goojara
 *   subData pattern) so emitSubs knows the title without a refetch.
 * - v7 (one poster per series): the listing/search pages list
 * Site (verified live on the phone's browser, 2026-11-29):
 * - WordPress, theme "cinemana". Cloudflare Turnstile blocks every
 *   non-browser client, so EVERY fetch goes through CloudflareKiller.
 * - Home /main/ carries 5 sections (12 cards each). A card is an <a>
 *   to watch=<id>/ holding an <h3> title; the poster is a CSS
 *   background-image on the card (no <img> element).
 * - Search is ?s=<query>. Watch pages are watch=<id>/.
 * - The player is Vidstack, native in the page, autoplay, no server
 *   list at all. The video URL is handed to the player at runtime and
 *   is not in the post JSON or the rendered text — v1 proved static
 *   HTML scraping finds 0 candidates on the phone (cand=0).
 * - v2 lets the page's JavaScript run in a WebView (same pattern as
 *   TurkMood's warm-up sniff: invisible 1x1 WebView on the UI thread)
 *   and intercepts the live traffic (shouldInterceptRequest) plus a
 *   fetch/XHR hook and a live DOM read, so the runtime-built video
 *   URL is captured. Static HTML + a single admin-ajax POST remain as
 *   fallback. Two DEBUG lines report what each stage found.
 * - v3: v2 captured the URLs on the phone (cand=5 m3u8) but the
 *   video did not play — the emitted link carried no session
 *   cookies, so the CDN rejects the player's direct request. v3
 *   attaches the WebView's cookies (plus the site Origin) to every
 *   emitted link and emits ALL captured URLs as separate sources
 *   (cap 8) instead of only the best one.
 * - v7 (one poster per series): the listing/search pages list
 *   every EPISODE as its own card, so one series appears many
 *   times. Cards are now grouped by series name (season/episode
 *   markers stripped) — one card per series, the first (latest)
 *   episode's URL and poster, renamed to the clean series name.
 *   Movies pass through ungrouped. Grouping is per-batch/page.
 *   load() also gains a best-effort WP REST search fallback: when
 *   only one season was found, it searches the series name for
 *   more episode posts and merges any new (season, episode) pairs.
 * - v6 (more cards per load): listing sections fetch FIVE listing
 *   pages per getMainPage call (~120 cards); REST sections use
 *   per_page=100 (~100 cards); hasNext from the last good page.
 *   sections + Anime now use the site's REAL listing pages —
 *   /movies/, /series/ and /عالم-الأنمي/ (24 cards/page,
 *   /page/<N>/ pagination, hasNext from the next-page / «التالي»
 *   link). Only «اعمال تركية» and «رعب» keep the v4 WP REST API
 *   category pagination (no standalone listing pages exist for
 *   them). Card URLs are normalized to the canonical
 *   watch=<id>/ form (listing hrefs are /movies/?watch=<id>).
 *   Seasons stacked: episodes sort strictly by (season, episode)
 *   so S1, then S2, then S3 appear under each other in the episode
 *   list; a best-effort season-button-data parse (data-season,
 *   season-N id/class, onclick, data-episodes JSON, hidden
 *   per-season list) adds any other seasons' episodes the buttons
 *   carry. No WebView click-through in load(). If the page holds
 *   only the active season's data, only that season can appear —
 *   the phone test must confirm.
 * - v4 (bugfix, playback untouched): detail poster from WP
 *   featured_media / og:image (the first background-image on the
 *   page is a shared site image); episodes deduped by
 *   (season, episode) with season tracked from the active season
 *   button plus best-effort <script> episode data; home sections
 *   paginated through the WP REST API (categories + posts) — now
 *   only for Turkish + Horror; search runs through the WP REST
 *   API (the ?s= HTML page has no next-page link). The 6th home
 *   section «استكمل المشاهدة» is deliberately NOT added
 *   (per-user browser state, not catalog).
 * - No subtitle info was seen on the site, so the gear looks
 *   subtitles up on OpenSubtitles by title (v8) instead of
 *   reading them from the site.
 * - No trailer. No background fill. No other-site code.
 */
class CinaManaProvider(private val appContext: Context? = null) : MainAPI() {
    override var mainUrl = "https://cinamana.online"
    override var name = "CinaMana"
    override var lang = "ar"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Anime)
    override val hasMainPage = true
    override val hasQuickSearch = false

    // Sections load one after another, never as a parallel burst — the
    // first section triggers the boot (and a possible WebView solve) and
    // the rest reuse the session.
    override var sequentialMainPage = true

    // The app's own Cloudflare solver. Passthrough unless CF answers
    // 403/503, then WebView-solves and retries with the harvested
    // clearance, cached per host.
    private val cloudflareKiller by lazy { CloudflareKiller() }

    private val browserHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36",
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8",
        "Accept-Language" to "ar-EG,ar;q=0.9,en-US;q=0.8,en;q=0.7",
        "sec-ch-ua" to "\"Not_A Brand\";v=\"8\", \"Chromium\";v=\"120\", \"Google Chrome\";v=\"120\"",
        "sec-ch-ua-mobile" to "?1",
        "sec-ch-ua-platform" to "\"Android\""
    )

    override val mainPage = mainPageOf(
        "$mainUrl/main/" to "أحدث الأفلام",
        "$mainUrl/main/" to "أحدث المسلسلات",
        "$mainUrl/main/" to "اعمال تركية",
        "$mainUrl/main/" to "رعب",
        "$mainUrl/main/" to "Anime 🉐",
    )

    // ---------- helpers ----------

    private fun norm(s: String): String = s.trim().replace(Regex("\\s+"), " ")

    private fun yearOf(title: String): Int? =
        Regex("""((?:19|20)\d{2})""").find(title)?.groupValues?.get(1)?.toIntOrNull()

    private fun cleanTitle(raw: String): String {
        var t = norm(raw)
        for (p in listOf("فيلم", "مسلسل", "انمي")) {
            if (t.startsWith(p + " ")) {
                t = t.removePrefix(p).trim()
                break
            }
        }
        return t
    }

    private fun typeFor(section: String, title: String): TvType {
        if (title.contains("انمي")) return TvType.Anime
        if (title.contains("مسلسل") || title.contains("الحلقة")) return TvType.TvSeries
        return when (section) {
            "أحدث الأفلام" -> TvType.Movie
            "أحدث المسلسلات" -> TvType.TvSeries
            "اعمال تركية" -> TvType.TvSeries
            "رعب" -> TvType.Movie
            "Anime 🉐" -> TvType.Anime
            else -> TvType.Movie
        }
    }

    /**
     * Series name for grouping episode cards (v7): the listing
     * pages list every EPISODE as its own card, so one series
     * appears many times. This strips the season / episode markers
     * so every episode of one series maps to the same name.
     * Returns null for MOVIES (never grouped). Works on a raw
     * title (with a «فيلم»/«مسلسل»/«انمي» prefix) or on a cleaned
     * card title (prefix already stripped — movies are then
     * excluded by the card's TvType in groupSeriesCards).
     * Examples: «مسلسل 9-1-1 الموسم التاسع – الحلقة 7» -> «9-1-1»;
     * «مسلسل حب اسود الحلقة 41» -> «حب اسود»; «شراب التوت 149» ->
     * «شراب التوت»; «انمي Fool Night – الحلقة 12 والأخيرة» ->
     * «Fool Night»; «انمي Zombie Land Saga: Yumeginga Paradise –
     * الحلقة 6» -> «Zombie Land Saga: Yumeginga Paradise»;
     * «سيد الخواتم : خواتم القوة الموسم الاول الحلقة 8 مخلوط» ->
     * «سيد الخواتم : خواتم القوة»; «فيلم Holiday Ever After 2026
     * مترجم» -> null.
     */
    private fun seriesNameFromTitle(rawTitle: String): String? {
        var t = norm(rawTitle)
        if (t.isBlank()) return null
        // (a) Movies are never grouped.
        if (t == "فيلم" || t.startsWith("فيلم ")) return null
        // (b) Strip a leading «مسلسل» / «انمي» prefix.
        for (p in listOf("مسلسل", "انمي")) {
            if (t == p) {
                t = ""
                break
            }
            if (t.startsWith(p + " ")) {
                t = t.removePrefix(p).trim()
                break
            }
        }
        if (t.isBlank()) return null
        // (c) Cut at the EARLIEST season/episode marker.
        val markers = listOf("الموسم", "الحلقة", "الحلقه")
        var cut = -1
        for (m in markers) {
            val i = t.indexOf(m)
            if (i >= 0 && (cut < 0 || i < cut)) cut = i
        }
        if (cut >= 0) {
            var name = t.substring(0, cut).trim()
            // Strip a trailing dash/colon left behind by the cut
            // («Fool Night –» -> «Fool Night»).
            name = name.trimEnd('–', '—', '-', ':', '|', '·').trim()
            if (name.isNotBlank()) return name
        }
        // (d) Strip a trailing episode number (1-3 digits, NOT a
        // 4-digit year): «شراب التوت 149» -> «شراب التوت».
        val trailing = Regex("""^(.*)\s+(\d{1,3})$""").find(t)
        if (trailing != null) {
            val name = trailing.groupValues[1].trim()
            if (name.isNotBlank()) return name
        }
        // (e) No markers: the title itself is the series name
        // (unique per series, so nothing merges wrongly).
        return t
    }

    /** Year of a card: the concrete response classes carry it (the
     * SearchResponse interface does not); fall back to the year in
     * the card's title for any other implementation. */
    private fun cardYear(card: SearchResponse): Int? = when (card) {
        is MovieSearchResponse -> card.year
        is TvSeriesSearchResponse -> card.year
        is AnimeSearchResponse -> card.year
        else -> yearOf(card.name)
    }

    /** Rebuild a card with a new display title, keeping its URL,
     * poster, year and type. SearchResponse.name is read-only, so
     * the card must be rebuilt through the matching builder. */
    private fun rebuildCardWithName(card: SearchResponse, newName: String): SearchResponse {
        val poster = card.posterUrl
        val year = cardYear(card)
        return when (card.type) {
            TvType.Anime -> newAnimeSearchResponse(newName, card.url, TvType.Anime) {
                this.posterUrl = poster
                this.year = year
            }
            TvType.Movie -> newMovieSearchResponse(newName, card.url, TvType.Movie) {
                this.posterUrl = poster
                this.year = year
            }
            else -> newTvSeriesSearchResponse(newName, card.url, TvType.TvSeries) {
                this.posterUrl = poster
                this.year = year
            }
        }
    }

    /**
     * One card per series (v7): the listing/search pages list every
     * EPISODE as its own card, so one series appears many times
     * («مسلسل 9-1-1 الموسم التاسع – الحلقة 7», «حب اسود الحلقة
     * 41», «شراب التوت 149»). Group by the normalized series name
     * and keep ONE card per series — the FIRST occurrence (the
     * listing is latest-first, so the first is the latest episode)
     * — renamed to the clean series name, keeping its URL (that
     * episode's watch page — load() shows the episodes) and its
     * poster (episodes of one series share the poster). Movies
     * (TvType.Movie) pass through UNGROUPED and unchanged. Input
     * order of first occurrences is preserved. Grouping is
     * per-batch/page: a series whose episodes span two batches can
     * appear once per batch.
     */
    private fun groupSeriesCards(cards: List<SearchResponse>): List<SearchResponse> {
        val out = ArrayList<SearchResponse>()
        val seenSeries = HashSet<String>()
        for (card in cards) {
            // Movies are never grouped.
            if (card.type == TvType.Movie) {
                out.add(card)
                continue
            }
            val seriesName = seriesNameFromTitle(card.name)
            if (seriesName == null) {
                out.add(card)
                continue
            }
            val key = seriesName.lowercase().replace(Regex("\\s+"), " ")
            if (!seenSeries.add(key)) continue
            out.add(rebuildCardWithName(card, seriesName))
        }
        return out
    }

    private val bgUrlRegex = Regex("""url\(\s*['"]?([^'")]+)['"]?\s*\)""")

    /** True for an image URL (query string ignored for the suffix). */
    private fun isImageUrl(u: String): Boolean {
        val lower = u.lowercase().substringBefore("?")
        return lower.contains("uploads") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
            lower.endsWith(".png") || lower.endsWith(".webp")
    }

    /** File name of a URL (after the last '/', before any '?'). */
    private fun fileNameOf(u: String): String =
        u.substringAfterLast("/").substringBefore("?").trim()

    /** Arabic-insensitive compare: collapse alef variants (أ إ آ → ا),
     * teh-marbuta (ة → ه) and alef-maqsura (ى → ي), drop diacritics. */
    private fun arabicNorm(s: String): String {
        var t = s.lowercase()
        t = t.replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')
            .replace('ة', 'ه').replace('ى', 'ي')
        t = t.replace(Regex("[\\u064B-\\u0652\\u0670]"), "")
        return t
    }

    /** Strip HTML tags + entities from a WP rendered title. */
    private fun stripHtml(s: String): String {
        var t = s.replace(Regex("<[^>]+>"), " ")
        t = t.replace("&amp;", "&").replace("&quot;", "\"").replace("&#039;", "'")
            .replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&nbsp;", " ")
        t = t.replace(Regex("&#\\d+;"), "")
        return norm(t)
    }

    /**
     * Poster URL for a card (v4): CSS background-image first, then a
     * descendant <img> src (or data-src), then data-src /
     * data-background / data-poster attributes. First usable image
     * URL wins.
     */
    private fun backgroundPoster(el: Element): String? {
        val els = ArrayList<Element>()
        els.add(el)
        els.addAll(el.allElements)
        for (e in els) {
            val style = e.attr("style")
            if (style.isBlank()) continue
            val m = bgUrlRegex.find(style) ?: continue
            val u = fixUrlNull(m.groupValues[1].trim()) ?: continue
            if (isImageUrl(u)) return u
        }
        for (e in els) {
            if (e.tagName() == "img") {
                val u = fixUrlNull(e.attr("src").trim())
                    ?: fixUrlNull(e.attr("data-src").trim())
                if (u != null && isImageUrl(u)) return u
            }
        }
        for (e in els) {
            for (attr in listOf("data-src", "data-background", "data-poster")) {
                val u = fixUrlNull(e.attr(attr).trim())
                if (u != null && isImageUrl(u)) return u
            }
        }
        return null
    }

    /** One card response from an <a> that holds an <h3> title. Null when unusable. */
    private fun buildCard(a: Element, section: String): SearchResponse? {
        return try {
            val href = a.attr("href").trim()
            if (!href.contains("watch=")) return null
            val h3 = a.selectFirst("h3") ?: return null
            val rawTitle = norm(h3.text())
            if (rawTitle.isBlank()) return null
            val title = cleanTitle(rawTitle)
            if (title.isBlank()) return null
            // Listing pages link /movies/?watch=<id> or
            // /series/?watch=<id> — normalize to the canonical
            // watch page so load() always fetches watch=<id>/.
            val url = watchId(href)?.let { "$mainUrl/watch=$it/" } ?: fixUrl(href)
            val poster = backgroundPoster(a)
            val year = yearOf(rawTitle)
            when (typeFor(section, rawTitle)) {
                TvType.Movie -> newMovieSearchResponse(title, url, TvType.Movie) {
                    this.posterUrl = poster
                    this.year = year
                }
                TvType.Anime -> newAnimeSearchResponse(title, url, TvType.Anime) {
                    this.posterUrl = poster
                    this.year = year
                }
                else -> newTvSeriesSearchResponse(title, url, TvType.TvSeries) {
                    this.posterUrl = poster
                    this.year = year
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Cards of one named section from the /main/ document: walk in
     * document order, start collecting after the matching <h2>, stop at
     * the next <h2>. Each card is isolated — one bad card never kills
     * the section.
     */
    private fun parseSectionCards(doc: Document, section: String): List<SearchResponse> {
        val out = ArrayList<SearchResponse>()
        var inSection = false
        val target = norm(section)
        for (el in doc.allElements) {
            if (el.tagName() == "h2") {
                val t = norm(el.text())
                if (!inSection && (t.contains(target) || target.contains(t))) {
                    inSection = true
                } else if (inSection) {
                    break
                }
                continue
            }
            if (!inSection) continue
            if (el.tagName() != "a") continue
            val href = el.attr("href")
            if (!href.contains("watch=")) continue
            // Only anchors that carry an <h3> title are cards (this
            // skips the hero «شاهد الآن» buttons).
            if (el.selectFirst("h3") == null) continue
            val card = runCatching { buildCard(el, section) }.getOrNull()
            if (card != null) out.add(card)
        }
        // v7: one card per series (episodes of one series share one
        // poster — no duplicate cards under the episode's name).
        return groupSeriesCards(out)
    }

    // ---------- home (v5: listing pages; REST for Turkish/Horror) ----------

    /** Keywords (Arabic or Latin) matching a section name to a WP
     * category name/slug. */
    private fun sectionCategoryKeywords(section: String): List<String> = when (section) {
        "أحدث الأفلام" -> listOf("افلام", "movie", "film")
        "أحدث المسلسلات" -> listOf("مسلسلات", "series", "drama")
        "اعمال تركية" -> listOf("تركي", "turk")
        "رعب" -> listOf("رعب", "horror")
        "Anime 🉐" -> listOf("انمي", "anime")
        else -> emptyList()
    }

    private data class WpCategory(val id: Int, val name: String, val slug: String)

    // Categories change rarely; cache them briefly so every home
    // load does not refetch the list.
    private var catCacheAt = 0L
    private var catCache: List<WpCategory>? = null

    private suspend fun wpCategories(): List<WpCategory>? {
        val now = System.currentTimeMillis()
        catCache?.let { if (now - catCacheAt < 10 * 60 * 1000L) return it }
        return runCatching {
            val res = app.get(
                "$mainUrl/wp-json/wp/v2/categories?per_page=100",
                headers = browserHeaders, interceptor = cloudflareKiller
            )
            if (res.code != 200) return null
            val arr = JSONArray(res.text)
            val out = ArrayList<WpCategory>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optInt("id", 0)
                if (id == 0) continue
                out.add(WpCategory(id, o.optString("name"), o.optString("slug")))
            }
            catCache = out
            catCacheAt = now
            out
        }.getOrNull()
    }

    private fun matchCategory(section: String, cats: List<WpCategory>): WpCategory? {
        val keys = sectionCategoryKeywords(section)
        if (keys.isEmpty()) return null
        for (c in cats) {
            val hay = arabicNorm(c.name + " " + c.slug)
            if (keys.any { hay.contains(arabicNorm(it)) }) return c
        }
        return null
    }

    // Featured-media URLs already resolved, so a repeated media id
    // is never refetched.
    private val mediaUrlCache = HashMap<Int, String?>()

    private suspend fun wpMediaUrl(mid: Int): String? {
        if (mediaUrlCache.containsKey(mid)) return mediaUrlCache[mid]
        val u = runCatching {
            val res = app.get(
                "$mainUrl/wp-json/wp/v2/media/$mid",
                headers = browserHeaders, interceptor = cloudflareKiller
            )
            if (res.code != 200) null
            else JSONObject(res.text).optString("source_url").ifBlank { null }
        }.getOrNull()
        mediaUrlCache[mid] = u
        return u
    }

    /** One card from a WP REST post object. */
    private suspend fun wpPostCard(post: JSONObject, section: String): SearchResponse? {
        val rawTitle = stripHtml(post.optJSONObject("title")?.optString("rendered").orEmpty())
        if (rawTitle.isBlank()) return null
        val title = cleanTitle(rawTitle)
        if (title.isBlank()) return null
        val url = post.optString("link").trim()
        if (!url.contains("watch=")) return null
        var poster: String? = null
        val mediaArr = post.optJSONObject("_embedded")?.optJSONArray("wp:featuredmedia")
        if (mediaArr != null && mediaArr.length() > 0) {
            poster = mediaArr.optJSONObject(0)?.optString("source_url")?.ifBlank { null }
        }
        if (poster == null) {
            val mid = post.optInt("featured_media", 0)
            if (mid != 0) poster = wpMediaUrl(mid)
        }
        val year = yearOf(rawTitle) ?: post.optString("date").take(4).toIntOrNull()
        return when (typeFor(section, rawTitle)) {
            TvType.Movie -> newMovieSearchResponse(title, url, TvType.Movie) {
                this.posterUrl = poster
                this.year = year
            }
            TvType.Anime -> newAnimeSearchResponse(title, url, TvType.Anime) {
                this.posterUrl = poster
                this.year = year
            }
            else -> newTvSeriesSearchResponse(title, url, TvType.TvSeries) {
                this.posterUrl = poster
                this.year = year
            }
        }
    }

    /** One page of a category's posts from the WP REST API.
     * Returns (cards, hasNext). Null on any failure. */
    private suspend fun wpCategoryPosts(
        catId: Int, page: Int, section: String
    ): Pair<List<SearchResponse>, Boolean>? {
        return runCatching {
            val res = app.get(
                "$mainUrl/wp-json/wp/v2/posts?categories=$catId&per_page=100&page=$page&orderby=date&order=desc&_embed=1",
                headers = browserHeaders, interceptor = cloudflareKiller
            )
            if (res.code != 200) return null
            val arr = JSONArray(res.text)
            val items = ArrayList<SearchResponse>()
            for (i in 0 until arr.length()) {
                val post = arr.optJSONObject(i) ?: continue
                runCatching { wpPostCard(post, section) }.getOrNull()?.let { items.add(it) }
            }
            val totalPages = runCatching {
                res.headers["X-WP-TotalPages"]?.toIntOrNull()
            }.getOrNull()
            val hasNext = totalPages?.let { page < it } ?: (arr.length() == 100)
            // v7: one card per series (group the wpPostCard results).
            groupSeriesCards(items) to hasNext
        }.getOrNull()
    }

    // ---------- home (v5: real listing pages + REST fallback) ----------

    /** Real listing page for a section, or null when none exists.
     * Movies, series and Anime have standalone listings (24
     * cards/page, /page/<N>/ pagination); Turkish and Horror do
     * not, so they keep the v4 WP REST API pagination. The Anime
     * slug is percent-encoded (decoded Arabic works in a browser,
     * the encoded form is what the server serves and what
     * app.get handles deterministically). */
    private fun listingBaseUrl(section: String): String? = when (section) {
        "أحدث الأفلام" -> "$mainUrl/movies/"
        "أحدث المسلسلات" -> "$mainUrl/series/"
        "Anime 🉐" -> "$mainUrl/%D8%B9%D8%A7%D9%84%D9%85-%D8%A7%D9%84%D8%A3%D9%86%D9%85%D9%8A/"
        else -> null
    }

    /**
     * Cards of a listing page (/movies/, /series/,
     * /عالم-الأنمي/): every <a> to watch=<id> holding an <h3>
     * title is a card (same shape as home cards). Dedup by
     * canonical watch URL — a card can appear twice on the page
     * (e.g. hero + grid). One bad card never kills the page.
     */
    private fun parseListingCards(doc: Document, section: String): List<SearchResponse> {
        val out = ArrayList<SearchResponse>()
        val seen = HashSet<String>()
        for (a in doc.select("a[href*=watch=]")) {
            if (a.selectFirst("h3") == null) continue
            val card = runCatching { buildCard(a, section) }.getOrNull() ?: continue
            if (!seen.add(card.url)) continue
            out.add(card)
        }
        // v7: one card per series on this page.
        return groupSeriesCards(out)
    }

    /** hasNext for a listing page: a link to the next page (its
     * href carries page/<N+1>) or a «التالي» link with a real
     * href (a disabled pager button with no href does not count). */
    private fun listingHasNext(doc: Document, page: Int): Boolean =
        doc.select("a[href]").any {
            val h = it.attr("href")
            h.contains("page/${page + 1}") ||
                (norm(it.text()).contains("التالي") && h.isNotBlank() && h != "#")
        }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        // v5: movies, series and Anime have real listing pages
        // (24 cards/page, /page/<N>/). Turkish + Horror keep the
        // v4 WP REST API (no standalone pages exist for them).
        // /main/ HTML is the last-resort fallback for page 1 only.
        val listing = listingBaseUrl(request.name)
        if (listing != null) {
            // v6: FIVE listing pages per load (24 cards each = ~120
            // cards), so each sideways scroll shows many more cards
            // and paging keeps going through the thousands of
            // pages. getMainPage page N covers listing pages
            // (N-1)*5+1 .. N*5. Fetched SEQUENTIALLY (the site is
            // flaky and rate-limits) — a failed page is skipped,
            // the batch is NOT aborted, and /main/ is the fallback
            // only when ALL five fail. hasNext comes from the last
            // successfully fetched page in the batch.
            val n = if (page < 1) 1 else page
            val items = ArrayList<SearchResponse>()
            val seen = HashSet<String>()
            var lastOkPage = -1
            var lastOkDoc: Document? = null
            val firstListing = (n - 1) * 5 + 1
            for (lp in firstListing..firstListing + 4) {
                val url = if (lp <= 1) listing else "$listing/page/$lp/"
                val res = runCatching {
                    app.get(url, headers = browserHeaders, interceptor = cloudflareKiller)
                }.getOrNull()
                if (res == null || res.code != 200) continue
                for (card in parseListingCards(res.document, request.name)) {
                    if (seen.add(card.url)) items.add(card)
                }
                lastOkPage = lp
                lastOkDoc = res.document
            }
            if (lastOkDoc != null) {
                // v7: group WITHIN the batch — a series whose
                // episodes span several listing pages still appears
                // once (grouping per page alone would leave one card
                // per page for it).
                return newHomePageResponse(
                    request.name, groupSeriesCards(items),
                    hasNext = listingHasNext(lastOkDoc, lastOkPage)
                )
            }
            // All five listing fetches failed — fall through to
            // the /main/ HTML fallback for page 1 below.
        } else {
            val cats = runCatching { wpCategories() }.getOrNull()
            val cat = cats?.let { matchCategory(request.name, it) }
            if (cat != null) {
                val rest = runCatching { wpCategoryPosts(cat.id, page, request.name) }.getOrNull()
                if (rest != null) {
                    if (rest.first.isNotEmpty() || page > 1) {
                        return newHomePageResponse(request.name, rest.first, hasNext = rest.second)
                    }
                    // Empty page 1: fall through to the /main/ HTML below.
                }
            }
        }
        if (page > 1) return newHomePageResponse(request.name, emptyList(), hasNext = false)
        val res = runCatching {
            app.get(request.data, headers = browserHeaders, interceptor = cloudflareKiller)
        }.getOrNull()
        if (res == null || res.code != 200) {
            return newHomePageResponse(request.name, emptyList(), hasNext = false)
        }
        val items = parseSectionCards(res.document, request.name)
        return newHomePageResponse(request.name, items, hasNext = false)
    }

    // ---------- search (v4: WP REST API) ----------

    override suspend fun search(query: String, page: Int): SearchResponseList? {
        if (query.isBlank() || page < 1) {
            return emptyList<SearchResponse>().toNewSearchResponseList(false)
        }
        // v4: the WP REST API (the ?s= HTML page has no next-page
        // link — only a JS "عرض المزيد" button — so only page 1 was
        // ever shown). Falls back to the ?s= HTML search when the
        // REST call fails.
        val rest = runCatching { wpSearchPosts(query, page) }.getOrNull()
        if (rest != null) return rest
        return searchHtml(query, page)
    }

    /** Dedupe key: normalized title (episode number stripped) +
     * episode number — the site has many duplicate posts per
     * episode with different ids. */
    private fun searchKey(title: String, epNum: Int): String {
        var t = arabicNorm(title)
        t = t.replace(Regex("""الحلقة\s*\d{1,4}"""), "")
            .replace(Regex("""(?i)\bEP\s*\d{1,4}"""), "")
        t = t.replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim().replace(Regex("\\s+"), " ")
        return "$t|$epNum"
    }

    /** Search through the WP REST API. Null on any failure (the
     * caller falls back to the ?s= HTML search). Retries once after
     * a short sleep on non-200, like loadLinks does. */
    private suspend fun wpSearchPosts(query: String, page: Int): SearchResponseList? {
        val q = URLEncoder.encode(query, "UTF-8")
        val url = "$mainUrl/wp-json/wp/v2/posts?search=$q&per_page=100&page=$page&_embed=1"
        var res = runCatching {
            app.get(url, headers = browserHeaders, interceptor = cloudflareKiller)
        }.getOrNull()
        if (res == null || res.code != 200) {
            Thread.sleep(1200)
            res = runCatching {
                app.get(url, headers = browserHeaders, interceptor = cloudflareKiller)
            }.getOrNull() ?: res
        }
        if (res == null || res.code != 200) return null
        val arr = JSONArray(res.text)
        val items = ArrayList<SearchResponse>()
        for (i in 0 until arr.length()) {
            val post = arr.optJSONObject(i) ?: continue
            runCatching { wpPostCard(post, "") }.getOrNull()?.let { items.add(it) }
        }
        // Dedupe by normalized title + episode number (the same
        // episode can appear several times with different ids).
        val seen = HashSet<String>()
        val fresh = items.filter { card ->
            val epNum = Regex("""الحلقة\s*(\d{1,4})""").find(card.name)
                ?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex("""(?i)\bEP\s*(\d{1,4})""").find(card.name)
                    ?.groupValues?.get(1)?.toIntOrNull() ?: 0
            seen.add(searchKey(card.name, epNum))
        }
        val totalPages = runCatching {
            res.headers["X-WP-TotalPages"]?.toIntOrNull()
        }.getOrNull()
        val hasNext = totalPages?.let { page < it } ?: (arr.length() == 100)
        // v7: one card per series (episodes of one series share one
        // poster — no duplicate cards under the episode's name).
        return groupSeriesCards(fresh).toNewSearchResponseList(hasNext)
    }

    /** The ?s= HTML search (v1-v3 behaviour), kept as the fallback
     * when the REST search fails. */
    private suspend fun searchHtml(query: String, page: Int): SearchResponseList? {
        val q = URLEncoder.encode(query, "UTF-8")
        val url = if (page <= 1) "$mainUrl/?s=$q" else "$mainUrl/?s=$q&paged=$page"
        val res = runCatching {
            app.get(url, headers = browserHeaders, interceptor = cloudflareKiller)
        }.getOrNull() ?: return emptyList<SearchResponse>().toNewSearchResponseList(false)
        if (res.code != 200) return emptyList<SearchResponse>().toNewSearchResponseList(false)
        val doc = res.document
        val items = ArrayList<SearchResponse>()
        // Search results are cards in the same shape as home cards.
        // The section is unknown here, so the type comes from the title.
        for (a in doc.select("a[href*=watch=]")) {
            if (a.selectFirst("h3") == null) continue
            val card = runCatching { buildCard(a, "") }.getOrNull()
            if (card != null) items.add(card)
        }
        // Deduplicate by URL (the same title can appear twice).
        val seen = HashSet<String>()
        val fresh = items.filter { seen.add(it.url) }
        // hasNext comes from the pager only: a link to the next page.
        val hasNext = doc.select("a[href]").any {
            it.attr("href").contains("paged=${page + 1}")
        } || doc.select("a").any { norm(it.text()).contains("التالي") }
        // v7: one card per series.
        return groupSeriesCards(fresh).toNewSearchResponseList(hasNext)
    }

    // ---------- detail ----------

    private val watchIdRegex = Regex("""watch=(\d+)""")

    private fun watchId(url: String): String? =
        watchIdRegex.find(url)?.groupValues?.get(1)

    /** Plot + poster from the WordPress post JSON (content is the story text). */
    private suspend fun wpPostInfo(id: String): Pair<String?, String?> {
        return runCatching {
            val postText = app.get(
                "$mainUrl/wp-json/wp/v2/posts/$id",
                headers = browserHeaders, interceptor = cloudflareKiller
            ).text
            val post = JSONObject(postText)
            val content = post.optJSONObject("content")?.optString("rendered").orEmpty()
            val plot = content.replace(Regex("<[^>]+>"), " ")
                .replace(Regex("\\s+"), " ").trim().ifBlank { null }
            var poster: String? = null
            val mediaId = post.optInt("featured_media", 0)
            if (mediaId != 0) {
                val mediaText = app.get(
                    "$mainUrl/wp-json/wp/v2/media/$mediaId",
                    headers = browserHeaders, interceptor = cloudflareKiller
                ).text
                poster = JSONObject(mediaText).optString("source_url").ifBlank { null }
            }
            plot to poster
        }.getOrNull() ?: (null to null)
    }

    /** True when the element (or its parent) is marked as the
     * active/selected tab or button (class tokens, red-ish style,
     * or aria-selected/aria-pressed). */
    private fun isActiveTab(el: Element): Boolean {
        val clsTokens = (el.attr("class") + " " + (el.parent()?.attr("class") ?: ""))
            .lowercase().split(Regex("\\s+")).toSet()
        val style = (el.attr("style") + " " + (el.parent()?.attr("style") ?: "")).lowercase()
        return "active" in clsTokens || "current" in clsTokens ||
            "selected" in clsTokens || "act" in clsTokens ||
            style.contains("red") || style.contains("#e00") || style.contains("#f00") ||
            el.attr("aria-selected") == "true" || el.attr("aria-pressed") == "true"
    }

    /** Season of the ACTIVE season button (v4): the episode links
     * carry no season — the active (red) button is the only season
     * context. Short own text only, so the long page title (which
     * also names a season) never matches. Null when no button is
     * marked active. */
    private fun activeSeasonButton(doc: Document): Int? {
        for (el in doc.allElements) {
            val own = norm(el.ownText())
            if (own.isBlank() || own.length > 24) continue
            val s = seasonFromText(own) ?: continue
            if (isActiveTab(el)) return s
        }
        return null
    }

    /**
     * Best-effort extraction of (season, episode, watch URL) triples
     * from script text: a watch=<id> URL whose surrounding text names
     * a season («موسم N», "season":N, 'season':N) and an episode
     * («الحلقة N» or EP N). Adds only pairs not already collected
     * (the site swaps seasons via JS, so other seasons' links may
     * only exist as script data, never as <a> elements).
     */
    private fun parseScriptEpisodes(
        js: String, episodes: MutableList<Episode>, seenEp: MutableSet<String>,
        seriesTitle: String
    ) {
        val watchRe = Regex("""watch=(\d+)""")
        val seasonRe = Regex("""(?:الموسم|موسم)\s*(\d{1,2})|["']?season["']?\s*:\s*(\d{1,2})""")
        // Episode number: «الحلقة N» / «EP N», or the JSON key
        // "episode":N / episode:N. The nearest marker BEFORE the URL
        // wins (the first one in a wide window belongs to a previous
        // episode); a marker after the URL is the fallback.
        val epRe = Regex("""(?:الحلقة|EP)\s*(\d{1,4})|["']?episode["']?\s*:\s*(\d{1,4})""", RegexOption.IGNORE_CASE)
        for (m in watchRe.findAll(js)) {
            val id = m.groupValues[1]
            val start = maxOf(0, m.range.first - 400)
            val end = minOf(js.length, m.range.last + 400)
            val before = js.substring(start, m.range.first)
            val after = js.substring(m.range.last, end)
            val season = seasonRe.findAll(before).lastOrNull()?.let {
                it.groupValues[1].ifBlank { it.groupValues[2] }.toIntOrNull()
            } ?: seasonRe.find(after)?.let {
                it.groupValues[1].ifBlank { it.groupValues[2] }.toIntOrNull()
            } ?: continue
            val epNum = epRe.findAll(before).lastOrNull()?.let {
                it.groupValues[1].ifBlank { it.groupValues[2] }.toIntOrNull()
            } ?: epRe.find(after)?.let {
                it.groupValues[1].ifBlank { it.groupValues[2] }.toIntOrNull()
            } ?: continue
            val key = "$season:$epNum"
            if (!seenEp.add(key)) continue
            val epUrl = fixUrl("$mainUrl/watch=$id/")
            episodes.add(
                newEpisode(subData(epUrl, seriesTitle, season, epNum)) {
                    this.name = "الحلقة $epNum"
                    this.season = season
                    this.episode = epNum
                }
            )
        }
    }

    /**
     * Best-effort (v5): season buttons may carry the other seasons'
     * episode data in their own attributes or in a nearby container
     * (data-season, an id/class like season-2, a season number in
     * onclick, a data-episodes JSON, or a hidden per-season episode
     * list inside the button's container). For every element that
     * names a season, search its attribute values and its own HTML
     * for watch=<id> URLs and add each one with that season and
     * the episode number found nearest the URL (EP N / «الحلقة N»
     * / "episode":N). Adds only pairs not already collected.
     * data-id is deliberately NOT read as a season (it is a post
     * id), but its value is still scanned for watch= URLs like
     * every other attribute. Never breaks the <a> parsing.
     */
    private fun parseSeasonButtonData(
        doc: Document, episodes: MutableList<Episode>, seenEp: MutableSet<String>,
        seriesTitle: String
    ) {
        val watchRe = Regex("""watch=(\d+)""")
        val epRe = Regex("""(?:الحلقة|EP)\s*(\d{1,4})|["']?episode["']?\s*:\s*(\d{1,4})""", RegexOption.IGNORE_CASE)
        val seasonAttrRe = Regex("""(?:season|الموسم)[-_ ]?(\d{1,2})""", RegexOption.IGNORE_CASE)
        val onclickSeasonRe = Regex("""(?:season|الموسم)\s*[=:(\[]\s*(\d{1,2})""")
        for (el in doc.allElements) {
            // Season for this element: data-season first, then an
            // id/class like season-2, then its own label text, then
            // a season number inside onclick. Skip the element
            // entirely when it names no season (its HTML is only
            // read for elements that do — the page is large).
            val season = el.attr("data-season").toIntOrNull()
                ?: seasonAttrRe.find(el.attr("id") + " " + el.attr("class"))
                    ?.groupValues?.get(1)?.toIntOrNull()
                ?: run {
                    val own = norm(el.ownText())
                    if (own.isNotBlank() && own.length <= 24) seasonFromText(own) else null
                }
                ?: onclickSeasonRe.find(el.attr("onclick"))
                    ?.groupValues?.get(1)?.toIntOrNull()
                ?: continue
            // Text blobs that may hold this season's episode URLs:
            // every attribute value with a watch= URL + the
            // element's own HTML (covers a hidden per-season
            // episode list inside a container).
            val blobs = ArrayList<String>()
            for (attr in el.attributes()) {
                val v = attr.value
                if (v.contains("watch=")) blobs.add(v)
            }
            val ownHtml = el.html()
            if (ownHtml.contains("watch=")) blobs.add(ownHtml)
            if (blobs.isEmpty()) continue
            for (blob in blobs) {
                for (m in watchRe.findAll(blob)) {
                    val id = m.groupValues[1]
                    val start = maxOf(0, m.range.first - 400)
                    val end = minOf(blob.length, m.range.last + 400)
                    val before = blob.substring(start, m.range.first)
                    val after = blob.substring(m.range.last, end)
                    val epNum = epRe.findAll(before).lastOrNull()?.let {
                        it.groupValues[1].ifBlank { it.groupValues[2] }.toIntOrNull()
                    } ?: epRe.find(after)?.let {
                        it.groupValues[1].ifBlank { it.groupValues[2] }.toIntOrNull()
                    } ?: continue
                    val key = "$season:$epNum"
                    if (!seenEp.add(key)) continue
                    val epUrl = fixUrl("$mainUrl/watch=$id/")
                    episodes.add(
                        newEpisode(subData(epUrl, seriesTitle, season, epNum)) {
                            this.name = "الحلقة $epNum"
                            this.season = season
                            this.episode = epNum
                        }
                    )
                }
            }
        }
    }

    private fun seasonFromText(text: String): Int? {
        Regex("""(?:الموسم|موسم)\s*(\d{1,2})""").find(text)
            ?.groupValues?.get(1)?.toIntOrNull()?.let { return it }
        val ordinals = mapOf(
            "الاول" to 1, "الأول" to 1, "الثاني" to 2, "الثالث" to 3, "الرابع" to 4,
            "الخامس" to 5, "السادس" to 6, "السابع" to 7, "الثامن" to 8,
            "التاسع" to 9, "العاشر" to 10
        )
        for ((word, num) in ordinals) {
            if (text.contains("الموسم $word") || text.contains("موسم $word")) return num
        }
        return null
    }

    override suspend fun load(url: String): LoadResponse {
        val res = runCatching {
            app.get(url, headers = browserHeaders, referer = "$mainUrl/main/", interceptor = cloudflareKiller)
        }.getOrNull() ?: throw ErrorLoadingException("CinaMana: watch page did not load")
        if (res.code != 200) throw ErrorLoadingException("CinaMana: watch page HTTP ${res.code}")
        val doc = res.document
        val rawTitle = doc.selectFirst("meta[property=\"og:title\"]")?.attr("content")?.trim()
            ?: norm(doc.title())
        if (rawTitle.isBlank()) throw ErrorLoadingException("CinaMana: no title")
        val title = cleanTitle(rawTitle)
        if (title.isBlank()) throw ErrorLoadingException("CinaMana: no title")
        val year = yearOf(rawTitle)
        val isAnime = rawTitle.contains("انمي")
        // Title packed into the loadLinks data for the subtitle gear
        // (v8): the clean series name (season/episode markers
        // stripped) for episodes, the title itself for movies.
        val subTitle = seriesNameFromTitle(rawTitle) ?: title

        // Rating from the page text (the «القصة» card carries «IMDB X.Y»).
        val pageText = doc.text()
        val imdb = Regex("""IMDB\s*([0-9]+(?:\.[0-9]+)?)""").find(pageText)?.groupValues?.get(1)

        // Poster priority (v4): the detail page has NO poster <img>
        // and the first background-image on the page is a shared/site
        // image — so (1) WP featured_media, (2) og:image, (3) a
        // background-image ONLY as a last resort, preferring one whose
        // filename matches the WP/og poster, else the LAST uploads
        // background on the page (never the first). When WP or og
        // gives a poster, no background-image is used at all.
        var plot: String? = null
        var wpPoster: String? = null
        val id = watchId(url)
        if (id != null) {
            val (wpPlot, wpP) = wpPostInfo(id)
            if (plot == null) plot = wpPlot
            wpPoster = wpP
        }
        val ogPoster = fixUrlNull(doc.selectFirst("meta[property=\"og:image\"]")?.attr("content"))
        var poster: String? = wpPoster ?: ogPoster
        if (poster == null) {
            val targetNames = listOfNotNull(wpPoster, ogPoster)
                .map { fileNameOf(it) }.filter { it.isNotBlank() }.toSet()
            val bgUploads = ArrayList<String>()
            for (el in doc.select("[style]")) {
                val style = el.attr("style")
                if (!style.contains("url(")) continue
                val m = bgUrlRegex.find(style) ?: continue
                val u = fixUrlNull(m.groupValues[1].trim()) ?: continue
                if (u.contains("uploads")) bgUploads.add(u)
            }
            poster = bgUploads.firstOrNull { fileNameOf(it) in targetNames }
                ?: bgUploads.lastOrNull()
        }
        val fullPlot = if (imdb != null) {
            if (plot != null) "IMDB $imdb — $plot" else "IMDB $imdb"
        } else {
            plot
        }

        // Episodes: only inside the «الحلقات والمواسم» section. Walk in
        // document order using each element's OWN text for the section
        // boundaries (ancestor text would match too early), stop at the
        // «مقترحات لك» recommendations (other series' episodes).
        // v4: dedup by (season, episode) — S1E1, S2E1, S3E1 are
        // different episodes (v3 dropped all but the first by number
        // alone). The season is tracked while walking: the initial
        // season is the ACTIVE season button (episode links carry no
        // season), and a season label updates it before the following
        // episode links. Episode numbers are «الحلقة N» or «EP N».
        val episodes = ArrayList<Episode>()
        val seenEp = HashSet<String>()
        var inEpSection = false
        val activeSeason = activeSeasonButton(doc)
        var season = activeSeason ?: seasonFromText(rawTitle) ?: 1
        for (el in doc.allElements) {
            val own = norm(el.ownText())
            if (!inEpSection) {
                if (own.contains("الحلقات")) {
                    inEpSection = true
                    seasonFromText(own)?.let { season = it }
                }
                continue
            }
            if (own.contains("مقترحات لك")) break
            if (el.tagName() == "h2" && own.isNotBlank() &&
                !own.contains("الحلقات") && !own.contains("الحلقة")
            ) break
            // Season tracking: a season button/label updates the
            // current season before the following episode links.
            // Only an ACTIVE-marked label updates it when an active
            // button was detected (the buttons are listed 1..3, so
            // taking the last one would wrongly force season 3);
            // with no active button anywhere, the last label wins.
            if (own.isNotBlank() && own.length <= 24) {
                seasonFromText(own)?.let { s ->
                    if (isActiveTab(el) || activeSeason == null) season = s
                }
            }
            if (el.tagName() != "a") continue
            val href = el.attr("href")
            if (!href.contains("watch=")) continue
            val linkText = norm(el.text())
            val epNum = Regex("""الحلقة\s*(\d{1,4})""").find(linkText)
                ?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex("""(?i)\bEP\s*(\d{1,4})""").find(linkText)
                    ?.groupValues?.get(1)?.toIntOrNull() ?: continue
            // Dedup by (season, episode) — the same episode can appear
            // twice with different ids; keep the FIRST id per pair.
            if (!seenEp.add("$season:$epNum")) continue
            val epUrl = fixUrl(href)
            episodes.add(
                newEpisode(subData(epUrl, subTitle, season, epNum)) {
                    this.name = "الحلقة $epNum"
                    this.season = season
                    this.episode = epNum
                }
            )
        }
        // Best-effort: other seasons' links may only exist as script
        // data (the site swaps the list via JS). Never breaks the
        // <a> parsing above.
        for (script in doc.select("script")) {
            val js = script.data().ifBlank { script.html() }
            if (js.isBlank()) continue
            runCatching { parseScriptEpisodes(js, episodes, seenEp, subTitle) }
        }
        // Best-effort (v5): season buttons may carry the other
        // seasons' episode data in their attributes or a nearby
        // container (data-season, season-N id/class, onclick,
        // data-episodes JSON, hidden per-season list).
        runCatching { parseSeasonButtonData(doc, episodes, seenEp, subTitle) }
        // Best-effort (v7): if only ONE season was found, ask the WP
        // REST API for more episodes of this series — the site's
        // search index holds episode posts the watch page does not
        // list (the season buttons swap the list via JS, so other
        // seasons' links may not be in the page at all). One
        // attempt, silent on failure. Only for series/anime
        // (episodes.isNotEmpty() — a movie has no episodes).
        if (episodes.isNotEmpty()) {
            val seasonsFound = episodes.mapNotNull { it.season }.toSet()
            if (seasonsFound.size < 2) {
                runCatching {
                    val seriesName = seriesNameFromTitle(rawTitle) ?: title
                    val q = URLEncoder.encode(seriesName, "UTF-8")
                    val res = app.get(
                        "$mainUrl/wp-json/wp/v2/posts?search=$q&per_page=100&_embed=1",
                        headers = browserHeaders, interceptor = cloudflareKiller
                    )
                    if (res.code == 200) {
                        val arr = JSONArray(res.text)
                        for (i in 0 until arr.length()) {
                            val post = arr.optJSONObject(i) ?: continue
                            val postTitle = stripHtml(
                                post.optJSONObject("title")?.optString("rendered").orEmpty()
                            )
                            val link = post.optString("link").trim()
                            if (!link.contains("watch=")) continue
                            val s = seasonFromText(postTitle) ?: 1
                            val epNum = Regex("""الحلقة\s*(\d{1,4})""").find(postTitle)
                                ?.groupValues?.get(1)?.toIntOrNull()
                                ?: Regex("""(?i)\bEP\s*(\d{1,4})""").find(postTitle)
                                    ?.groupValues?.get(1)?.toIntOrNull()
                                ?: Regex("""(\d{1,3})\s*$""").find(postTitle)
                                    ?.groupValues?.get(1)?.toIntOrNull() ?: continue
                            if (!seenEp.add("$s:$epNum")) continue
                            val epUrl = watchId(link)?.let { "$mainUrl/watch=$it/" } ?: fixUrl(link)
                            episodes.add(
                                newEpisode(subData(epUrl, subTitle, s, epNum)) {
                                    this.name = "الحلقة $epNum"
                                    this.season = s
                                    this.episode = epNum
                                }
                            )
                        }
                    }
                }
            }
        }
        // Seasons stacked under each other: strictly (season,
        // episode) order — S1 E1..En, then S2, then S3.
        episodes.sortWith(compareBy({ it.season ?: 1 }, { it.episode ?: 0 }))

        return if (episodes.isNotEmpty()) {
            newTvSeriesLoadResponse(
                title, url,
                if (isAnime) TvType.Anime else TvType.TvSeries,
                episodes
            ) {
                this.posterUrl = poster
                this.plot = fullPlot
                this.year = year
            }
        } else {
            newMovieLoadResponse(
                title, url,
                if (isAnime) TvType.Anime else TvType.Movie,
                subData(url, title, null, null)
            ) {
                this.posterUrl = poster
                this.plot = fullPlot
                this.year = year
            }
        }
    }

    // ---------- subtitle gear (3 modes, v8) ----------
    // Pattern: Goojara's emitSubs (IMDb suggest -> OpenSubtitles v3
    // Strem endpoint -> sync-first ranking) + the MovieBoxIN dual
    // flow (relay /relay/mergesubs first, local merge + /relay/store
    // fallback, singles when neither merge works) + AnimeSubs'
    // local VTT parse/merge helpers. Ready tracks only — NO machine
    // translation in v8. Best-effort: emitSubs never throws and
    // loadLinks calls it inside runCatching, so subtitles can never
    // block video.

    private val relayBase = "https://anime-subs-relay.mysdhj00-del.deno.net"

    /** Subtitle lookups go through the app's HTTP client (app.get),
     * the robust path on the phone (Goojara v19 lesson). Returns
     * null on any failure. */
    private suspend fun httpGetText(url: String): String? {
        return runCatching {
            app.get(url, headers = browserHeaders).text.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    /** Packs url + title + season/episode into the loadLinks data
     * string (Goojara subData pattern) so emitSubs knows the title
     * without refetching the watch page. */
    private fun subData(url: String, title: String, season: Int?, ep: Int?): String {
        val enc = URLEncoder.encode(title, "UTF-8")
        return url + "|||" + enc + "|||" + (season?.toString() ?: "") + "|||" +
            (ep?.toString() ?: "")
    }

    private data class SubPack(
        val url: String,
        val title: String,
        val season: Int?,
        val ep: Int?
    )

    private fun parseSubData(data: String): SubPack {
        val parts = data.split("|||")
        if (parts.size < 2) return SubPack(data, "", null, null)
        val real = parts.getOrNull(0) ?: data
        val title = parts.getOrNull(1)?.let {
            runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrDefault("")
        }.orEmpty()
        val season = parts.getOrNull(2)?.toIntOrNull()
        val ep = parts.getOrNull(3)?.toIntOrNull()
        return SubPack(real, title, season, ep)
    }

    /** Latin title candidates for the IMDb suggest lookup: strips
     * Arabic script and site words, drops a trailing year, and
     * adds a variant with a trailing 1-2 digit number stripped
     * (an episode number left behind by the title). Arabic-only
     * titles yield no candidates — no subtitles for them. */
    private fun latinTitleCandidates(title: String): List<String> {
        var t = title.replace(Regex("""[\u0600-\u06FF]+"""), " ")
        t = t.replace(Regex("""(?i)\b(mtarjm|mudblj|online|web-dl|bluray|hd|hdts|hdcam|webdl)\b"""), " ")
        t = t.replace(Regex("""[^A-Za-z0-9 :'\-!.,]+"""), " ")
        t = t.replace(Regex("""\s+"""), " ").trim()
        t = t.replace(Regex("""\s+(19|20)\d\d\s*$"""), "").trim()
        if (t.isBlank()) return emptyList()
        val out = mutableListOf(t)
        Regex("""\s+\d{1,2}$""").find(t)?.let {
            val stripped = t.substring(0, it.range.first).trim()
            if (stripped.isNotBlank()) out += stripped
        }
        return out
    }

    /** IMDb id via the key-free suggest endpoint, filtered by kind
     * (TV series vs feature) and year; falls back to the other
     * kind when nothing matches. */
    private suspend fun resolveImdbId(latinTitle: String, year: Int?, wantSeries: Boolean): String? {
        val bucket = latinTitle.firstOrNull()?.lowercaseChar() ?: return null
        val q = URLEncoder.encode(latinTitle, "UTF-8")
        val json = httpGetText(
            "https://v2.sg.media-imdb.com/suggestion/$bucket/$q.json"
        ) ?: return null
        val arr = runCatching {
            JSONObject(json).optJSONArray("d")
        }.getOrNull() ?: return null
        val want = if (wantSeries) "TV series" else "feature"
        val other = if (wantSeries) "feature" else "TV series"
        var fallback: String? = null
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isBlank()) continue
            val kind = o.optString("q")
            if (fallback == null && kind == other) fallback = id
            if (kind != want) continue
            if (year != null && o.has("y") && o.optInt("y") != year) continue
            return id
        }
        return fallback
    }

    /** Best OpenSubtitles file for one language, sync-first ranking. */
    private fun bestSubFor(arr: JSONArray, lang: String): String? {
        return rankedSubsFor(arr, lang).firstOrNull()
    }

    /** All OpenSubtitles files for one language, best score first. */
    private fun rankedSubsFor(arr: JSONArray, lang: String): List<String> {
        val scored = ArrayList<Pair<Int, String>>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("lang") != lang) continue
            val u = o.optString("url")
            if (u.isBlank()) continue
            var score = 0
            if (o.optInt("fpsMilli", 0) == 23976) score += 3
            val fmt = o.optString("releaseFormat")
            if (fmt == "BluRay" || fmt == "WEB") score += 2
            if (o.optString("SubEncoding") == "UTF-8") score += 1
            scored.add(score to u)
        }
        return scored.sortedByDescending { it.first }.map { it.second }
    }

    // ---------- subtitle content: parse / merge / store ----------
    // Local VTT helpers, adapted from AnimeSubs (same overlap-merge:
    // the Arabic cues overlapping each English cue are printed above
    // it, leftover Arabic cues appended, whole file re-sorted).

    class SubCue(
        val startMs: Long,
        val endMs: Long,
        val start: String,
        val end: String,
        val text: String
    )

    private fun subTsToMs(t: String): Long {
        val clean = t.trim().replace(',', '.')
        val parts = clean.split(":")
        val secParts = parts.last().split(".")
        val secs = secParts[0].toLongOrNull() ?: 0L
        val ms = (secParts.getOrNull(1) ?: "0").padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        var total = secs * 1000 + ms
        if (parts.size == 3) total += parts[0].toLongOrNull()?.times(3600000) ?: 0L
        if (parts.size >= 2) total += parts[parts.size - 2].toLongOrNull()?.times(60000) ?: 0L
        return total
    }

    private fun subFmtMs(ms: Long): String {
        val h = ms / 3600000
        val m = (ms % 3600000) / 60000
        val s = (ms % 60000) / 1000
        val r = ms % 1000
        return "%02d:%02d:%02d.%03d".format(h, m, s, r)
    }

    private fun parseSubCues(text: String): List<SubCue> {
        val norm = text.replace("\r\n", "\n").replace('\r', '\n')
        val tsRe = Regex("""(\d{1,2}:\d{2}(?::\d{2})?[.,]\d{3})\s*-->\s*(\d{1,2}:\d{2}(?::\d{2})?[.,]\d{3})""")
        val out = ArrayList<SubCue>()
        for (block in norm.split(Regex("""\n\s*\n"""))) {
            val lines = block.lines().filter { it.isNotBlank() }
            if (lines.isEmpty()) continue
            if (lines[0].startsWith("WEBVTT", ignoreCase = true)) continue
            if (lines[0].startsWith("NOTE") || lines[0].startsWith("STYLE") || lines[0].startsWith("REGION")) continue
            val tsIdx = lines.indexOfFirst { tsRe.containsMatchIn(it) }
            if (tsIdx < 0) continue
            val m = tsRe.find(lines[tsIdx]) ?: continue
            val body = cleanSubText(lines.drop(tsIdx + 1).joinToString("\n"))
            if (body.isEmpty()) continue
            val sMs = subTsToMs(m.groupValues[1])
            val eMs = subTsToMs(m.groupValues[2])
            out.add(SubCue(sMs, eMs, subFmtMs(sMs), subFmtMs(eMs), body))
        }
        return out
    }

    private fun buildSubVTT(cues: List<SubCue>, texts: List<String>? = null): String {
        val sb = StringBuilder("WEBVTT\n\n")
        for ((i, c) in cues.withIndex()) {
            sb.append(c.start).append(" --> ").append(c.end).append("\n")
            sb.append(texts?.getOrNull(i) ?: c.text).append("\n\n")
        }
        return sb.toString()
    }

    private fun mergeSubVTT(engText: String, araText: String): String {
        val eng = parseSubCues(engText)
        val ara = parseSubCues(araText)
        val used = HashSet<Int>()
        val merged = ArrayList<SubCue>()
        for (e in eng) {
            val parts = ArrayList<String>()
            for ((i, a) in ara.withIndex()) {
                if (i in used) continue
                if (a.startMs < e.endMs && a.endMs > e.startMs) {
                    used.add(i)
                    parts.add(a.text)
                }
            }
            val text = if (parts.isEmpty()) e.text else parts.joinToString(" ") + "\n" + e.text
            merged.add(SubCue(e.startMs, e.endMs, e.start, e.end, text))
        }
        for ((i, a) in ara.withIndex()) {
            if (i !in used) merged.add(a)
        }
        merged.sortBy { it.startMs }
        return buildSubVTT(merged)
    }

    private val win1252Special = mapOf(
        '€' to 0x80, '‚' to 0x82, 'ƒ' to 0x83, '„' to 0x84, '…' to 0x85, '†' to 0x86, '‡' to 0x87,
        'ˆ' to 0x88, '‰' to 0x89, 'Š' to 0x8A, '‹' to 0x8B, 'Œ' to 0x8C, 'Ž' to 0x8E,
        '‘' to 0x91, '’' to 0x92, '“' to 0x93, '”' to 0x94, '•' to 0x95, '–' to 0x96, '—' to 0x97,
        '˜' to 0x98, '™' to 0x99, 'š' to 0x9A, '›' to 0x9B, 'œ' to 0x9C, 'ž' to 0x9E, 'Ÿ' to 0x9F
    )

    private fun fixSubEncoding(str: String): String {
        val out = StringBuilder()
        var run = StringBuilder()
        fun flush() {
            if (run.isEmpty()) return
            val text = run.toString()
            run = StringBuilder()
            try {
                val bytes = ByteArray(text.length)
                for ((i, c) in text.withIndex()) {
                    val code = c.code
                    bytes[i] = when {
                        code < 0x100 -> code.toByte()
                        win1252Special.containsKey(c) -> win1252Special.getValue(c).toByte()
                        else -> { out.append(text); return }
                    }
                }
                val fixed = String(bytes, Charsets.UTF_8)
                if (fixed.contains('\uFFFD')) out.append(text)
                else if (fixed.any { it in '\u0600'..'\u06FF' }) out.append(fixed)
                else out.append(text)
            } catch (e: Exception) {
                out.append(text)
            }
        }
        for (c in str) {
            if (c.code < 0x100 || win1252Special.containsKey(c)) run.append(c)
            else { flush(); out.append(c) }
        }
        flush()
        return out.toString()
    }

    private fun cleanSubText(t: String): String {
        return fixSubEncoding(
            t.replace(Regex("""\{[^}]*\}"""), "")
                .replace("\\N", " ")
                .replace("\\n", " ")
                .replace(Regex("<[^>]+>"), "")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
        ).trim()
    }

    /** Fetches a subtitle file; returns its text only when it parses
     * into real cues. Plain app.get first, CloudflareKiller retry
     * second (the files live on public CDNs — the killer is only a
     * safety net). */
    private suspend fun fetchSubText(url: String): String {
        for (useKiller in listOf(false, true)) {
            try {
                val text = if (useKiller)
                    app.get(url, headers = browserHeaders, interceptor = cloudflareKiller).text
                else app.get(url, headers = browserHeaders).text
                if (text.isNotBlank() && parseSubCues(text).isNotEmpty()) return text
            } catch (e: Exception) {
            }
        }
        return ""
    }

    /** Hosts a finished VTT on the relay and returns its https URL. */
    private suspend fun storeSub(vtt: String): String? {
        return try {
            val res = app.post("$relayBase/relay/store", data = mapOf("vtt" to vtt))
            val url = JSONObject(res.text).optString("url")
            url.ifEmpty { null }
        } catch (e: Exception) {
            null
        }
    }

    /** Local merge fallback (MovieBoxIN mbEmitUnion rung 2): fetch
     * both tracks, merge cues on-device, host the merged VTT on the
     * relay. Returns the stored https URL, or null when any step
     * fails. */
    private suspend fun mergeAndStoreLocal(araUrl: String, engUrl: String): String? {
        return runCatching {
            val araText = fetchSubText(araUrl)
            if (araText.isBlank()) return null
            val engText = fetchSubText(engUrl)
            if (engText.isBlank()) return null
            val merged = mergeSubVTT(engText, araText)
            if (parseSubCues(merged).isEmpty()) return null
            storeSub(merged)
        }.getOrNull()
    }

    /** Emits subtitles for one title, gated by the gear mode. Never
     * throws — every failure returns a short marker instead. The
     * dual option is ONE combined track: the relay merges the ready
     * AR + best EN (the merge URL is checked for a real WEBVTT
     * answer first); if the relay fails, the local merge is tried;
     * if neither merge works, the AR and EN singles are emitted
     * separately rather than nothing. */
    private suspend fun emitSubs(
        title: String,
        season: Int?,
        ep: Int?,
        subtitleCallback: (SubtitleFile) -> Unit
    ): String {
        return try {
            val mode = CinaManaSubs.mode
            val year = yearOf(title)
            val wantSeries = season != null && ep != null
            var tt: String? = null
            for (candidate in latinTitleCandidates(title)) {
                tt = resolveImdbId(candidate, year, wantSeries)
                if (!tt.isNullOrBlank()) break
            }
            if (tt.isNullOrBlank()) return "sub:no-tt"
            val osUrl = if (wantSeries)
                "https://opensubtitles-v3.strem.io/subtitles/series/$tt:$season:$ep.json"
            else
                "https://opensubtitles-v3.strem.io/subtitles/movie/$tt.json"
            val json = httpGetText(osUrl) ?: return "sub:no-os"
            val arr = runCatching {
                JSONObject(json).optJSONArray("subtitles")
            }.getOrNull() ?: return "sub:no-match"
            val ara = bestSubFor(arr, "ara")
            val eng = bestSubFor(arr, "eng")
            when (mode) {
                "ar" -> {
                    if (ara != null) {
                        subtitleCallback(SubtitleFile("العربية", ara))
                        "sub:ar"
                    } else "sub:no-match"
                }
                "en" -> {
                    if (eng != null) {
                        subtitleCallback(SubtitleFile("English", eng))
                        "sub:en"
                    } else "sub:no-match"
                }
                else -> {
                    if (ara != null && eng != null) {
                        // (1) Relay merge first — checked for a real
                        // WEBVTT answer before it is emitted.
                        val mergeUrl = StringBuilder("$relayBase/relay/mergesubs?eng=")
                            .append(URLEncoder.encode(eng, "UTF-8"))
                            .append("&ara=")
                            .append(URLEncoder.encode(ara, "UTF-8"))
                            .toString()
                        val mergeOk = runCatching {
                            val r = app.get(mergeUrl, headers = browserHeaders)
                            r.code in 200..299 && r.text.contains("WEBVTT")
                        }.getOrDefault(false)
                        // The Arabic single is emitted alongside the
                        // dual (Goojara v20), so the menu also offers
                        // Arabic alone.
                        subtitleCallback(SubtitleFile("العربية", ara))
                        if (mergeOk) {
                            subtitleCallback(SubtitleFile("العربية + الإنجليزية", mergeUrl))
                            "sub:dual"
                        } else {
                            // (2) Local merge fallback for the same pair.
                            val stored = mergeAndStoreLocal(ara, eng)
                            if (stored != null) {
                                subtitleCallback(SubtitleFile("العربية + الإنجليزية", stored))
                                "sub:dual-local"
                            } else {
                                // Neither merge worked — singles only.
                                subtitleCallback(SubtitleFile("English", eng))
                                "sub:dual-fail"
                            }
                        }
                    } else if (ara != null) {
                        subtitleCallback(SubtitleFile("العربية", ara))
                        "sub:ar-only"
                    } else if (eng != null) {
                        subtitleCallback(SubtitleFile("English", eng))
                        "sub:en-only"
                    } else "sub:no-match"
                }
            }
        } catch (e: Exception) {
            "sub:err"
        }
    }

    // ---------- playback (DIAGNOSTIC v2) ----------

    private fun qualityOf(u: String): Int {
        val m = Regex("""(2160|1080|720|480|360|240|144)""").find(u)
            ?: return Qualities.Unknown.value
        return when (m.groupValues[1].toIntOrNull()) {
            2160 -> Qualities.P2160.value
            1080 -> Qualities.P1080.value
            720 -> Qualities.P720.value
            480 -> Qualities.P480.value
            360 -> Qualities.P360.value
            else -> Qualities.Unknown.value
        }
    }

    private fun hostOf(u: String): String {
        return runCatching {
            java.net.URI(u).host?.removePrefix("www.") ?: "direct"
        }.getOrDefault("direct")
    }

    private val mediaRegex =
        Regex("""(https?://[^\s"'<>\\]+\.(?:m3u8|mp4|webm|mov)[^\s"'<>\\]*)""", RegexOption.IGNORE_CASE)

    /** Best playable URL: master .m3u8 first, then any .m3u8, then .mp4. */
    private fun pickBest(urls: Collection<String>): String? {
        val clean = urls.mapNotNull { fixUrlNull(it.trim()) }
            .filter { it.startsWith("http") }.distinct()
        if (clean.isEmpty()) return null
        clean.firstOrNull { it.contains("master", ignoreCase = true) && it.contains(".m3u8") }?.let { return it }
        clean.firstOrNull { it.contains(".m3u8") }?.let { return it }
        clean.firstOrNull { it.contains(".mp4") }?.let { return it }
        return clean.firstOrNull()
    }

    /**
     * v3: every captured media URL, ordered — best (master .m3u8)
     * first, then the remaining .m3u8s, then .mp4s, then the rest.
     * Each one is emitted as its own source, so the user can try
     * every captured URL instead of only the best one.
     */
    private fun orderedMedia(urls: Collection<String>): List<String> {
        val clean = urls.mapNotNull { fixUrlNull(it.trim()) }
            .filter { it.startsWith("http") }.distinct()
        if (clean.isEmpty()) return emptyList()
        val best = pickBest(clean)
        val rest = clean.filter { it != best }
        val out = ArrayList<String>()
        if (best != null) out.add(best)
        out += rest.filter { it.lowercase().contains(".m3u8") }
        out += rest.filter { it.lowercase().contains(".mp4") }
        out += rest.filter {
            val l = it.lowercase()
            !l.contains(".m3u8") && !l.contains(".mp4")
        }
        return out
    }

    /**
     * v3: source name by host; a second URL on the same host gets the
     * quality appended ("host 720p"), a further one gets an index
     * ("host 720p #2") — every source stays distinguishable.
     */
    private fun uniqueSourceName(u: String, used: MutableSet<String>): String {
        val host = hostOf(u)
        val qLabel = when (qualityOf(u)) {
            Qualities.P2160.value -> "2160p"
            Qualities.P1080.value -> "1080p"
            Qualities.P720.value -> "720p"
            Qualities.P480.value -> "480p"
            Qualities.P360.value -> "360p"
            else -> null
        }
        var name = host
        if (!used.add(name)) {
            name = if (qLabel != null) "$host $qLabel" else host
            var n = 2
            while (!used.add(name)) {
                name = if (qLabel != null) "$host $qLabel #$n" else "$host #$n"
                n++
            }
        }
        return name
    }

    /** One WebView sniff run over a watch page. */
    private data class SniffResult(
        val found: Set<String>,
        val intercepted: Set<String>,
        val ajaxHits: Set<String>,
        val domFound: String?,
        val domIframes: Set<String>,
        val webviewCode: String,
        val cookies: String?,
        val cfClearance: Boolean
    )

    /**
     * fetch/XHR hook, injected at onPageFinished (and re-injected before
     * every DOM read). Clones every response and reports bodies that
     * carry a playlist or video file through the Android bridge. The
     * network interception below already catches direct .m3u8/.mp4
     * requests; this hook is for JSON bodies (admin-ajax / wp-json)
     * whose response text carries the stream URL.
     */
    private val hookJs = """
        (function(){function rep(u,t){try{if(t&&(t.indexOf('.m3u8')>=0||t.indexOf('.mp4')>=0)){Android.onFetch(String(u||''),String(t).slice(0,200000));}}catch(e){}}try{var of=window.fetch;window.fetch=function(){var a=arguments;var u=a[0];var s=(typeof u==='string')?u:(u&&u.url?u.url:'');return of.apply(this,a).then(function(r){try{r.clone().text().then(function(t){rep(s,t);}).catch(function(){});}catch(e){}return r;});};}catch(e){}try{var ox=XMLHttpRequest.prototype.open;XMLHttpRequest.prototype.open=function(m,u){this._u=u;return ox.apply(this,arguments);};var os=XMLHttpRequest.prototype.send;XMLHttpRequest.prototype.send=function(){var self=this;try{this.addEventListener('load',function(){try{rep(self._u,self.responseText);}catch(e){}});}catch(e){}return os.apply(this,arguments);};}catch(e){}})();
    """.trimIndent()

    /**
     * Live DOM probe, run after onPageFinished + 3s (and once more a
     * few seconds later when nothing was found yet). Reads the Vidstack
     * player element, every <video>/<source>, iframes, the player's
     * shadow-DOM video, and window keys that look video-related.
     * Returns a JSON string.
     */
    private val domProbeJs = """
        (function(){var o={mp:null,vs:[],srcs:[],ifr:[],keys:[]};try{var m=document.querySelector('media-player');if(m){o.mp=m.getAttribute('src')||m.getAttribute('data-src')||'';}}catch(e){}try{var vs=document.querySelectorAll('video');for(var i=0;i<vs.length;i++){o.vs.push(vs[i].currentSrc||vs[i].src||'');}}catch(e){}try{var ss=document.querySelectorAll('source');for(var i=0;i<ss.length;i++){o.srcs.push(ss[i].src||'');}}catch(e){}try{var fr=document.querySelectorAll('iframe');for(var i=0;i<fr.length;i++){o.ifr.push(fr[i].src||'');}}catch(e){}try{var m2=document.querySelector('media-player');if(m2&&m2.shadowRoot){var v=m2.shadowRoot.querySelector('video');if(v){o.vs.push('SHADOW:'+(v.currentSrc||v.src||''));}}}catch(e){}try{for(var k in window){if(/video|player|source|stream/i.test(k)){try{var val=window[k];if(typeof val==='string'&&val.length>0&&val.length<500){o.keys.push(k+'='+val);}}catch(e){}}}}catch(e){}return JSON.stringify(o);})();
    """.trimIndent()

    /** Play click, for players that only fetch the stream on Play. */
    private val clickJs = """
        (function(){try{var b=document.querySelector('media-play-button')||document.querySelector('button[aria-label="Play"]')||document.querySelector('.media-play-button');if(b){b.click();return 'clicked';}var v=document.querySelector('video');if(v){v.play();return 'played';}var m=document.querySelector('media-player');if(m){m.click();return 'mp';}return 'noclick';}catch(e){return 'err';}})();
    """.trimIndent()

    /**
     * Decodes one DOM-probe result (a JSON-encoded string from
     * evaluateJavascript) into (direct media URLs, iframe srcs).
     */
    private fun parseDomResult(result: String?): Pair<Set<String>, Set<String>> {
        if (result.isNullOrBlank() || result == "null") return emptySet<String>() to emptySet<String>()
        val decoded = try {
            (org.json.JSONTokener(result).nextValue() as? String ?: result).replace("\\/", "/")
        } catch (_: Exception) {
            result.replace("\\/", "/")
        }
        val media = LinkedHashSet<String>()
        mediaRegex.findAll(decoded).forEach { media.add(it.groupValues[1]) }
        val iframes = LinkedHashSet<String>()
        try {
            val obj = JSONObject(decoded)
            val arr = obj.optJSONArray("ifr")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i).trim()
                    if (s.startsWith("http")) iframes.add(s)
                }
            }
        } catch (_: Exception) {}
        return media to iframes
    }

    /**
     * PRIMARY (v2): load the watch page in a WebView so its JavaScript
     * runs and Turnstile passes, then capture the runtime-built video
     * URL from the live network layer (shouldInterceptRequest), from
     * hooked fetch/XHR response bodies, from console messages, and
     * from a live DOM read. Adapted from TurkMood's proven warm-up
     * sniff (invisible 1x1 WebView on the UI thread, latch + single
     * countdown, UI-thread cleanup). No warm-up phase here — the watch
     * page itself is the target. Finishes early ~2s after the first
     * media hit (grace so a master playlist can follow a media one),
     * hard timeout 22s, latch 25s. Returns webviewCode ok / fail /
     * na-noctx / na-exc / na-mainthread.
     */
    private fun sniffWatchPage(pageUrl: String): SniffResult {
        // loadLinks must never run this on the UI thread: the latch
        // would deadlock with the WebView posts.
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return SniffResult(
                emptySet(), emptySet(), emptySet(), null, emptySet(),
                "na-mainthread", null, false
            )
        }
        val found = Collections.synchronizedSet(LinkedHashSet<String>())
        val intercepted = Collections.synchronizedSet(LinkedHashSet<String>())
        val ajaxHits = Collections.synchronizedSet(LinkedHashSet<String>())
        val domIframes = Collections.synchronizedSet(LinkedHashSet<String>())
        var domFound: String? = null
        var webviewCode = "na-noctx"
        var pageCookies: String? = null
        var cfClearance = false
        val latch = CountDownLatch(1)
        val done = AtomicBoolean(false)
        val gracePosted = AtomicBoolean(false)
        fun finish() {
            if (done.compareAndSet(false, true)) latch.countDown()
        }
        val mainHandler = Handler(Looper.getMainLooper())
        var timeoutRunnable: Runnable? = null
        var graceRunnable: Runnable? = null
        var domRunnable: Runnable? = null
        var clickRunnable: Runnable? = null
        var domFollowupRunnable: Runnable? = null
        var webViewRef: WebView? = null
        var dialogRef: Dialog? = null
        var decorRef: ViewGroup? = null
        val cleaned = AtomicBoolean(false)
        fun cleanupOnUi() {
            if (!cleaned.compareAndSet(false, true)) return
            try { timeoutRunnable?.let { mainHandler.removeCallbacks(it) } } catch (_: Exception) {}
            try { graceRunnable?.let { mainHandler.removeCallbacks(it) } } catch (_: Exception) {}
            try { domRunnable?.let { mainHandler.removeCallbacks(it) } } catch (_: Exception) {}
            try { clickRunnable?.let { mainHandler.removeCallbacks(it) } } catch (_: Exception) {}
            try { domFollowupRunnable?.let { mainHandler.removeCallbacks(it) } } catch (_: Exception) {}
            try { webViewRef?.stopLoading() } catch (_: Exception) {}
            try { webViewRef?.destroy() } catch (_: Exception) {}
            try { if (dialogRef?.isShowing == true) dialogRef?.dismiss() } catch (_: Exception) {}
            try { decorRef?.removeView(webViewRef) } catch (_: Exception) {}
        }
        fun scheduleGrace() {
            if (gracePosted.compareAndSet(false, true)) {
                graceRunnable = Runnable { finish() }
                mainHandler.postDelayed(graceRunnable!!, 2000L)
            }
        }
        val junkHost = listOf(
            "google", "facebook", "gstatic", "googletagmanager",
            "twitter", "instagram", "doubleclick"
        )
        fun looksLikeMedia(u: String): Boolean {
            val lower = u.lowercase()
            if (!lower.contains(".m3u8") && !lower.contains(".mp4") &&
                !lower.contains(".mpd") && !lower.contains(".webm") &&
                !lower.contains(".mov")
            ) return false
            if (junkHost.any { lower.contains(it) }) return false
            return true
        }
        // Context: plugin-injected first, then the app context.
        val appCtx = appContext ?: runCatching { CloudStreamApp.context }.getOrNull()
        val act = appCtx as? Activity
        val dialogAct: Activity? = if (act != null && !act.isFinishing) act else null
        val ctx: Context? = when {
            dialogAct != null -> dialogAct
            appCtx != null && appCtx !is Activity -> appCtx
            else -> null
        }
        if (ctx == null) {
            return SniffResult(
                emptySet(), emptySet(), emptySet(), null, emptySet(),
                "na-noctx", null, false
            )
        }
        webviewCode = "fail"
        try {
            mainHandler.post {
                try {
                    val webView = WebView(ctx)
                    webViewRef = webView
                    webView.settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        databaseEnabled = true
                        mediaPlaybackRequiresUserGesture = false
                        mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                        blockNetworkImage = true
                        userAgentString = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
                    }
                    webView.addJavascriptInterface(object {
                        @JavascriptInterface
                        fun onFetch(u: String, body: String) {
                            try {
                                val m = mediaRegex.findAll(body.replace("\\/", "/"))
                                    .map { it.groupValues[1] }.toSet()
                                if (m.isNotEmpty()) {
                                    found += m
                                    scheduleGrace()
                                }
                            } catch (_: Exception) {}
                        }
                    }, "Android")
                    webView.webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(msg: ConsoleMessage?): Boolean {
                            try {
                                val m = mediaRegex.findAll(msg?.message() ?: "")
                                    .map { it.groupValues[1] }.toSet()
                                if (m.isNotEmpty()) {
                                    found += m
                                    scheduleGrace()
                                }
                            } catch (_: Exception) {}
                            return super.onConsoleMessage(msg)
                        }
                    }
                    var domReads = 0
                    fun domRead() {
                        if (domReads >= 3) return
                        domReads++
                        try { webView.evaluateJavascript(hookJs, null) } catch (_: Exception) {}
                        try {
                            webView.evaluateJavascript(domProbeJs) { result ->
                                try {
                                    val (media, iframes) = parseDomResult(result)
                                    if (media.isNotEmpty()) {
                                        if (domFound == null) domFound = pickBest(media)
                                        found += media
                                        scheduleGrace()
                                    }
                                    if (iframes.isNotEmpty()) domIframes += iframes
                                    // One follow-up read when still nothing.
                                    if (found.isEmpty() && domReads < 3) {
                                        try {
                                            domFollowupRunnable = Runnable { domRead() }
                                            mainHandler.postDelayed(domFollowupRunnable!!, 5000L)
                                        } catch (_: Exception) {}
                                    }
                                } catch (_: Exception) {}
                            }
                        } catch (_: Exception) {}
                    }
                    webView.webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): android.webkit.WebResourceResponse? {
                            try {
                                val u = request?.url?.toString() ?: ""
                                val lower = u.lowercase()
                                if (lower.contains("admin-ajax.php") || lower.contains("wp-json")) {
                                    ajaxHits.add(u)
                                }
                                if (looksLikeMedia(u)) {
                                    intercepted.add(u)
                                    found.add(u)
                                    scheduleGrace()
                                }
                            } catch (_: Exception) {}
                            return super.shouldInterceptRequest(view, request)
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            super.onPageFinished(view, url)
                            try {
                                val u = url ?: ""
                                if (!u.contains("watch=")) return
                                webviewCode = "ok"
                                try { pageCookies = CookieManager.getInstance().getCookie(mainUrl) } catch (_: Exception) {}
                                try { cfClearance = (pageCookies ?: "").contains("cf_clearance") } catch (_: Exception) {}
                                try { view?.evaluateJavascript(hookJs, null) } catch (_: Exception) {}
                                try { domRunnable?.let { mainHandler.removeCallbacks(it) } } catch (_: Exception) {}
                                domRunnable = Runnable { domRead() }
                                mainHandler.postDelayed(domRunnable!!, 3000L)
                                try { clickRunnable?.let { mainHandler.removeCallbacks(it) } } catch (_: Exception) {}
                                clickRunnable = Runnable {
                                    try {
                                        if (found.isEmpty()) {
                                            view?.evaluateJavascript(clickJs, null)
                                            try { domRunnable?.let { mainHandler.removeCallbacks(it) } } catch (_: Exception) {}
                                            domRunnable = Runnable { domRead() }
                                            mainHandler.postDelayed(domRunnable!!, 2000L)
                                        }
                                    } catch (_: Exception) {}
                                }
                                mainHandler.postDelayed(clickRunnable!!, 3500L)
                            } catch (_: Exception) {}
                        }
                    }
                    // Attach: invisible 1x1 dialog on an Activity, else
                    // the decor view, else a bare application-context
                    // WebView (never a "no activity" exit).
                    if (dialogAct != null) {
                        try {
                            val dialog = Dialog(dialogAct)
                            dialogRef = dialog
                            dialog.setCancelable(false)
                            dialog.setCanceledOnTouchOutside(false)
                            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
                            dialog.window?.apply {
                                setBackgroundDrawableResource(android.R.color.transparent)
                                setDimAmount(0f)
                                clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                                addFlags(
                                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                )
                                attributes = attributes?.apply {
                                    width = 1; height = 1; x = -10000; y = -10000
                                    gravity = Gravity.START or Gravity.TOP
                                }
                            }
                            dialog.setContentView(webView, ViewGroup.LayoutParams(1, 1))
                            dialog.show()
                        } catch (_: Exception) {
                            try {
                                val decor = dialogAct.window?.decorView as? ViewGroup
                                decorRef = decor
                                decor?.addView(webView, ViewGroup.LayoutParams(1, 1))
                            } catch (_: Exception) {}
                        }
                    }
                    timeoutRunnable = Runnable { finish() }
                    mainHandler.postDelayed(timeoutRunnable!!, 22000L)
                    webView.loadUrl(pageUrl)
                } catch (_: Exception) {
                    webviewCode = "na-exc"
                    finish()
                }
            }
        } catch (_: Exception) {
            webviewCode = "na-exc"
            finish()
        }
        latch.await(25, TimeUnit.SECONDS)
        try { mainHandler.post { cleanupOnUi() } } catch (_: Exception) {}
        return SniffResult(
            found.toSet(), intercepted.toSet(), ajaxHits.toSet(),
            domFound, domIframes.toSet(), webviewCode, pageCookies, cfClearance
        )
    }

    // ---------- static fallback ----------

    private data class StaticResult(
        val candidates: Set<String>,
        val ajaxUrl: String?,
        val nonceField: String?,
        val nonce: String?,
        val dataPostId: String?
    )

    private fun decodeB64(s: String): String? {
        var t = s.trim()
        val mod = t.length % 4
        if (mod != 0) t += "=".repeat(4 - mod)
        for (flags in listOf(Base64.DEFAULT, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)) {
            try {
                val bytes = Base64.decode(t, flags)
                val out = String(bytes, Charsets.UTF_8)
                if (out.isNotBlank()) return out
            } catch (_: IllegalArgumentException) {}
        }
        return null
    }

    /**
     * Static scan of one watch page's HTML: the v1 five patterns plus
     * named config keys (video_url / embed_url / file / source),
     * config-object windows (videoData / playerConfig / sources /
     * playlist), and Base64 blobs that decode to http(s) (aHR0c…).
     * Also pulls the admin-ajax endpoint + nonce + post id for the
     * single POST attempt.
     */
    private fun staticScan(html: String): StaticResult {
        val candidates = LinkedHashSet<String>()
        // v1 pattern 1: player element src.
        Regex(
            """<media-player[^>]*?\s(?:src|data-src)\s*=\s*["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        ).findAll(html).forEach { m -> candidates += m.groupValues[1].trim() }
        // v1 pattern 2: direct HLS playlists.
        Regex("""https?://[^\s"'<>\\]+\.m3u8(\?[^\s"'<>\\]*)?""")
            .findAll(html).forEach { m -> candidates += m.value }
        // v1 pattern 3: direct mp4 files.
        Regex("""https?://[^\s"'<>\\]+\.mp4(\?[^\s"'<>\\]*)?""")
            .findAll(html).forEach { m -> candidates += m.value }
        // v1 pattern 4: JS file/src assignments.
        Regex("""(?:"file"|'file'|src)\s*:\s*["'](https?://[^"']+)["']""")
            .findAll(html).forEach { m -> candidates += m.groupValues[1].trim() }
        // v1 pattern 5: <source> / <video> tags.
        Regex(
            """<(?:source|video)[^>]*?\ssrc\s*=\s*["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        ).findAll(html).forEach { m -> candidates += m.groupValues[1].trim() }
        // v2: named config keys.
        Regex("""["']?(?:video_url|embed_url|videoUrl|embedUrl|file|source)["']?\s*[:=]\s*["'](https?://[^"']+)["']""")
            .findAll(html).forEach { m -> candidates += m.groupValues[1].trim() }
        // v2: config-object windows (videoData / playerConfig / sources
        // / playlist) — scan the text right after each key.
        for (key in listOf("videoData", "playerConfig", "sources", "playlist")) {
            var idx = html.indexOf(key)
            var guard = 0
            while (idx >= 0 && guard < 5) {
                val end = minOf(html.length, idx + 8000)
                mediaRegex.findAll(html.substring(idx, end)).forEach { candidates += it.groupValues[1] }
                idx = html.indexOf(key, idx + key.length)
                guard++
            }
        }
        // v2: Base64 blobs that decode to http(s) — "aHR0c" is the
        // Base64 head of "http". Bounded to 20 decodes.
        var decodedCount = 0
        for (m in Regex("""aHR0c[A-Za-z0-9+/]{8,}={0,2}""").findAll(html)) {
            if (decodedCount >= 20) break
            val decoded = decodeB64(m.value) ?: continue
            decodedCount++
            mediaRegex.findAll(decoded).forEach { candidates += it.groupValues[1] }
            val u = decoded.trim()
            if (u.startsWith("http") && (u.contains(".m3u8") || u.contains(".mp4"))) candidates += u
        }
        // Keep only usable video URLs (same junk rules as v1).
        val junkExt = listOf(
            ".js", ".css", ".png", ".jpg", ".jpeg", ".gif", ".webp",
            ".svg", ".ico", ".woff", ".woff2", ".ttf"
        )
        val junkHost = listOf(
            "google", "facebook", "gstatic", "googletagmanager",
            "twitter", "instagram"
        )
        val kept = candidates.mapNotNull { raw ->
            val u = fixUrlNull(raw.trim()) ?: return@mapNotNull null
            if (!u.startsWith("http")) return@mapNotNull null
            val lower = u.lowercase()
            if (junkExt.any { lower.substringBefore("?").endsWith(it) }) return@mapNotNull null
            if (junkHost.any { lower.contains(it) }) return@mapNotNull null
            if (u.contains("cinamana.online") && !lower.contains(".m3u8") && !lower.contains(".mp4")) return@mapNotNull null
            u
        }.toSet()
        // Admin-ajax endpoint + nonce + post id for the single POST.
        val ajaxUrl = Regex("""ajaxurl\s*[:=]\s*["']([^"']+)["']""").find(html)?.groupValues?.get(1)?.trim()
            ?: if (html.contains("admin-ajax.php")) "$mainUrl/wp-admin/admin-ajax.php" else null
        var nonceField: String? = null
        var nonce: String? = null
        Regex("""["']?(nonce|security|_ajax_nonce|_wpnonce)["']?\s*[:=]\s*["']([A-Za-z0-9]{6,})["']""").find(html)?.let {
            nonceField = it.groupValues[1]
            nonce = it.groupValues[2]
        }
        if (nonce == null) {
            Regex("""data-nonce\s*=\s*["']([^"']+)["']""").find(html)?.let {
                nonceField = "nonce"
                nonce = it.groupValues[1]
            }
        }
        val dataPostId = Regex("""data-(?:post-id|post|id)\s*=\s*["'](\d+)["']""").find(html)?.groupValues?.get(1)
        return StaticResult(kept, ajaxUrl, nonceField, nonce, dataPostId)
    }

    private suspend fun fetchWatchHtml(url: String): Pair<String, String?> {
        var res = runCatching {
            app.get(url, headers = browserHeaders, referer = "$mainUrl/main/", interceptor = cloudflareKiller)
        }.getOrNull()
        if (res == null || res.code != 200) {
            Thread.sleep(1200)
            res = runCatching {
                app.get(url, headers = browserHeaders, referer = "$mainUrl/main/", interceptor = cloudflareKiller)
            }.getOrNull() ?: res
        }
        if (res == null) return "err" to null
        return res.code.toString() to (if (res.code == 200) runCatching { res.text }.getOrNull() else null)
    }

    private fun parseCookies(header: String?): Map<String, String> {
        if (header.isNullOrBlank()) return emptyMap()
        val out = HashMap<String, String>()
        for (part in header.split(";")) {
            val p = part.trim()
            val eq = p.indexOf("=")
            if (eq > 0) {
                val k = p.substring(0, eq).trim()
                val v = p.substring(eq + 1).trim()
                if (k.isNotBlank()) out[k] = v
            }
        }
        return out
    }

    /**
     * ONE admin-ajax POST (never a loop of actions): action get_video
     * with the post id and the nonce from the page, in the same session
     * as the WebView (its cookies are passed through). Returns the
     * HTTP code and the body (or null). A 0 / 403 body ends the
     * attempt — it is reported in the DEBUG line, not retried.
     */
    private suspend fun tryAdminAjax(
        ajaxUrl: String,
        postId: String,
        nonceField: String,
        nonce: String,
        pageUrl: String,
        cookieHeader: String?
    ): Pair<Int, String?> {
        val form = mapOf("action" to "get_video", "post_id" to postId, nonceField to nonce)
        val headers = HashMap<String, String>()
        headers.putAll(browserHeaders)
        headers["X-Requested-With"] = "XMLHttpRequest"
        val cookies = parseCookies(cookieHeader)
        return try {
            val res = if (cookies.isNotEmpty()) {
                app.post(ajaxUrl, data = form, referer = pageUrl, headers = headers, cookies = cookies)
            } else {
                app.post(ajaxUrl, data = form, referer = pageUrl, headers = headers)
            }
            val body = runCatching { res.text }.getOrNull()
            res.code to body
        } catch (_: Exception) {
            -1 to null
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        return try {
            loadLinksInner(data, isCasting, subtitleCallback, callback)
        } catch (e: Throwable) {
            // Never die silently: the failure becomes a visible DEBUG
            // source instead of "no links".
            runCatching {
                callback(
                    newExtractorLink(
                        "CinaMana",
                        "DBG v2 crash ${e.javaClass.simpleName}",
                        "http://127.0.0.1/cinamana-debug",
                        ExtractorLinkType.M3U8
                    ) { this.quality = Qualities.Unknown.value }
                )
            }
            true
        }
    }

    private suspend fun loadLinksInner(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        // v8: unpack the loadLinks data (url + title + season +
        // episode, packed by load()) and emit subtitles FIRST —
        // best-effort, never blocks video: a subtitle failure only
        // means no subtitles, the video flow below still runs.
        val sub = parseSubData(data)
        val url = sub.url
        if (sub.title.isNotBlank()) {
            runCatching { emitSubs(sub.title, sub.season, sub.ep, subtitleCallback) }
        }
        // Phase A — WebView sniff (primary): let the page's JS run and
        // intercept the live traffic + read the live DOM.
        val sniff = sniffWatchPage(url)
        val allMedia = LinkedHashSet<String>()
        allMedia += sniff.found
        var best = pickBest(allMedia)
        val domStatus = if (sniff.domFound != null) "found" else "none"
        var ajaxStatus = "none"
        var fetchCode = "wv"
        var embedUrl: String? = null
        // Phase B — static fallback (only when the WebView found
        // nothing): the v1 patterns plus config keys and Base64 blobs.
        if (best == null) {
            val (code, html) = fetchWatchHtml(url)
            fetchCode = code
            if (html != null) {
                val st = staticScan(html)
                allMedia += st.candidates
                best = pickBest(allMedia)
                // Phase C — ONE admin-ajax attempt (only when nothing
                // was found yet and the page gave us an endpoint +
                // nonce + post id).
                if (best == null && st.ajaxUrl != null && st.nonce != null) {
                    val postId = st.dataPostId ?: watchId(url)
                    if (postId != null) {
                        val (ajaxCode, ajaxBody) = tryAdminAjax(
                            st.ajaxUrl, postId, st.nonceField ?: "nonce", st.nonce, url, sniff.cookies
                        )
                        ajaxStatus = "get_video:$ajaxCode"
                        if (ajaxCode in 200..299 && ajaxBody != null) {
                            val bodyText = ajaxBody.replace("\\/", "/")
                            val ajaxMedia = LinkedHashSet<String>()
                            mediaRegex.findAll(bodyText).forEach { ajaxMedia.add(it.groupValues[1]) }
                            allMedia += ajaxMedia
                            best = pickBest(allMedia)
                            if (best == null) {
                                val emb = Regex(""""(?:embed(?:_url)?|url|src)"\s*:\s*"(https?://[^"]+)"""")
                                    .find(bodyText)?.groupValues?.get(1)
                                    ?: Regex("""<iframe[^>]+src\s*=\s*["'](https?://[^"']+)["']""")
                                        .find(bodyText)?.groupValues?.get(1)
                                if (emb != null) embedUrl = emb
                            }
                        }
                    }
                }
            }
        }
        // A DOM iframe (embed) is the last resort when no direct media
        // turned up anywhere.
        if (best == null && embedUrl == null && sniff.domIframes.isNotEmpty()) {
            embedUrl = sniff.domIframes.firstOrNull { !it.contains("cinamana.online") }
                ?: sniff.domIframes.firstOrNull()
        }
        // v3: EVERY captured media URL is its own source (master
        // first), so the user can try each one. Each link carries the
        // WebView session cookies — v2 proved the CDN rejects the
        // player's cookie-less direct request — plus the site Origin.
        // Cap at 8 emitted video sources.
        val cookieHeader = sniff.cookies?.takeIf { it.isNotBlank() }
        val videoHeaders = HashMap<String, String>()
        videoHeaders.putAll(browserHeaders)
        videoHeaders["Origin"] = "https://cinamana.online"
        if (cookieHeader != null) videoHeaders["Cookie"] = cookieHeader
        var m3u8Count = 0
        var mp4Count = 0
        for (u in allMedia) {
            val lower = u.lowercase()
            if (lower.contains(".m3u8")) m3u8Count++
            if (lower.contains(".mp4")) mp4Count++
        }
        val ordered = orderedMedia(allMedia).take(8)
        val usedNames = HashSet<String>()
        var emittedSources = 0
        for (u in ordered) {
            val lower = u.lowercase()
            val type = if (lower.contains(".m3u8")) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            callback(
                newExtractorLink("CinaMana", uniqueSourceName(u, usedNames), u, type) {
                    this.referer = url
                    this.headers = videoHeaders
                    this.quality = qualityOf(u)
                }
            )
            emittedSources++
        }
        // Embed URL: resolve through the stock extractors (only when
        // no direct media was emitted).
        if (emittedSources == 0 && embedUrl != null) {
            runCatching { loadExtractor(embedUrl, url, subtitleCallback, callback) }
        }
        // DEBUG lines (always emitted, unroutable — never a playable clip).
        val firstDom = best?.let { hostOf(it) } ?: "none"
        val dbgV1 = if (fetchCode == "err") {
            "DBG v1 fetch=err cand=0 m3u8=0 mp4=0 dom=none"
        } else {
            "DBG v1 fetch=$fetchCode cand=${allMedia.size} m3u8=$m3u8Count mp4=$mp4Count dom=$firstDom"
        }
        callback(
            newExtractorLink(
                "CinaMana",
                dbgV1,
                "http://127.0.0.1/cinamana-debug",
                ExtractorLinkType.M3U8
            ) { this.quality = Qualities.Unknown.value }
        )
        val ckFlag = if (cookieHeader != null && emittedSources > 0) 1 else 0
        val dbgV2 = "DBG v2 webview=${sniff.webviewCode} intercept=${sniff.intercepted.size} dom=$domStatus ajax=$ajaxStatus ajaxhit=${sniff.ajaxHits.size} ck=$ckFlag src=$emittedSources"
        callback(
            newExtractorLink(
                "CinaMana",
                dbgV2,
                "http://127.0.0.1/cinamana-debug",
                ExtractorLinkType.M3U8
            ) { this.quality = Qualities.Unknown.value }
        )
        return true
    }
}
