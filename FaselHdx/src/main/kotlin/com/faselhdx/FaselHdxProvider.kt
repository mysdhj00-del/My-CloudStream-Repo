package com.faselhdx

import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TrailerData
import com.lagradost.cloudstream3.TvType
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
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/**
 * FaselHdx (faselhd.cc — entered via https://web12518x.faselhdx.life/main,
 * which 302-redirects to https://www.faselhd.cc/main) provider for
 * CloudStream 3. Built on the Brestj architecture (same template family
 * of provider: mainPageOf + grouped cards + episode detection + the
 * three-stage loadLinks chain + Trailer v4), but against THIS site's own
 * URL shapes, verified live 2026-12-05 via the page text:
 *
 *  - Lists: /main (latest news/episodes/movies/Asian episodes/anime/best
 *    series), /movies, /series, /episodes, /anime — WordPress pagination
 *    /page/{n}/ (verified: /movies/page/2/ shows a different list than
 *    /movies; ?page=2 does NOT paginate).
 *  - Detail: /movies/{slug} (film, carries "رقم الفيلم: #N"),
 *    /series/{slug} (series), /episodes/{slug} (single episode,
 *    "مسلسل X الموسم N – الحلقة M"), /anime/{slug} (anime series,
 *    carries "رقم المسلسل: #N" and "الحلقات: N حلقة").
 *  - Series pages link their episodes as /episodes/{slug}-الحلقة-{n}.
 *  - Search: /?s={q} (WordPress standard; the search page title
 *    "لقد بحثت عن" confirms the param — the text crawl showed no
 *    result rows, so search is implemented but UNVERIFIED on-device).
 *  - Playback: detail pages carry a "سيرفرات المشاهدة" (watch servers)
 *    section, but the server markup is not visible in text extraction
 *    (JS-rendered or attribute-driven). loadLinks therefore collects
 *    embeds from EVERY markup shape in the raw HTML (iframes, anchors,
 *    button data attributes, onclick handlers, raw URLs) and runs the
 *    Brestj three-stage chain: built-in extractors, phone-side dig
 *    (packed-JS unpacker + direct file extraction), then the relay
 *    resolver. The phone is the judge for whether the servers sit in
 *    the initial HTML.
 *  - Cloudflare: the site answers EVERY plain request with CF "Just a
 *    moment..." 403 (verified from the sandbox). EVERY fetch goes
 *    through CloudflareKiller (same pattern as EgyDead v26+ / CinaMana),
 *    and sequentialMainPage = true so a parallel section burst cannot
 *    fire several concurrent WebView solves.
 *  - v2 (2026-12-05): on-device v1 DEBUG was "FaselHdx v1 | page=200 |
 *    embeds=0 | scan=0" and the page "does not open directly, waits a
 *    long time". Two fixes. (1) PLAYBACK: the v1 collector only took
 *    iframes / data-embed-url / data-url+data-src with "/e/" or
 *    "/embed", and it DROPPED every same-domain URL — so a player page
 *    or a server button whose URL uses another path (/v/, /f/,
 *    /watch, /player) or a different data attribute was invisible.
 *    v2 widens the net: every data-* attribute, <script> blocks,
 *    same-domain player pages (/player /embed /watch /play /server),
 *    and known video hosts by name regardless of path. The exact
 *    server markup is still unconfirmed from the sandbox (the raw
 *    HTML cannot be fetched there — CF blocks every server-side
 *    fetch; the live-browser read is still owed), so v2 also logs
 *    the page structure in DEBUG (id=, srv=, dat=, scr=, same=) for
 *    the next phone test to name the real shape. (2) SLOWNESS: the
 *    CloudflareKiller was a per-provider lazy instance, so every
 *    provider recreation wiped the WebView cookies (its init calls
 *    removeAllCookies) and dropped the cached cf_clearance, forcing
 *    a fresh WebView solve; v2 holds ONE killer in a companion
 *    object (one clearance per app process). load() and loadLinks()
 *    also fetched the same detail page twice; v2 caches the detail
 *    text by URL and reuses it in loadLinks.
 *  - Every request carries an Android-Chrome header set.
 *  - No playable DEBUG/test link anywhere: the DEBUG source uses the
 *    unroutable 127.0.0.1 address (the player auto-advances to the next
 *    mirror on a source error, so a real test clip could play as if it
 *    were the episode).
 */
