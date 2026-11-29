package com.cinamana

import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.SubtitleFile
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
import com.lagradost.cloudstream3.toNewSearchResponseList
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

/**
 * CinaMana (cinamana.online — سينمانا شبكتي) provider, v1 DIAGNOSTIC.
 *
 * Site (verified live on the phone's browser, 2026-11-29):
 * - WordPress, theme "cinemana". Cloudflare Turnstile blocks every
 *   non-browser client, so EVERY fetch goes through CloudflareKiller.
 * - Home /main/ carries 5 sections (12 cards each). A card is an <a>
 *   to watch=<id>/ holding an <h3> title; the poster is a CSS
 *   background-image on the card (no <img> element).
 * - Search is ?s=<query>. Watch pages are watch=<id>/.
 * - The player is Vidstack, native in the page, autoplay, no server
 *   list at all. The video URL is handed to the player at runtime and
 *   is not in the post JSON or the rendered text — v1 tests whether it
 *   is in the page HTML (player element src, direct playlists/files,
 *   JS file/src assignments, source/video tags) and reports what it
 *   found in a DEBUG line on every watch page.
 * - No subtitle info was seen on the site, so v1 has no subtitle gear.
 * - No trailer. No background fill. No other-site code.
 */
class CinaManaProvider : MainAPI() {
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

    private val bgUrlRegex = Regex("""url\(\s*['"]?([^'")]+)['"]?\s*\)""")

