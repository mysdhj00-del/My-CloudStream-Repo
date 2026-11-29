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
 * CinaMana (cinamana.online — سينمانا شبكتي) provider, v3 DIAGNOSTIC.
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
 * - No subtitle info was seen on the site, so v2 has no subtitle gear.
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
        // Phase A — WebView sniff (primary): let the page's JS run and
        // intercept the live traffic + read the live DOM.
        val sniff = sniffWatchPage(data)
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
            val (code, html) = fetchWatchHtml(data)
            fetchCode = code
            if (html != null) {
                val st = staticScan(html)
                allMedia += st.candidates
                best = pickBest(allMedia)
                // Phase C — ONE admin-ajax attempt (only when nothing
                // was found yet and the page gave us an endpoint +
                // nonce + post id).
                if (best == null && st.ajaxUrl != null && st.nonce != null) {
                    val postId = st.dataPostId ?: watchId(data)
                    if (postId != null) {
                        val (ajaxCode, ajaxBody) = tryAdminAjax(
                            st.ajaxUrl, postId, st.nonceField ?: "nonce", st.nonce, data, sniff.cookies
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
                    this.referer = data
                    this.headers = videoHeaders
                    this.quality = qualityOf(u)
                }
            )
            emittedSources++
        }
        // Embed URL: resolve through the stock extractors (only when
        // no direct media was emitted).
        if (emittedSources == 0 && embedUrl != null) {
            runCatching { loadExtractor(embedUrl, data, subtitleCallback, callback) }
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