class FaselHdxProvider : MainAPI() {
    override var mainUrl = "https://www.faselhd.cc"
    override var name = "FaselHdx"
    override var lang = "ar"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Anime)
    override val hasMainPage = true
    override val hasQuickSearch = false
    override var sequentialMainPage = true

    companion object {
        // v2 — ONE CloudflareKiller per app process. The library's
        // killer wipes ALL WebView cookies in its init and keeps the
        // cf_clearance in an in-memory per-instance map, so a
        // per-provider instance loses the clearance (and forces a
        // fresh WebView solve) whenever the provider is recreated.
        // A companion singleton solves once and reuses the ~10-min
        // session for every fetch in the process.
        private val cloudflareKiller by lazy { CloudflareKiller() }
    }

    // Detail page cache (v2): load() and loadLinks() used to fetch the
    // SAME detail page twice; the second fetch reuses the text here
    // (keyed by URL) so opening a title costs one fetch, not two.
    private var cachedDetailUrl: String? = null
    private var cachedDetailText: String? = null

    private val browserHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36",
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8",
        "Accept-Language" to "ar-EG,ar;q=0.9,en-US;q=0.8,en;q=0.7",
        "sec-ch-ua" to "\"Not_A Brand\";v=\"8\", \"Chromium\";v=\"120\", \"Google Chrome\";v=\"120\"",
        "sec-ch-ua-mobile" to "?1",
        "sec-ch-ua-platform" to "\"Android\"",
        "Upgrade-Insecure-Requests" to "1"
    )

    private val relayBase = "https://egydead-stremio.onrender.com"

    // Sections mirror the site's own list pages.
    override val mainPage = mainPageOf(
        "$mainUrl/main" to "أحدث الإضافات",
        "$mainUrl/movies" to "الأفلام",
        "$mainUrl/series" to "المسلسلات",
        "$mainUrl/episodes" to "الحلقات",
        "$mainUrl/anime" to "الأنمي",
    )

    // Per-section set of card URLs already emitted, so sideways scrolling
    // shows every page exactly once: a past-the-end page that clamps to
    // the last page adds zero NEW cards and the lane stops instead of
    // looping on repeats.
    private val seenBySection = HashMap<String, HashSet<String>>()

    // Per-section set of series core names already emitted: a later page
    // may carry the same series under a different episode URL, so the URL
    // set alone cannot stop series repeats.
    private val seenSeriesBySection = HashMap<String, HashSet<String>>()

    // ---------- helpers ----------

    private fun cleanTitle(raw: String): String = raw
        .trim()
        .replace(Regex("""\s+"""), " ")
        .removePrefix("مشاهدة")
        .trim()
        .replace(Regex("""\s*\|.*$"""), "")
        .replace(Regex("""\s+اون لاين\s*$"""), "")
        .replace(Regex("""\s+-\s+فاصل إعلاني\s*$"""), "")
        .trim()

    private fun isAnimeTitle(title: String): Boolean =
        title.contains("انمي") || title.contains("أنمي") || title.contains("كرتون")

    /** Text that must never become a title: a duration badge, a view
     * count, or a bare quality tag. */
    private fun isJunkTitleText(text: String): Boolean {
        if (text.isBlank()) return true
        if (Regex("""^\d+:\d+(:\d+)?$""").matches(text)) return true
        if (Regex("""^[\d,٬\s]+$""").matches(text)) return true
        return false
    }

    /**
     * The clean title of one card anchor. The card body carries quality /
     * genre / rating / view-count metadata around the title, so the anchor
     * text alone is unreliable — prefer the img alt (which carries the
     * clean title on this site, e.g. "مسلسل The Rainmaker الموسم الثاني –
     * الحلقة 8"), then the anchor's title attribute, then the anchor text
     * cut from the "فيلم "/"مسلسل "/"انمي " marker.
     */
    private fun cardTitle(a: Element): String? {
        val alt = a.selectFirst("img")?.attr("alt")?.trim().orEmpty()
        if (alt.isNotBlank() && !isJunkTitleText(alt)) return cleanTitle(alt)
        val attr = a.attr("title").trim()
        if (attr.isNotBlank() && !isJunkTitleText(attr)) return cleanTitle(attr)
        val text = a.text().trim().replace(Regex("""\s+"""), " ")
        if (isJunkTitleText(text)) return null
        for (marker in listOf("فيلم ", "مسلسل ", "انمي ", "أنمي ")) {
            val idx = text.indexOf(marker)
            if (idx >= 0) return cleanTitle(text.substring(idx))
        }
        return cleanTitle(text).ifBlank { null }
    }

    /**
     * Merges one card's anchors (all sharing one detail URL) into a
     * single SearchResponse: the poster may live on a different anchor
     * than the title.
     */
    private fun List<Element>.toCard(href: String): SearchResponse? {
        var poster: String? = null
        for (a in this) {
            val img = a.selectFirst("img") ?: continue
            poster = fixUrlNull(img.attr("data-src"))
                ?: fixUrlNull(img.attr("data-lazy-src"))
                ?: fixUrlNull(img.attr("src"))?.takeIf { !it.contains("blank") && !it.contains("pixel") }
            if (poster != null) break
        }
        var title: String? = null
        for (a in this) {
            title = cardTitle(a)
            if (!title.isNullOrBlank()) break
        }
        if (title.isNullOrBlank()) return null
        val year = Regex("""(19|20)\d{2}""").find(title)?.value?.toIntOrNull()
        return buildCard(title, href, poster, year)
    }

    /** Builds the typed card for a title, shared by toCard and the
     * series-grouping step (which retitles a card to its series core). */
    private fun buildCard(title: String, href: String, poster: String?, year: Int?): SearchResponse {
        val isSeries = title.contains("مسلسل") || title.contains("الحلقة") || title.contains("الموسم")
        return when {
            isAnimeTitle(title) ->
                newAnimeSearchResponse(title, href, TvType.Anime) {
                    this.posterUrl = poster
                    this.year = year
                }
            isSeries ->
                newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                    this.posterUrl = poster
                    this.year = year
                }
            else ->
                newMovieSearchResponse(title, href, TvType.Movie) {
                    this.posterUrl = poster
                    this.year = year
                }
        }
    }

    /**
     * The series a card belongs to, or null when the card is not a series
     * episode (no "الحلقة" in its title). Drops the season part, the
     * episode tail ("– الحلقة 8", "الحلقة 12 والأخيرة") and the
     * مترجمة/مدبلجة tails — so every episode of one series maps to the
     * same key.
     */
    private fun seriesCoreKey(title: String): String? {
        if (!title.contains("الحلقة")) return null
        var s = title
        s = s.replace(Regex("""\s*الموسم\s.*$"""), "")
        s = s.replace(Regex("""\s*–\s*الحلقة\s.*$"""), "")
        s = s.replace(Regex("""\s*الحلقة\s.*$"""), "")
        s = s.replace(Regex("""\s+((مترجمة|مدبلجة|مترجم|مدبلج|HD)\s*)+$"""), "")
        s = s.trim()
        return s.ifBlank { null }
    }

    private fun Document.parseCards(): List<SearchResponse> {
        // Group every detail anchor by its URL, then merge each group
        // into one card (poster + title may live on different anchors).
        val byUrl = LinkedHashMap<String, MutableList<Element>>()
        select("a[href]").forEach { a ->
            val raw = a.attr("href").trim()
            if (raw.isBlank()) return@forEach
            val href = fixUrl(raw)
            val isDetail = href.contains("/movies/") || href.contains("/series/") ||
                href.contains("/episodes/") || href.contains("/anime/")
            if (!isDetail) return@forEach
            // Skip in-page anchors and the short-link copies.
            if (href.contains("#")) return@forEach
            byUrl.getOrPut(href) { mutableListOf() } += a
        }
        val merged = ArrayList<SearchResponse>()
        for ((href, anchors) in byUrl) {
            val item = runCatching { anchors.toCard(href) }.getOrNull() ?: continue
            merged += item
        }
        // ONE card per series: episode cards of the same series collapse
        // into the first (topmost = latest) episode's card, retitled to
        // the series core name. Movies are never grouped.
        val out = ArrayList<SearchResponse>()
        val seenSeries = HashSet<String>()
        for (item in merged) {
            val key = seriesCoreKey(item.name)
            if (key == null) {
                out += item
                continue
            }
            if (!seenSeries.add(key)) continue
            val keyYear = Regex("""(19|20)\d{2}""").find(key)?.value?.toIntOrNull()
            out += buildCard(key, item.url, item.posterUrl, keyYear)
        }
        return out
    }

    private val seasonOrdinals = mapOf(
        "الأول" to 1, "الاول" to 1, "الثاني" to 2, "الثالث" to 3, "الرابع" to 4,
        "الخامس" to 5, "السادس" to 6, "السابع" to 7, "الثامن" to 8, "التاسع" to 9,
        "العاشر" to 10, "الحادي عشر" to 11, "الثاني عشر" to 12,
        "الثالث عشر" to 13, "الرابع عشر" to 14, "الخامس عشر" to 15,
        "السادس عشر" to 16, "السابع عشر" to 17, "الثامن عشر" to 18,
        "التاسع عشر" to 19
    )
    private val seasonOnes = mapOf(
        "الأول" to 1, "الاول" to 1, "الثاني" to 2, "الثالث" to 3, "الرابع" to 4,
        "الخامس" to 5, "السادس" to 6, "السابع" to 7, "الثامن" to 8, "التاسع" to 9
    )

    private fun seasonOf(title: String): Int = seasonOfOrNull(title) ?: 1

    /** The season a title explicitly names, or null when it names none.
     * Handles digits ("الموسم 26"), plain ordinals ("الموسم الثاني") and
     * compounds ("الموسم الثامن والعشرون" = 28, as the site writes it). */
    private fun seasonOfOrNull(title: String): Int? {
        Regex("""الموسم\s+(\d{1,2})""").find(title)?.let {
            return it.groupValues[1].toIntOrNull()
        }
        for ((word, num) in seasonOrdinals) {
            if (title.contains("الموسم $word") || title.contains("موسم $word")) return num
        }
        // Compound: "الموسم الثامن والعشرون" / "الموسم الثالث والثلاثون".
        Regex("""الموسم\s+(\S+)\s+وال(عشرون|ثلاثون)""").find(title)?.let {
            val ones = seasonOnes[it.groupValues[1]] ?: return@let
            val tens = if (it.groupValues[2] == "عشرون") 20 else 30
            return tens + ones
        }
        // A bare season number directly before "الحلقة".
        Regex("""(\d{1,2})\s+الحلقة""").find(title)?.let {
            return it.groupValues[1].toIntOrNull()
        }
        return null
    }

    // ---------- API ----------

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        // WordPress pagination: /movies/page/2/ (verified live).
        val base = request.data.trimEnd('/')
        val url = if (page <= 1) request.data else "$base/page/$page/"
        val document = app.get(url, headers = browserHeaders, interceptor = cloudflareKiller).document
        val items = document.parseCards()
        val seen = seenBySection.getOrPut(request.data) { HashSet() }
        val seenSeries = seenSeriesBySection.getOrPut(request.data) { HashSet() }
        if (page <= 1) {
            seen.clear()
            seenSeries.clear()
        }
        val fresh = items.filter { item ->
            if (!seen.add(item.url)) return@filter false
            // A series card counts as new only if its series is new to
            // this section — a later page may carry the same series
            // under a different episode URL.
            if ((item.type == TvType.TvSeries || item.type == TvType.Anime) &&
                !seenSeries.add(item.name)
            ) return@filter false
            true
        }
        return newHomePageResponse(request.name, fresh, hasNext = fresh.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val url = mainUrl + "/?s=" + java.net.URLEncoder.encode(query, "UTF-8")
        return app.get(url, headers = browserHeaders, interceptor = cloudflareKiller).document.parseCards()
    }

    private val trailerHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36",
        "Accept-Language" to "en-US,en;q=0.9"
    )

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

    // Trailer v4 (2026-11-15, user order): trailers in the ORIGINAL
    // language only — dubbed/localized variants are skipped. An
    // Arabic-only title gets the poster only — no YouTube query at all;
    // Latin candidates only, valid only if they contain at least one
    // [A-Za-z] letter. The pick prefers the exact "official trailer"
    // first, then any trailer/teaser/PV — and rejects titles carrying
    // dub markers or non-Latin script. No match = no trailer button.
    private suspend fun trailerFor(
        title: String,
        isSeries: Boolean = false,
        acceptPv: Boolean = false
    ): MutableList<TrailerData> {
        return try {
            val year = Regex("""(19|20)\d\d""").find(title)?.value
            val latins = latinTitleCandidates(title)
                .filter { cand -> cand.any { it in 'A'..'Z' || it in 'a'..'z' } }
            if (latins.isEmpty()) return mutableListOf()
            val queries = ArrayList<String>()
            for (cand in latins) {
                queries += if (isSeries) "$cand official trailer"
                else listOfNotNull(cand, year, "official trailer").joinToString(" ")
            }
            for (q in queries) {
                val id = youtubeTrailerId(q, latins, acceptPv) ?: continue
                return mutableListOf(
                    TrailerData(
                        "https://www.youtube.com/watch?v=$id",
                        "https://www.youtube.com/",
                        false
                    )
                )
            }
            mutableListOf()
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    private suspend fun youtubeTrailerId(
        query: String,
        names: List<String>,
        acceptPv: Boolean = false
    ): String? {
        return try {
            val url = "https://www.youtube.com/results?search_query=" +
                java.net.URLEncoder.encode(query, "UTF-8")
            val html = app.get(url, headers = trailerHeaders).text
            if (html.isBlank()) return null
            val idRe = Regex(""""videoId":"([A-Za-z0-9_-]{11})"""")
            val runsRe =
                Regex(""""title":\{"runs":\[\{"text":"([^"]{3,120})"""")
            val simpleRe =
                Regex(""""title":\{"simpleText":"([^"]{3,120})"""")
            val lcNames = names.map { it.lowercase(java.util.Locale.ROOT) }
                .filter { it.length >= 3 }
            if (lcNames.isEmpty()) return null
            val dubbedMarks = listOf(
                "dubbed", "dubs", "doublé", "doublage", "dublado",
                "dublagem", "dublat", "doblado", "doppiato", "zwiastun",
                "bande-annonce", "bande annonce", "trailer officiel",
                "officiel", "oficial", "polski", "français", "francais",
                "russian", "русский", "трейлер", "дубляж", "озвучка",
                "hindi", "tamil", "telugu", "español", "italiano",
                "deutsch", "português", "türkçe", "legendado", "vostfr",
                "in french", "in polish", "in russian"
            )
            val dubWordRe = Regex("""\bdub\b""")
            val isDubbedTitle = { t: String ->
                val lt = t.lowercase(java.util.Locale.ROOT)
                dubWordRe.containsMatchIn(lt) ||
                    dubbedMarks.any { lt.contains(it) }
            }
            val hasNonLatinScript = { t: String ->
                t.any { c ->
                    (c in '\u0400'..'\u052F') || (c in '\u0600'..'\u06FF') ||
                    (c in '\u4E00'..'\u9FFF') || (c in '\u3040'..'\u30FF') ||
                    (c in '\u0590'..'\u05FF')
                }
            }
            val seen = HashSet<String>()
            val cands = ArrayList<Pair<String, String>>()
            for (m in idRe.findAll(html)) {
                val id = m.groupValues[1]
                if (!seen.add(id)) continue
                val end = minOf(html.length, m.range.last + 1200)
                val window = html.substring(m.range.last, end)
                val t = runsRe.find(window)?.groupValues?.get(1)
                    ?: simpleRe.find(window)?.groupValues?.get(1)
                    ?: continue
                val lt = t.lowercase(java.util.Locale.ROOT)
                if (lcNames.none { lt.contains(it) }) continue
                if (isDubbedTitle(t)) continue
                if (hasNonLatinScript(t)) continue
                cands += id to t
            }
            for ((id, t) in cands) {
                if (t.lowercase(java.util.Locale.ROOT)
                    .contains("official trailer")) return id
            }
            for ((id, t) in cands) {
                val lt = t.lowercase(java.util.Locale.ROOT)
                if (lt.contains("trailer") || lt.contains("teaser") ||
                    (acceptPv && t.contains("PV"))) return id
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun load(url: String): LoadResponse {
        // v2 — cache the detail text so loadLinks() reuses it instead
        // of fetching the same page a second time.
        val rawText = app.get(url, headers = browserHeaders, interceptor = cloudflareKiller).text
        cachedDetailUrl = url
        cachedDetailText = rawText
        val document = Jsoup.parse(rawText, url)
        val rawTitle = document.selectFirst("meta[property=\"og:title\"]")?.attr("content")
            ?: document.title()
        val title = cleanTitle(rawTitle)
        if (title.isBlank()) throw ErrorLoadingException("No title")
        val poster = fixUrlNull(document.selectFirst("meta[property=\"og:image\"]")?.attr("content"))
        val plot = document.selectFirst("meta[name=\"description\"]")?.attr("content")
            ?.trim()?.ifBlank { null }

        // A series/anime page lists its episodes as /episodes/ anchors
        // whose titles carry "الموسم N – الحلقة M" (verified on Pride and
        // Prejudice: the series page links /episodes/...-الحلقة-1). An
        // episode page may list its siblings the same way. Walk the page
        // in document order, tracking the season from the most recent
        // "الموسم N" heading; episode anchors name their own season
        // first and fall back to the page's season.
        val hubSeason = seasonOf(title)
        val core = title
            .removePrefix("مسلسل").removePrefix("انمي").removePrefix("أنمي").trim()
            .replace(Regex("""\s+الموسم\s+.*$"""), "").trim()
            .replace(Regex("""\s+–\s*الحلقة\s+.*$"""), "")
            .replace(Regex("""\s+الحلقة\s+.*$"""), "").trim()
        val episodes = mutableListOf<Episode>()
        val seenEp = HashSet<String>()
        val seenSeasonEp = HashSet<Pair<Int, Int>>()
        var trackedSeason: Int? = null
        document.select("h1, h2, h3, h4, a[href*=\"/episodes/\"]").forEach { el ->
            if (el.tagName().startsWith("h")) {
                seasonOfOrNull(el.text().trim())?.let { trackedSeason = it }
                return@forEach
            }
            val href = fixUrl(el.attr("href"))
            if (!seenEp.add(href)) return@forEach
            val epTitle = cleanTitle(el.attr("title").ifBlank { el.text() })
            if (!epTitle.contains("الحلقة")) return@forEach
            if (core.isNotBlank() && !epTitle.contains(core, ignoreCase = true)) return@forEach
            val epNum = Regex("""الحلقة\s+(\d{1,4})""").find(epTitle)?.groupValues?.get(1)?.toIntOrNull()
            val season = seasonOfOrNull(epTitle) ?: trackedSeason ?: hubSeason
            if (epNum != null && !seenSeasonEp.add(season to epNum)) return@forEach
            episodes += newEpisode(href) {
                this.name = epNum?.let { "الحلقة $it" } ?: epTitle
                this.season = season
                this.episode = epNum
            }
        }
        episodes.sortWith(compareBy({ it.season ?: 1 }, { it.episode ?: 0 }))

        return if (episodes.size >= 2) {
            newTvSeriesLoadResponse(
                title, url,
                if (isAnimeTitle(title)) TvType.Anime else TvType.TvSeries,
                episodes
            ) {
                this.posterUrl = poster
                this.plot = plot
                this.trailers = trailerFor(title, isSeries = true, acceptPv = isAnimeTitle(title))
            }
        } else {
            newMovieLoadResponse(
                title, url,
                if (isAnimeTitle(title)) TvType.Anime else TvType.Movie,
                url
            ) {
                this.posterUrl = poster
                this.plot = plot
                this.trailers = trailerFor(title, isSeries = false, acceptPv = isAnimeTitle(title))
            }
        }
    }

    /**
     * Extractor-friendly hosts first; unknown shells last (and skipped
     * entirely when a known host exists).
     */
    private fun orderEmbeds(candidates: Collection<String>): List<String> {
        val priorityHosts = listOf(
            "vidmoly", "mixdrop", "byse", "hgcloud", "hglink", "streamhg", "doodstream",
            "streamwish", "uqload", "voe", "filemoon", "streamtape", "vidhide", "earnvids"
        )
        val known = candidates.filter { c -> priorityHosts.any { c.contains(it) } }
        return if (known.isNotEmpty()) known + (candidates - known.toSet())
            .filter { !it.contains("liiivideo") && !it.contains("minochinos") }
        else candidates.toList()
    }

    /**
     * Scans an embed page's text for a direct media URL (JW-style file:
     * entries, an ArtPlayer videoUrl constant, or a bare .m3u8/.mp4 URL).
     */
    private fun extractDirect(text: String): String? {
        val clean = text.replace("\\/", "/")
        Regex("""file\s*:\s*["'](https?://[^"']+)["']""").find(clean)?.let {
            return it.groupValues[1]
        }
        Regex("""videoUrl\s*=\s*"(https?://[^"]+)"""").find(clean)?.let {
            return it.groupValues[1]
        }
        Regex("""https?://[^\s"'<>]+\.m3u8[^\s"'<>]*""").find(clean)?.let { return it.value }
        Regex("""https?://[^\s"'<>]+\.mp4[^\s"'<>]*""").find(clean)?.let { return it.value }
        return null
    }

    /** Emits one direct media URL found inside an embed page. */
    private suspend fun emitDirect(url: String, referer: String, callback: (ExtractorLink) -> Unit) {
        callback(
            newExtractorLink(
                name, name, url,
                if (url.contains(".m3u8")) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            ) {
                this.referer = referer
                this.quality = Qualities.Unknown.value
                this.headers = mapOf(
                    "Referer" to referer,
                    "User-Agent" to browserHeaders.getValue("User-Agent")
                )
            }
        )
    }

    // Dean Edwards packer blocks: eval(function(p,a,c,k,e,d){...}('payload',
    // radix, count, 'k1|k2|...'.split('|'))). Unpacked, they carry a plain
    // file:"...master.m3u8" (verified on Brestj's hdup400 player).
    private val packedRegex = Regex(
        """eval\(function\(p,a,c,k,e,d\)\{.*?\}\('(.+?)',(\d+),(\d+),'(.+?)'\.split\('\|'\)""",
        RegexOption.DOT_MATCHES_ALL
    )

    /** Unpacks every packed-JS block in the page; returns the plain texts. */
    private fun unpackPackedJs(text: String): List<String> {
        val out = mutableListOf<String>()
        for (m in packedRegex.findAll(text)) {
            val payload = m.groupValues[1]
            val radix = m.groupValues[2].toIntOrNull() ?: continue
            val count = m.groupValues[3].toIntOrNull() ?: continue
            if (radix < 2 || radix > 36 || count <= 0 || count > 5000) continue
            val keywords = m.groupValues[4].split("|")
            val map = HashMap<String, String>()
            for (i in 0 until count) {
                val tok = i.toString(radix)
                val kw = keywords.getOrNull(i)
                map[tok] = if (kw.isNullOrEmpty()) tok else kw
            }
            out += Regex("""\b\w+\b""").replace(payload) { mr -> map[mr.value] ?: mr.value }
        }
        return out
    }

    /**
     * Stage 2 (phone-side): fetch an embed page the built-in extractors
     * couldn't handle and pull the direct file out of it — scanning the raw
     * page first, then the unpacked form of any packed-JS player config.
     * Returns true when a link was emitted.
     */
    private suspend fun scanEmbed(
        embed: String,
        data: String,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val text = runCatching {
            app.get(embed, headers = browserHeaders, referer = data, interceptor = cloudflareKiller).text
        }.getOrNull() ?: return false
        val direct = extractDirect(text)
            ?: unpackPackedJs(text).firstNotNullOfOrNull { extractDirect(it) }
            ?: return false
        if (direct.isBlank()) return false
        emitDirect(direct, embed, callback)
        return true
    }

    /**
     * Stage 3 (server-side): asks the relay's generic resolver to fetch the
     * embed page and extract the direct file. Returns the number of links
     * emitted (0 when the relay yields nothing).
     */
    private suspend fun resolveViaRelay(
        embed: String,
        data: String,
        callback: (ExtractorLink) -> Unit
    ): Int {
        val relayUrl = "$relayBase/relay/resolve?url=" +
            java.net.URLEncoder.encode(embed, "UTF-8") +
            "&ref=" + java.net.URLEncoder.encode(data, "UTF-8")
        var text: String? = null
        for (attempt in 1..2) {
            text = runCatching { app.get(relayUrl).text }.getOrNull()
            if (text != null) break
            Thread.sleep(2000)
        }
        val body = text ?: return 0
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return 0
        if (!json.optBoolean("ok")) return 0
        val arr: JSONArray = json.optJSONArray("direct") ?: return 0
        var emitted = 0
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val link = item.optString("url")
            if (link.isNotBlank()) {
                emitDirect(link, embed, callback)
                emitted++
            }
        }
        return emitted
    }

    // v2 — embed recognition, widened after v1 found zero embeds.
    // The v1 collector only accepted "/e/" or "/embed" paths and
    // dropped every same-domain URL, so a player page or a server
    // button on another path (or in another data attribute) was
    // invisible. These helpers accept known video hosts by NAME
    // regardless of path, plus player-shaped paths.
    private val knownEmbedHosts = listOf(
        "vidmoly", "mixdrop", "streamwish", "filemoon", "voe", "doodstream",
        "streamtape", "vidhide", "uqload", "upstream", "vidsrc", "byse",
        "hgcloud", "hglink", "streamhg", "earnvids", "vidcloud", "ok.ru",
        "streamlare", "vidoza", "rapidvid", "vidtube", "updown"
    )

    private fun isKnownEmbedHost(u: String): Boolean {
        val l = u.lowercase(java.util.Locale.ROOT)
        return knownEmbedHosts.any { l.contains(it) }
    }

    private fun looksLikeEmbed(u: String): Boolean {
        val l = u.lowercase(java.util.Locale.ROOT)
        if (isKnownEmbedHost(l)) return true
        return l.contains("/e/") || l.contains("/embed") || l.contains("/v/") ||
            l.contains("/f/") || l.contains("/watch") || l.contains("/player") ||
            l.contains("/play") || l.contains("/server")
    }

    /** A same-domain URL that is a player/embed page (not a detail or
     * list page) — the dig stages fetch it and pull the real embed
     * out of it. */
    private fun isSameDomainPlayer(u: String): Boolean {
        if (!u.startsWith(mainUrl)) return false
        val l = u.lowercase(java.util.Locale.ROOT)
        if (l.contains("/movies/") || l.contains("/series/") ||
            l.contains("/episodes/") || l.contains("/anime/") ||
            l.contains("/main") || l.contains("/page/")
        ) return false
        return l.contains("/player") || l.contains("/embed") ||
            l.contains("/watch") || l.contains("/play") ||
            l.contains("/server") || l.contains("/video")
    }

    private fun isJunkUrl(u: String): Boolean {
        val l = u.lowercase(java.util.Locale.ROOT)
        return l.contains("google") || l.contains("facebook") ||
            l.contains("twitter") || l.contains("telegram") ||
            l.contains("aglo") || l.contains(".js") || l.contains(".css") ||
            l.contains(".png") || l.contains(".jpg") || l.contains(".jpeg") ||
            l.contains(".webp") || l.contains(".gif") || l.contains(".svg") ||
            l.contains(".ico")
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val diag = mutableListOf<String>()
        // v2 — reuse the detail text load() already fetched (same URL);
        // fetch only when the cache misses (e.g. a direct play tap).
        val pageText: String?
        val pageCode: Int
        if (data == cachedDetailUrl && cachedDetailText != null) {
            pageText = cachedDetailText
            pageCode = 200
            diag += "cache=hit"
        } else {
            val res = runCatching {
                app.get(data, headers = browserHeaders, referer = mainUrl, interceptor = cloudflareKiller)
            }.getOrNull()
            pageCode = res?.code ?: 0
            pageText = res?.text
            if (pageCode == 200 && pageText != null) {
                cachedDetailUrl = data
                cachedDetailText = pageText
            }
            diag += "cache=miss"
        }
        diag += "page=$pageCode"

        // Numeric record id ("رقم الفيلم: #134795" / "رقم المسلسل: #N")
        // — the key any AJAX/API server lookup would need. Logged so
        // the next phone DEBUG names it even if the servers stay hidden.
        val recordId = pageText?.let {
            Regex("""رقم (?:الفيلم|المسلسل)\s*:\s*#(\d+)""").find(it)?.groupValues?.get(1)
        }
        if (recordId != null) diag += "id=$recordId"

        val candidates = LinkedHashSet<String>()
        var dataAttrCount = 0
        var scriptCount = 0
        var sameCount = 0
        var serverSectionCount = 0
        if (pageCode == 200 && pageText != null) {
            val document = Jsoup.parse(pageText, data)
            // How many controls sit under the "سيرفرات المشاهدة" heading?
            // (v1 could not see them at all; this count says whether the
            // section exists in the HTML and how many servers it holds.)
            runCatching {
                val heads = document.select("*:containsOwn(سيرفرات المشاهدة)")
                val head = heads.lastOrNull()
                val section = head?.parent() ?: head
                if (section != null) {
                    serverSectionCount = section.select("button, a, li, iframe, [data-url], [data-embed-url], [data-src], [onclick]").size
                }
            }
            diag += "srv=$serverSectionCount"
            // EVERY data-* attribute on every element: the server URL
            // may live in data-server / data-link / data-href /
            // data-video / data-source / data-embed, not just the three
            // v1 checked. Accept known hosts or player-shaped paths.
            document.allElements.forEach { el ->
                el.attributes().forEach { attr ->
                    if (!attr.key.startsWith("data-")) return@forEach
                    val u = attr.value.trim()
                    if (!u.startsWith("http")) return@forEach
                    if (isJunkUrl(u)) return@forEach
                    if (u.startsWith(mainUrl)) {
                        if (isSameDomainPlayer(u)) {
                            candidates += fixUrl(u)
                            sameCount++
                        }
                        return@forEach
                    }
                    if (looksLikeEmbed(u)) {
                        candidates += fixUrl(u)
                        dataAttrCount++
                    }
                }
            }
            diag += "dat=$dataAttrCount"
            // Iframes: any src, including a same-domain player page
            // (the dig stages resolve it); only trackers excluded.
            document.select("iframe[src]").forEach {
                val src = it.attr("src").trim()
                if (!src.startsWith("http") || isJunkUrl(src)) return@forEach
                if (src.startsWith(mainUrl)) {
                    if (isSameDomainPlayer(src)) {
                        candidates += fixUrl(src)
                        sameCount++
                    }
                    return@forEach
                }
                candidates += fixUrl(src)
            }
            // Anchors: known host or player-shaped path (same-domain
            // player pages included).
            document.select("a[href]").forEach {
                val href = it.attr("href").trim()
                if (!href.startsWith("http") || isJunkUrl(href)) return@forEach
                if (href.startsWith(mainUrl)) {
                    if (isSameDomainPlayer(href)) {
                        candidates += fixUrl(href)
                        sameCount++
                    }
                    return@forEach
                }
                if (looksLikeEmbed(href)) candidates += fixUrl(href)
            }
            // Server buttons that open the player via onclick.
            document.select("[onclick]").forEach {
                val on = it.attr("onclick")
                Regex("""https?://[^\s"'<>\\]+""").findAll(on).forEach { m ->
                    val u = m.value
                    if (isJunkUrl(u)) return@forEach
                    if (u.startsWith(mainUrl)) {
                        if (isSameDomainPlayer(u)) {
                            candidates += fixUrl(u)
                            sameCount++
                        }
                        return@forEach
                    }
                    if (looksLikeEmbed(u)) candidates += fixUrl(u)
                }
            }
            // <script> blocks: the server list may be embedded as JSON
            // or as iframe srcs in JS strings (invisible to the DOM
            // passes above).
            document.select("script").forEach { sc ->
                val js = sc.data()
                if (js.isBlank()) return@forEach
                Regex("""https?://[^\s"'<>\\]+""").findAll(js).forEach { m ->
                    val u = m.value
                    if (isJunkUrl(u)) return@forEach
                    if (u.startsWith(mainUrl)) {
                        if (isSameDomainPlayer(u)) {
                            candidates += fixUrl(u)
                            sameCount++
                        }
                        return@forEach
                    }
                    if (looksLikeEmbed(u)) {
                        candidates += fixUrl(u)
                        scriptCount++
                    }
                }
            }
            diag += "scr=$scriptCount"
            // Raw URLs in the page body (known host or player-shaped).
            Regex("""https?://[^\s"'<>\\]+""").findAll(pageText).forEach { m ->
                val u = m.value
                if (isJunkUrl(u)) return@forEach
                if (u.startsWith(mainUrl)) {
                    if (isSameDomainPlayer(u)) {
                        candidates += fixUrl(u)
                        sameCount++
                    }
                    return@forEach
                }
                if (looksLikeEmbed(u)) candidates += fixUrl(u)
            }
            diag += "same=$sameCount"
        }
        diag += "embeds=${candidates.size}"

        val ordered = orderEmbeds(candidates)
        // Stage 1: the app's host-based extractors. Each call is
        // isolated — an extractor that THROWS on a junk candidate must
        // not abort the whole chain before the dig stages ever run.
        var found = false
        val unresolved = mutableListOf<String>()
        for (embed in ordered) {
            val ok = runCatching {
                loadExtractor(embed, data, subtitleCallback, callback)
            }.getOrDefault(false)
            if (ok) {
                found = true
            } else {
                unresolved += embed
            }
        }
        // Stage 2: dig the direct file out of EVERY unresolved embed page
        // on the phone itself.
        var scanned = 0
        val dugOk = HashSet<String>()
        for (embed in unresolved) {
            if (scanEmbed(embed, data, callback)) {
                scanned++
                dugOk += embed
                found = true
            }
        }
        diag += "scan=$scanned"
        // Stage 3: the relay server takes the same dig from its side for
        // whatever is still unresolved.
        var relayed = 0
        for (embed in unresolved.filter { it !in dugOk }.take(3)) {
            relayed += resolveViaRelay(embed, data, callback)
        }
        diag += "relay=$relayed"
        if (relayed > 0) found = true
        if (!found) {
            emitDebug(diag, callback)
            return true
        }
        return found
    }

    /** Emits the collected stage markers as one debug source. The URL is
     * unroutable on purpose: the player auto-advances to the next mirror
     * on a source error, so a real test clip could play as if it were
     * the episode — an unroutable URL fails fast instead. */
    private suspend fun emitDebug(diag: List<String>, callback: (ExtractorLink) -> Unit) {
        runCatching {
            callback(
                newExtractorLink(
                    name,
                    "DEBUG FaselHdx v2 | " + diag.joinToString(" | "),
                    "https://127.0.0.1/faselhdx-debug.m3u8",
                    ExtractorLinkType.M3U8
                ) {
                    this.quality = Qualities.Unknown.value
                }
            )
        }
    }
}
