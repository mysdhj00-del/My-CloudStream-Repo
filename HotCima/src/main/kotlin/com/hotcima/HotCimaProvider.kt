package com.hotcima

import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TrailerData
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.fixUrl
import com.lagradost.cloudstream3.fixUrlNull
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newLiveSearchResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.toNewSearchResponseList
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/**
 * HotCima (hotcima.com) provider for CloudStream 3.
 *
 * v1 (2026-12-29, Mohamed's order): new addon with Brestj's full
 * specifications — every feature the same, with strength, speed
 * and search; past mistakes not repeated. Built only after the
 * full chain was traced live (probe: ~/workspace/hotcima):
 * - Custom PHP site, NO Cloudflare wall (plain 200 everywhere),
 *   so plain fetches only — no WebView solve anywhere.
 * - 88 home sections: menu archives (أفلام/مسلسلات/سلاسل
 *   الأفلام/بث مباشر), every presented movie + series category
 *   (incl. مسلسلات رمضان; several series categories are empty on
 *   the site today and mirror its own 0 counts), movie years
 *   2028->2000, series 2026. Excluded: /songs (audio), magazine
 *   shelves (category duplicates), years before 2000.
 * - ALL pages in sideways scroll: per-section cursor + cross-page
 *   seen-set + fetch-ahead; past-end pages CLAMP to the last page
 *   on this site, so a zero-fresh page ends the lane; hasNext
 *   comes only from the pager next-page link. ONE poster per
 *   series everywhere (series detail holds all its episodes).
 * - Episodes complete: anchors grouped by URL (featured أول/آخر
 *   حلقة anchors duplicate first/last), season tracked from
 *   «حلقات الموسم N» headings, distinct + sorted. Simulated live:
 *   بيت بابا 44/44 (S1 25 + S2 19), عنبر الموت 12/12, zero gaps.
 * - Playback dig-first: watch pages carry server iframes; 7 host
 *   classes dig-proven live (liiivideo, vidspeeds, vidoba,
 *   anafast, mp4plus, uqload, ok.ru — packed-JS unpacker +
 *   entity-unescape), loadExtractor fallback, relay last. Some
 *   films carry ONE server only (liiivideo), so its dig is ranked
 *   first. DEBUG is unroutable (127.0.0.1), emitted last, with a
 *   per-host outcome trail. Notice/announcement streams filtered.
 * - Home returns the Brestj way (newHomePageResponse per section,
 *   never an explicit horizontal-images list), sequentialMainPage,
 *   per-section failure isolation. Trailer v4 (original language
 *   only). Full paged search (browse.php?q=&page=).
 */
class HotCimaProvider : MainAPI() {
    override var mainUrl = "https://hotcima.com"
    override var name = "هوت سيما"
    override var lang = "ar"
    override val hasMainPage = true
    override val hasQuickSearch = false
    override val supportedTypes = setOf(
        TvType.Movie, TvType.TvSeries, TvType.Anime, TvType.Live
    )
    override var sequentialMainPage = true