    /** Poster URL from a CSS background-image on the element or a descendant. */
    private fun backgroundPoster(el: Element): String? {
        val els = ArrayList<Element>()
        els.add(el)
        els.addAll(el.allElements)
        for (e in els) {
            val style = e.attr("style")
            if (style.isBlank()) continue
            val m = bgUrlRegex.find(style) ?: continue
            val u = fixUrlNull(m.groupValues[1].trim()) ?: continue
            val lower = u.lowercase()
            if (lower.contains("uploads") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
                lower.endsWith(".png") || lower.endsWith(".webp")
            ) return u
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
            val url = fixUrl(href)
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
        return out
    }

    // ---------- home ----------

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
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

    // ---------- search ----------

    override suspend fun search(query: String, page: Int): SearchResponseList? {
        if (query.isBlank() || page < 1) {
            return emptyList<SearchResponse>().toNewSearchResponseList(false)
        }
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
        return fresh.toNewSearchResponseList(hasNext)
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

        // Rating from the page text (the «القصة» card carries «IMDB X.Y»).
        val pageText = doc.text()
        val imdb = Regex("""IMDB\s*([0-9]+(?:\.[0-9]+)?)""").find(pageText)?.groupValues?.get(1)

        // Poster: background-image on the page first, then og:image,
        // then the WordPress post JSON.
        var poster: String? = null
        for (el in doc.select("[style]")) {
            val style = el.attr("style")
            if (!style.contains("url(")) continue
            val m = bgUrlRegex.find(style) ?: continue
            val u = fixUrlNull(m.groupValues[1].trim()) ?: continue
            if (u.contains("uploads")) {
                poster = u
                break
            }
        }
        if (poster == null) {
            poster = fixUrlNull(doc.selectFirst("meta[property=\"og:image\"]")?.attr("content"))
        }
        var plot: String? = null
        val id = watchId(url)
        if (id != null) {
            val (wpPlot, wpPoster) = wpPostInfo(id)
            if (plot == null) plot = wpPlot
            if (poster == null) poster = wpPoster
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
        val episodes = ArrayList<Episode>()
        val seenEp = HashSet<Int>()
        var inEpSection = false
        var season = seasonFromText(rawTitle) ?: 1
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
            if (el.tagName() != "a") continue
            val href = el.attr("href")
            if (!href.contains("watch=")) continue
            val epNum = Regex("""الحلقة\s*(\d{1,4})""").find(norm(el.text()))
                ?.groupValues?.get(1)?.toIntOrNull() ?: continue
            // Dedup by episode number — the same episode can appear
            // twice with different ids; keep the FIRST id.
            if (!seenEp.add(epNum)) continue
            val epUrl = fixUrl(href)
            episodes.add(
                newEpisode(epUrl) {
                    this.name = "الحلقة $epNum"
                    this.season = season
                    this.episode = epNum
                }
            )
        }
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
                url
            ) {
                this.posterUrl = poster
                this.plot = fullPlot
                this.year = year
            }
        }
    }

    // ---------- playback (DIAGNOSTIC v1) ----------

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

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        var fetchCode = "err"
        var html: String? = null
        var res = runCatching {
            app.get(data, headers = browserHeaders, referer = "$mainUrl/main/", interceptor = cloudflareKiller)
        }.getOrNull()
        if (res == null || res.code != 200) {
            Thread.sleep(1200)
            res = runCatching {
                app.get(data, headers = browserHeaders, referer = "$mainUrl/main/", interceptor = cloudflareKiller)
            }.getOrNull() ?: res
        }
        if (res != null) {
            fetchCode = res.code.toString()
            if (res.code == 200) html = res.text
        }

        val candidates = LinkedHashSet<String>()
        if (html != null) {
            // 1. Player element: <media-player src="...">.
            Regex(
                """<media-player[^>]*?\s(?:src|data-src)\s*=\s*["']([^"']+)["']""",
                RegexOption.IGNORE_CASE
            ).findAll(html).forEach { m -> candidates += m.groupValues[1].trim() }
            // 2. Direct HLS playlists.
            Regex("""https?://[^\s"'<>\\]+\.m3u8(\?[^\s"'<>\\]*)?""")
                .findAll(html).forEach { m -> candidates += m.value }
            // 3. Direct mp4 files.
            Regex("""https?://[^\s"'<>\\]+\.mp4(\?[^\s"'<>\\]*)?""")
                .findAll(html).forEach { m -> candidates += m.value }
            // 4. JS file/src assignments: "file": "URL", src: "URL".
            Regex("""(?:"file"|'file'|src)\s*:\s*["'](https?://[^"']+)["']""")
                .findAll(html).forEach { m -> candidates += m.groupValues[1].trim() }
            // 5. <source> / <video> tags.
            Regex(
                """<(?:source|video)[^>]*?\ssrc\s*=\s*["']([^"']+)["']""",
                RegexOption.IGNORE_CASE
            ).findAll(html).forEach { m -> candidates += m.groupValues[1].trim() }
        }

        // Keep only usable video URLs: drop site pages, scripts, styles,
        // images, fonts and analytics/tracking hosts.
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
        }.distinct()

        var m3u8Count = 0
        var mp4Count = 0
        for (u in kept) {
            val lower = u.lowercase()
            if (lower.contains(".m3u8")) m3u8Count++
            if (lower.contains(".mp4")) mp4Count++
            val type = if (lower.contains(".m3u8")) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            callback(
                newExtractorLink("CinaMana", hostOf(u), u, type) {
                    this.referer = data
                    this.headers = browserHeaders
                    this.quality = qualityOf(u)
                }
            )
        }

        // DEBUG line (unroutable — never a playable clip): what the
        // extraction found on this watch page.
        val firstDom = kept.firstOrNull()?.let { hostOf(it) } ?: "none"
        val dbgName = if (fetchCode == "err") {
            "DBG v1 fetch=err cand=0 m3u8=0 mp4=0 dom=none"
        } else {
            "DBG v1 fetch=$fetchCode cand=${kept.size} m3u8=$m3u8Count mp4=$mp4Count dom=$firstDom"
        }
        callback(
            newExtractorLink(
                "CinaMana",
                dbgName,
                "http://127.0.0.1/cinamana-debug",
                ExtractorLinkType.M3U8
            ) {
                this.quality = Qualities.Unknown.value
            }
        )
        return true
    }
}