    private val browserUA =
        "Mozilla/5.0 (Linux; Android 14; HONOR X9c) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    private val uaHeaders = mapOf(
        "User-Agent" to browserUA,
        "Accept-Language" to "ar-EG,ar;q=0.9,en;q=0.7"
    )

    // Section data spec: "path|pager" where pager is
    // slash (/page/N), query (?page=N), year (?kind=movie&page=N),
    // seriesyear (?kind=series&page=N) or none (single page).
    override val mainPage = mainPageOf(
        "movies|slash" to "أفلام",
        "series|slash" to "مسلسلات",
        "movieseries|none" to "سلاسل الأفلام",
        "live|slash" to "بث مباشر",
        "arabic-movies|query" to "أفلام عربية",
        "egyptian-movies|query" to "أفلام مصرية",
        "english-movies|query" to "أفلام أجنبية",
        "indian-movies|query" to "أفلام هندية",
        "turkish-movies|query" to "أفلام تركية",
        "korean-movies|query" to "أفلام كورية",
        "anime-movies|query" to "أفلام أنمي",
        "dubbed-movies|query" to "أفلام مدبلجة",
        "film-aflam-asiwia-623cbb450a89|query" to "أفلام آسيوية",
        "r-rated-movies|query" to "أفلام للكبار فقط",
        "action-movies|query" to "أكشن",
        "drama-movies|query" to "دراما",
        "comedy-movies|query" to "كوميدي",
        "thriller-movies|query" to "إثارة",
        "horror-movies|query" to "رعب",
        "romance-movies|query" to "رومانسي",
        "adventure-movies|query" to "مغامرات",
        "crime-movies|query" to "جريمة",
        "mystery-movies|query" to "غموض",
        "fantasy-movies|query" to "فانتازيا",
        "sci-fi-movies|query" to "خيال علمي",
        "family-movies|query" to "عائلي",
        "musical-movies|query" to "موسيقي",
        "biography-movies|query" to "سيرة ذاتية",
        "historical-movies|query" to "تاريخي",
        "documentary-movies|query" to "وثائقي",
        "war-movies|query" to "حروب",
        "ramadan-series|query" to "مسلسلات رمضان",
        "arabic-series|query" to "مسلسلات عربية",
        "egyptian-series|query" to "مسلسلات مصرية",
        "khaleeji-series|query" to "مسلسلات خليجية",
        "english-series|query" to "مسلسلات أجنبية",
        "spanish-series|query" to "مسلسلات إسبانية",
        "turkish-series|query" to "مسلسلات تركية",
        "indian-series|query" to "مسلسلات هندية",
        "korean-series|query" to "مسلسلات كورية",
        "asian-series|query" to "مسلسلات آسيوية",
        "anime-series|query" to "مسلسلات أنمي",
        "dubbed-series|query" to "مسلسلات مدبلجة",
        "r-rated-series|query" to "مسلسلات للكبار فقط",
        "action-series|query" to "مسلسلات أكشن",
        "drama-series|query" to "مسلسلات دراما",
        "comedy-series|query" to "مسلسلات كوميدي",
        "thriller-series|query" to "مسلسلات إثارة",
        "horror-series|query" to "مسلسلات رعب",
        "romance-series|query" to "مسلسلات رومانسي",
        "adventure-series|query" to "مسلسلات مغامرات",
        "crime-series|query" to "مسلسلات جريمة",
        "mystery-series|query" to "مسلسلات غموض",
        "fantasy-series|query" to "مسلسلات فانتازيا",
        "sci-fi-series|query" to "مسلسلات خيال علمي",
        "family-series|query" to "مسلسلات عائلي",
        "biography-series|query" to "مسلسلات سيرة ذاتية",
        "historical-series|query" to "مسلسلات تاريخي",
        "war-series|query" to "مسلسلات حروب",
        "year/2026|seriesyear" to "مسلسلات 2026",
        "year/2028|year" to "أفلام 2028",
        "year/2027|year" to "أفلام 2027",
        "year/2026|year" to "أفلام 2026",
        "year/2025|year" to "أفلام 2025",
        "year/2024|year" to "أفلام 2024",
        "year/2023|year" to "أفلام 2023",
        "year/2022|year" to "أفلام 2022",
        "year/2021|year" to "أفلام 2021",
        "year/2020|year" to "أفلام 2020",
        "year/2019|year" to "أفلام 2019",
        "year/2018|year" to "أفلام 2018",
        "year/2017|year" to "أفلام 2017",
        "year/2016|year" to "أفلام 2016",
        "year/2015|year" to "أفلام 2015",
        "year/2014|year" to "أفلام 2014",
        "year/2013|year" to "أفلام 2013",
        "year/2012|year" to "أفلام 2012",
        "year/2011|year" to "أفلام 2011",
        "year/2010|year" to "أفلام 2010",
        "year/2009|year" to "أفلام 2009",
        "year/2008|year" to "أفلام 2008",
        "year/2007|year" to "أفلام 2007",
        "year/2006|year" to "أفلام 2006",
        "year/2005|year" to "أفلام 2005",
        "year/2004|year" to "أفلام 2004",
        "year/2003|year" to "أفلام 2003",
        "year/2002|year" to "أفلام 2002",
        "year/2001|year" to "أفلام 2001",
        "year/2000|year" to "أفلام 2000"
    )

    private fun sectionUrl(data: String, sitePage: Int): String {
        val path = data.substringBefore("|")
        val pager = data.substringAfter("|", "none")
        val base = "$mainUrl/$path"
        if (sitePage <= 1) {
            return when (pager) {
                "year" -> "$base?kind=movie"
                "seriesyear" -> "$base?kind=series"
                else -> base
            }
        }
        return when (pager) {
            "slash" -> "$base/page/$sitePage"
            "query" -> "$base?page=$sitePage"
            "year" -> "$base?kind=movie&page=$sitePage"
            "seriesyear" -> "$base?kind=series&page=$sitePage"
            else -> base
        }
    }

    // ---------------------------------------------------------------
    // Cards
    // ---------------------------------------------------------------
    private fun cardFrom(el: Element): SearchResponse? {
        return runCatching {
            val a = el.selectFirst("a.hc-card-link[href]")
                ?: el.selectFirst("a[href]")
                ?: return null
            val href = fixUrl(a.attr("href"))
            val title = a.text().trim()
                .ifBlank { a.attr("title").trim() }
            if (title.isBlank()) return null
            val poster = el.selectFirst("img")?.attr("src")
                ?.ifBlank { null }?.let { fixUrl(it) }
            val year = el.selectFirst(".hc-card-year")?.text()?.trim()
                ?.toIntOrNull()
            when {
                href.contains("/series/") || href.contains("/movieseries/") ->
                    newTvSeriesSearchResponse(title, href) {
                        this.posterUrl = poster
                        this.year = year
                    }
                href.contains("/live/") ->
                    newLiveSearchResponse(title, href) {
                        this.posterUrl = poster
                    }
                href.contains("/movie/") ->
                    newMovieSearchResponse(title, href) {
                        this.posterUrl = poster
                        this.year = year
                    }
                else -> null
            }
        }.getOrNull()
    }

    private fun parseCards(doc: Document): List<SearchResponse> {
        val out = mutableListOf<SearchResponse>()
        val seen = HashSet<String>()
        val items = doc.select(
            ".poster-grid-item, .filmset-card, a.broadcast-card"
        )
        for (el in items) {
            val card = if (el.tagName() == "a") {
                // Live channel card: the anchor itself is the card.
                runCatching {
                    val href = fixUrl(el.attr("href"))
                    val poster = el.selectFirst("img")?.attr("src")
                        ?.ifBlank { null }?.let { fixUrl(it) }
                    val title = el.selectFirst(
                        ".broadcast-name, .station-name, h3, h2"
                    )?.text()?.trim()
                        ?: el.attr("aria-label").trim()
                        .ifBlank { el.text().trim() }
                    if (title.isBlank()) null
                    else newLiveSearchResponse(title, href) {
                        this.posterUrl = poster
                    }
                }.getOrNull()
            } else {
                cardFrom(el)
            } ?: continue
            if (seen.add(card.url)) out += card
        }
        return out
    }

    // ---------------------------------------------------------------
    // Home / listings: per-section cursor + cross-page seen-set +
    // fetch-ahead, so the sideways scroll reaches the archive's
    // real end and a poster never repeats. Past-end pages clamp to
    // the last page on this site, so a zero-fresh page ends the
    // lane; hasNext comes only from the pager next-page link.
    // ---------------------------------------------------------------
    private class SectionState {
        var nextSitePage = 1
        val seen = HashSet<String>()
    }

    private val sectionStates = HashMap<String, SectionState>()

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        val data = request.data
        val state = synchronized(sectionStates) {
            if (page <= 1) {
                SectionState().also { sectionStates[data] = it }
            } else {
                sectionStates.getOrPut(data) {
                    SectionState().apply { nextSitePage = page }
                }
            }
        }
        val fresh = mutableListOf<SearchResponse>()
        var hasNext = false
        var fetches = 0
        try {
            while (fresh.size < 10 && fetches < 4) {
                val sitePage = state.nextSitePage
                val doc = app.get(
                    sectionUrl(data, sitePage), headers = uaHeaders
                ).document
                fetches++
                state.nextSitePage = sitePage + 1
                val cards = parseCards(doc)
                var freshHere = 0
                for (card in cards) {
                    if (state.seen.add(card.url)) {
                        fresh += card
                        freshHere++
                    }
                }
                val next = sitePage + 1
                hasNext = cards.isNotEmpty() && freshHere > 0 &&
                    doc.select(
                        "a[href*=/page/$next], a[href*=page=$next]"
                    ).isNotEmpty()
                if (!hasNext) break
            }
        } catch (_: Exception) {
            // One dead/slow section must not take the home down.
            if (fresh.isEmpty()) {
                return newHomePageResponse(request.name, emptyList(), false)
            }
            hasNext = false
        }
        return newHomePageResponse(request.name, fresh, hasNext)
    }

    // ---------------------------------------------------------------
    // Search: full-site, paged, one card per series. The paged
    // override is required — the default wrapper reports no next
    // page even when more pages exist.
    // ---------------------------------------------------------------
    override suspend fun search(query: String): List<SearchResponse> =
        search(query, 1)?.items ?: emptyList()

    override suspend fun search(
        query: String,
        page: Int
    ): SearchResponseList? {
        if (query.isBlank() || page < 1) {
            return emptyList<SearchResponse>().toNewSearchResponseList(false)
        }
        val q = java.net.URLEncoder.encode(query, "UTF-8")
        val doc = runCatching {
            app.get(
                "$mainUrl/browse.php?q=$q&page=$page",
                headers = uaHeaders
            ).document
        }.getOrNull()
            ?: return emptyList<SearchResponse>()
                .toNewSearchResponseList(false)
        val cards = parseCards(doc)
        val hasNext = cards.isNotEmpty() &&
            doc.select("a[href*=page=${page + 1}]").isNotEmpty()
        return cards.toNewSearchResponseList(hasNext)
    }

    // ---------------------------------------------------------------
    // Load (movie / series / collection / live detail)
    // ---------------------------------------------------------------
    private fun ogMeta(doc: Document, prop: String): String? =
        doc.selectFirst("meta[property=og:$prop]")?.attr("content")
            ?.ifBlank { null }

    private fun plotOf(doc: Document): String? {
        // «قصة الفيلم» / «قصة العمل» heading, plot in the next block.
        for (h in doc.select("h2, h3, h4")) {
            val t = h.text().trim()
            if (t.startsWith("قصة")) {
                var el = h.nextElementSibling()
                while (el != null) {
                    val text = el.text().trim()
                    if (text.length > 20) return text
                    el = el.nextElementSibling()
                }
                val parentText = h.parent()?.text()?.trim()
                if (!parentText.isNullOrBlank() && parentText.length > 30) {
                    return parentText.removePrefix(t).trim()
                }
            }
        }
        return ogMeta(doc, "description")
    }

    private fun yearOf(doc: Document): Int? {
        val title = doc.title()
        return Regex("""\b(19|20)\d\d\b""").find(title)?.value?.toIntOrNull()
            ?: doc.selectFirst(".hc-card-year")?.text()?.trim()?.toIntOrNull()
    }

    private fun recommendationsOf(doc: Document): List<SearchResponse> =
        parseCards(doc).take(20)

    override suspend fun load(url: String): LoadResponse {
        val doc = runCatching {
            app.get(url, headers = uaHeaders).document
        }.getOrNull() ?: throw ErrorLoadingException("No page")
        val poster = ogMeta(doc, "image")?.let { fixUrl(it) }
        val plot = plotOf(doc)
        val year = yearOf(doc)
        val h1 = doc.selectFirst("h1")?.text()?.trim().orEmpty()

        return when {
            url.contains("/series/") -> {
                val episodes = parseEpisodes(doc)
                val name = h1.ifBlank { "هوت سيما" }
                newTvSeriesLoadResponse(name, url, TvType.TvSeries, episodes) {
                    this.posterUrl = poster
                    this.plot = plot
                    this.year = year
                    this.recommendations = recommendationsOf(doc)
                    this.trailers = trailerFor(name, isSeries = true)
                }
            }
            url.contains("/movieseries/") -> {
                // Film collection: its films are the episodes.
                val films = parseCards(doc)
                    .filter { it.url.contains("/movie/") }
                val episodes = films.mapIndexed { i, film ->
                    newEpisode(
                        film.url.replace("/movie/", "/watch/movie/")
                    ) {
                        this.name = film.name
                        this.season = 1
                        this.episode = i + 1
                        this.posterUrl = film.posterUrl
                    }
                }
                val name = h1.ifBlank { "سلاسل الأفلام" }
                newTvSeriesLoadResponse(name, url, TvType.TvSeries, episodes) {
                    this.posterUrl = poster
                    this.plot = plot
                    this.year = year
                    this.trailers = trailerFor(name, isSeries = true)
                }
            }
            url.contains("/live/") -> {
                val name = h1.ifBlank { "بث مباشر" }
                newMovieLoadResponse(name, url, TvType.Live, url) {
                    this.posterUrl = poster
                    this.plot = plot
                }
            }
            url.contains("/episode/") -> {
                val name = h1.ifBlank { "هوت سيما" }
                newMovieLoadResponse(
                    name, url, TvType.TvSeries,
                    url.replace("/episode/", "/watch/episode/")
                ) {
                    this.posterUrl = poster
                    this.plot = plot
                    this.year = year
                }
            }
            else -> {
                // Movie detail; data is the watch page.
                val name = h1.ifBlank { "هوت سيما" }
                newMovieLoadResponse(
                    name, url, TvType.Movie,
                    url.replace("/movie/", "/watch/movie/")
                ) {
                    this.posterUrl = poster
                    this.plot = plot
                    this.year = year
                    this.recommendations = recommendationsOf(doc)
                    this.trailers = trailerFor(name)
                }
            }
        }
    }

    /** Episodes grouped by URL (featured أول/آخر حلقة anchors
     *  duplicate first/last), season tracked from «حلقات الموسم N»
     *  headings in document order; a featured label naming its
     *  season wins over the tracked heading. Distinct + sorted. */
    private fun parseEpisodes(doc: Document): List<Episode> {
        val byUrl = LinkedHashMap<String, Pair<Int, Int>>()
        var season = 1
        val epRe = Regex("""حـ\s*(\d+)|الحلقة\s+(\d+)""")
        val seasonRe = Regex("""الموسم\s+(\d+)""")
        for (el in doc.select("h2, h3, h4, a[href*=/episode/]")) {
            if (el.tagName() != "a") {
                val m = Regex("""حلقات الموسم\s+(\d+)""")
                    .find(el.text())
                if (m != null) {
                    season = m.groupValues[1].toIntOrNull() ?: season
                }
                continue
            }
            val href = fixUrl(el.attr("href"))
            if (!href.contains("/episode/")) continue
            val label = el.text().trim()
            val em = epRe.find(label) ?: continue
            val ep = (em.groupValues[1].ifBlank { em.groupValues[2] })
                .toIntOrNull() ?: continue
            val s = seasonRe.find(label)?.groupValues?.get(1)
                ?.toIntOrNull() ?: season
            // First (most informative) variant per URL wins; the
            // featured anchor and the titled anchor agree.
            byUrl.putIfAbsent(href, s to ep)
        }
        return byUrl.entries
            .map { (href, se) ->
                newEpisode(href.replace("/episode/", "/watch/episode/")) {
                    this.name = "الحلقة ${se.second}"
                    this.season = se.first
                    this.episode = se.second
                }
            }
            .distinctBy { it.season to it.episode }
            .sortedWith(compareBy({ it.season ?: 1 }, { it.episode ?: 0 }))
    }

    // ---------------------------------------------------------------
    // Trailer v4: original language only — dubbed/localized
    // variants skipped; Arabic-only titles get no trailer; exact
    // "official trailer" preferred. Desktop UA required.
    // ---------------------------------------------------------------
    private val trailerHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36",
        "Accept-Language" to "en-US,en;q=0.9"
    )

    private fun latinTitleCandidates(title: String): List<String> {
        var t = title.replace(Regex("""[\u0600-\u06FF]+"""), " ")
        t = t.replace(
            Regex("""(?i)\b(mtarjm|mudblj|online|web-dl|bluray|hd|hdts|hdcam|webdl)\b"""),
            " "
        )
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

    private suspend fun trailerFor(
        title: String,
        isSeries: Boolean = false
    ): MutableList<TrailerData> {
        return try {
            val year = Regex("""(19|20)\d\d""").find(title)?.value
            val latins = latinTitleCandidates(title)
                .filter { cand -> cand.any { it in 'A'..'Z' || it in 'a'..'z' } }
            if (latins.isEmpty()) return mutableListOf()
            val queries = ArrayList<String>()
            for (cand in latins) {
                queries += if (isSeries) "$cand official trailer"
                else listOfNotNull(cand, year, "official trailer")
                    .joinToString(" ")
            }
            for (q in queries) {
                val id = youtubeTrailerId(q, latins) ?: continue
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
        names: List<String>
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
                if (lt.contains("trailer") || lt.contains("teaser")) {
                    return id
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    // ---------------------------------------------------------------
    // Playback: dig EVERY server first (proven hosts ranked first),
    // loadExtractor fallback, relay resolver last. Watch pages carry
    // server iframes directly. Some films carry ONE server only
    // (liiivideo), so its dig is ranked first and must not fail.
    // ---------------------------------------------------------------
    private val digFirstHosts = listOf(
        "liiivideo", "vidspeeds", "vidoba", "anafast", "mp4plus",
        "uqload", "ok.ru"
    )

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val t0 = System.currentTimeMillis()
        val pageUrl = data.trim()
        val doc = runCatching {
            app.get(pageUrl, headers = uaHeaders).document
        }.getOrNull()
        if (doc == null) {
            emitDebug(listOf("HotCima v1", "watch-fail"), callback)
            return true
        }
        var emitted = 0
        var extCount = 0
        var digCount = 0
        var relayCount = 0
        var skipped = 0
        val trail = LinkedHashMap<String, Int>()
        fun note(host: String, outcome: String) {
            val short = host.removePrefix("www.").substringBefore(".")
                .ifBlank { "?" }
            val key = "$short:$outcome"
            trail[key] = (trail[key] ?: 0) + 1
        }
        val counting: (ExtractorLink) -> Unit = { link ->
            emitted++
            callback(link)
        }

        // Live channel page carries its m3u8 in the HTML itself.
        if (pageUrl.contains("/live/")) {
            val directs = extractAllDirects(doc.html())
            for (d in directs) {
                emitDirect("بث مباشر", d, pageUrl, counting)
                digCount++
            }
            note("live", if (directs.isEmpty()) "empty"
            else "ok${directs.size}")
            val secs = (System.currentTimeMillis() - t0) / 1000
            emitDebug(
                listOf(
                    "HotCima v1", "srv=1", "ext=0", "dig=$digCount",
                    "relay=0", "skip=0", "t=${secs}s",
                    "h=" + trailText(trail)
                ),
                callback
            )
            return true
        }

        val embeds = LinkedHashMap<String, String>()
        for (el in doc.select("iframe[src], [data-embed-url]")) {
            val src = el.attr("src").ifBlank { el.attr("data-embed-url") }
            if (src.startsWith("http") && !embeds.containsKey(src)) {
                embeds[src] = hostOf(src)
            }
        }
        val ranked = embeds.entries.sortedBy { (src, _) ->
            val host = hostOf(src)
            val idx = digFirstHosts.indexOfFirst { host.contains(it) }
            if (idx >= 0) idx else digFirstHosts.size
        }
        for ((src, _) in ranked) {
            val elapsed = System.currentTimeMillis() - t0
            if (emitted >= 10 || elapsed > 35_000) {
                skipped++
                note(hostOf(src), "skip")
                continue
            }
            val host = hostOf(src)
            val (directs, why) = digAllForDirects(src, pageUrl)
            if (directs.isNotEmpty()) {
                for (d in directs) {
                    emitDirect(host, d, src, counting)
                    digCount++
                }
                note(host, "ok${directs.size}")
                continue
            }
            val before = emitted
            runCatching {
                loadExtractor(src, pageUrl, subtitleCallback, counting)
            }
            val extHere = emitted - before
            extCount += extHere
            note(host, "$why/ext$extHere")
        }
        if (emitted == 0) {
            // Relay last: server-side generic dig, bounded attempts.
            for ((src, _) in ranked.take(3)) {
                if (System.currentTimeMillis() - t0 > 45_000) break
                val before = emitted
                runCatching { relayResolve(src, pageUrl, counting) }
                val here = emitted - before
                relayCount += here
                note(hostOf(src), "relay$here")
                if (emitted > 0) break
            }
        }
        val secs = (System.currentTimeMillis() - t0) / 1000
        emitDebug(
            listOf(
                "HotCima v1", "srv=${embeds.size}", "ext=$extCount",
                "dig=$digCount", "relay=$relayCount", "skip=$skipped",
                "t=${secs}s", "h=" + trailText(trail)
            ),
            callback
        )
        return true
    }

    private fun trailText(trail: Map<String, Int>): String =
        trail.entries.joinToString(",") { (k, n) ->
            if (n > 1) "${k}x$n" else k
        }

    /** Relay resolver: generic server-side dig for embeds the phone
     *  could not resolve. Response JSON carries direct links. */
    private suspend fun relayResolve(
        embed: String,
        referer: String,
        callback: (ExtractorLink) -> Unit
    ) {
        val url = "https://egydead-stremio.onrender.com/relay/resolve?url=" +
            java.net.URLEncoder.encode(embed, "UTF-8") +
            "&ref=" + java.net.URLEncoder.encode(referer, "UTF-8")
        val text = runCatching {
            app.get(url, headers = uaHeaders).text
        }.getOrNull() ?: return
        for (d in extractAllDirects(text)) {
            emitDirect(hostOf(embed), d, embed, callback)
        }
    }

    private data class FetchRes(val code: Int, val text: String)

    private fun outcomeOf(res: FetchRes): String =
        if (res.code == 403 && res.text.contains("Just a moment")) {
            "cf403"
        } else {
            "http${res.code}"
        }

    // ---------------------------------------------------------------
    // Dig machinery (packed-JS unpacker etc.)
    // ---------------------------------------------------------------
    private suspend fun fetchTextA(url: String, referer: String?): FetchRes? =
        runCatching {
            val h = LinkedHashMap<String, String>()
            h["User-Agent"] = browserUA
            h["Accept"] = "text/html,application/xhtml+xml,*/*;q=0.8"
            if (!referer.isNullOrBlank()) h["Referer"] = asciiSafe(referer)
            val resp = app.get(url, headers = h)
            FetchRes(resp.code, resp.text)
        }.getOrNull()

    private fun asciiSafe(url: String): String {
        if (url.all { it.code < 128 }) return url
        val sb = StringBuilder()
        for (b in url.toByteArray(Charsets.UTF_8)) {
            val v = b.toInt() and 0xFF
            val c = v.toChar()
            if (v < 128 && (c.isLetterOrDigit() || c in "-._~:/?#[]@!$&'()*+,;=%")) {
                sb.append(c)
            } else {
                sb.append('%').append(v.toString(16).uppercase().padStart(2, '0'))
            }
        }
        return sb.toString()
    }

    private fun hostOf(url: String): String =
        Regex("""^[a-z]+://([^/]+)""").find(url)?.groupValues?.get(1)
            ?.lowercase() ?: ""

    private fun unescapeSlashes(text: String): String {
        var t = text
        var guard = 0
        while (t.contains("\\/") && guard < 5) {
            t = t.replace("\\/", "/")
            guard++
        }
        return t
    }

    /** Notice/announcement streams masquerading as content must
     *  never count as a playable result (MovieBoxIN v18 lesson). */
    private fun isNoticeStream(url: String): Boolean {
        val u = url.lowercase()
        return u.contains("/notice") || u.contains("notice.mp4") ||
            (u.contains("macdn") && u.contains("/other/"))
    }

    private fun extractAllDirects(text: String): List<String> {
        // Entity-unescape first: ok.ru hides its m3u8 inside
        // &quot;-escaped JSON; without this the regex emits junk.
        var clean = unescapeSlashes(text)
        clean = clean.replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
            .replace("\\u0026", "&")
        val out = LinkedHashSet<String>()
        fun add(u: String) {
            val t = u.trim().trimEnd('\\', '"', '\'')
            if (t.isBlank()) return
            if (t.contains("&quot;") || t.contains("&lt;") ||
                t.contains(" ")
            ) return
            if (!t.contains(".m3u8") && !t.contains(".mp4")) return
            if (isNoticeStream(t)) return
            out += t
        }
        Regex("""file\s*:\s*["'](https?://[^"']+)["']""").findAll(clean)
            .forEach { add(it.groupValues[1]) }
        Regex("""videoUrl\s*=\s*"(https?://[^"]+)"""").findAll(clean)
            .forEach { add(it.groupValues[1]) }
        // (?![A-Za-z0-9]) stops «www.mp4upload.com» matching as .mp4.
        Regex("""https?://[^\s"'<>\\]+\.m3u8(?![A-Za-z0-9])[^\s"'<>\\]*""")
            .findAll(clean).forEach { add(it.value) }
        Regex("""https?://[^\s"'<>\\]+\.mp4(?![A-Za-z0-9])[^\s"'<>\\]*""")
            .findAll(clean).forEach { add(it.value) }
        Regex("""["'](//[^\s"'<>\\]+\.(?:m3u8|mp4)(?![A-Za-z0-9])[^\s"'<>\\]*)["']""")
            .findAll(clean).forEach {
                add("https:" + it.groupValues[1])
            }
        return out.take(4)
    }

    private val packedRegex = Regex(
        """eval\(function\(p,a,c,k,e,d\)\{.*?\}\('(.+?)',(\d+),(\d+),'(.+?)'\.split\('\|'\)""",
        RegexOption.DOT_MATCHES_ALL
    )

    private fun unpackPackedJs(text: String): List<String> {
        val out = mutableListOf<String>()
        for (m in packedRegex.findAll(text)) {
            val payload = m.groupValues[1]
            val radix = m.groupValues[2].toIntOrNull() ?: continue
            val count = m.groupValues[3].toIntOrNull() ?: continue
            if (radix < 2 || radix > 36 || count <= 0 || count > 5000) {
                continue
            }
            val keywords = m.groupValues[4].split("|")
            val map = HashMap<String, String>()
            for (i in 0 until count) {
                val tok = i.toString(radix)
                val kw = keywords.getOrNull(i)
                map[tok] = if (kw.isNullOrEmpty()) tok else kw
            }
            out += Regex("""\b\w+\b""").replace(payload) { mr ->
                map[mr.value] ?: mr.value
            }
        }
        return out
    }

    /** Returns directs + outcome word for the DEBUG trail:
     *  ok / empty / cf403 / httpNNN / fail. */
    private suspend fun digAllForDirects(
        url: String,
        referer: String?
    ): Pair<List<String>, String> {
        val res = fetchTextA(url, referer)
            ?: return emptyList<String>() to "fail"
        if (res.code != 200) return emptyList<String>() to outcomeOf(res)
        val doc = res.text
        val out = LinkedHashSet<String>()
        out += extractAllDirects(doc)
        for (iframe in Regex("""<iframe[^>]+src\s*=\s*["']([^"']+)["']""")
            .findAll(doc)) {
            val src = iframe.groupValues[1]
            if ((src.contains(".m3u8") || src.contains(".mp4")) &&
                !isNoticeStream(src)
            ) out += src
        }
        if (out.isEmpty()) {
            for (unpacked in unpackPackedJs(doc)) {
                out += extractAllDirects(unpacked)
                if (out.isNotEmpty()) break
            }
        }
        if (out.isEmpty()) {
            // JS redirect shell (voe.sx -> mirror domain).
            val redir = Regex(
                """window\.location(?:\.href)?\s*=\s*['"](https?://[^'"]+)['"]"""
            ).find(doc)?.groupValues?.get(1)
            if (!redir.isNullOrBlank()) {
                val inner = fetchTextA(redir, url)?.text
                if (inner != null) {
                    out += extractAllDirects(inner)
                    if (out.isEmpty()) {
                        for (unpacked in unpackPackedJs(inner)) {
                            out += extractAllDirects(unpacked)
                            if (out.isNotEmpty()) break
                        }
                    }
                }
            }
        }
        if (out.isEmpty()) {
            val src = Regex("""<iframe[^>]+src\s*=\s*["']([^"']+)["']""")
                .find(doc)?.groupValues?.get(1)
            if (!src.isNullOrBlank() && !src.startsWith("about:") &&
                (src.startsWith("http") || src.startsWith("//"))
            ) {
                val abs = if (src.startsWith("//")) "https:$src" else src
                val inner = fetchTextA(abs, url)?.text
                if (inner != null) {
                    out += extractAllDirects(inner)
                    if (out.isEmpty()) {
                        for (unpacked in unpackPackedJs(inner)) {
                            out += extractAllDirects(unpacked)
                            if (out.isNotEmpty()) break
                        }
                    }
                }
            }
        }
        val directs = out.take(3)
        return directs to if (directs.isEmpty()) "empty" else "ok"
    }

    private suspend fun emitDirect(
        label: String,
        directUrl: String,
        referer: String?,
        callback: (ExtractorLink) -> Unit
    ) {
        val isHls = directUrl.contains(".m3u8")
        val headers = LinkedHashMap<String, String>()
        if (!referer.isNullOrBlank()) headers["Referer"] = asciiSafe(referer)
        headers["User-Agent"] = browserUA
        val quality = Regex("""(360|480|720|1080)p""").find(directUrl)
            ?.groupValues?.get(1)?.toIntOrNull()
            ?: Qualities.Unknown.value
        runCatching {
            callback(
                newExtractorLink(
                    name,
                    label,
                    directUrl,
                    if (isHls) ExtractorLinkType.M3U8
                    else ExtractorLinkType.VIDEO
                ) {
                    this.referer = referer?.let { asciiSafe(it) } ?: ""
                    this.quality = quality
                    this.headers = headers
                }
            )
        }
    }

    /** DEBUG source: unroutable by law — never a playable test clip,
     *  because the player auto-advances to the next mirror. */
    private suspend fun emitDebug(
        diag: List<String>,
        callback: (ExtractorLink) -> Unit
    ) {
        runCatching {
            callback(
                newExtractorLink(
                    name,
                    "DEBUG " + diag.joinToString(" | "),
                    "https://127.0.0.1/hotcima-debug.m3u8",
                    ExtractorLinkType.M3U8
                ) {
                    this.quality = Qualities.Unknown.value
                }
            )
        }
    }
}
