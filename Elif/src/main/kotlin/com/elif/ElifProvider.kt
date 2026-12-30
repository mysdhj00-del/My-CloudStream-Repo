package com.elif

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.Episode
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
import com.lagradost.cloudstream3.newAnimeSearchResponse
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.toNewSearchResponseList
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/**
 * Elif v1 (2026-12-30): w.elif.news / اليف فيديو, built to the
 * Brestj/MovizLand/HotCima standing spec. The sandbox is
 * Cloudflare-walled on every sampled HTML path, so raw markup was
 * mapped through the text crawler plus the shipped Abodabodd Elif
 * v2 artifact (31,058 B, sha256 == fileHash, manifest 2,
 * com.elif.ElifNewsPlugin, main domain n.elif.news). Merged from
 * that shipped artifact/source: card selectors
 * (ul.pm-ul-browse-videos / ul#pm-grid, .caption h3 a,
 * .pm-video-thumb img), detail selectors (h1[itemprop=name],
 * .serie_eps, #Season0, .tabcontent), search.php?keywords=, and
 * the playback chain link[itemprop=embedUrl] + #BiBplayer a.xtgo
 * -> .embeding ul li[data-embed], including packed-JS/m3u8 dig
 * and vidspeed Origin/Referer headers. Its custom solver and
 * coroutine use were NOT merged; this build uses the recoverable
 * CloudflareKiller pattern, sequential home, all distinct top
 * sections (numbered duplicate category aliases excluded), all
 * pages sideways, one poster per series, complete-episode merge,
 * dig-first playback, relay last, unroutable DEBUG with h= trail,
 * and Trailer v4. No Ramadan-by-year section exists on the site;
 * Ramadan titles live inside مسلسلات عربية.
 *
 * v2 (2026-12-30): on-device v1 opened to a black screen /
 * nothing («لايفتح شاشة سواء لاشي اطلاق»). Delivery verified
 * clean; defect proven in code: the home path could stack
 * unbounded Cloudflare solve burns — plain 25 s + TWO solver
 * candidates at timeout 120 each, and the 60 s cooldown was set
 * only when the solver returned a challenge page, never on
 * solver exception/timeout, so all 10 sequential sections could
 * repeat the burn and the first row alone exceeded host
 * patience. Fix: plain timeout 10 s, ONE bounded solve attempt
 * per call (candidates rotate across cooldown windows, solver
 * timeout 70), cooldown on ANY solver failure, getMainPage
 * catches Throwable, DIAG card on any empty first page, a last
 * «تشخيص Elif v2» diagnostic row (per-section HTTP/bytes/cards/
 * state + session card with device class), and load() returns
 * a visible diagnostic page instead of throwing. Home can now
 * never return nothing: cards, empty row, or DIAG card, bounded.
 */
class ElifProvider : MainAPI() {
    override var mainUrl = "https://w.elif.news"
    private val alternativeUrl = "https://n.elif.news"
    override var name = "Elif"
    override var lang = "ar"
    override val hasMainPage = true
    override val hasQuickSearch = false
    override val usesWebView = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Anime)
    override var sequentialMainPage = true

    companion object {
        private val killerLock = Any()
        @Volatile private var killer: CloudflareKiller? = null
        @Volatile private var solveBlockedUntilMs: Long = 0L
        @Volatile private var solveAttempts: Int = 0

        /** Per-section home diagnostic record (Brestj v19 pattern);
         *  companion-held so it survives provider recreation. */
        class DiagRecord(
            val name: String, val code: Int, val bytes: Int,
            val parsed: Int, val fresh: Int, val state: String,
            val via: String, val title: String, val error: String,
            val elapsedMs: Long
        )
        val diagRecords = java.util.concurrent.ConcurrentHashMap<String, DiagRecord>()
        fun cooldownRemainingSec(): Long =
            maxOf(0L, (solveBlockedUntilMs - System.currentTimeMillis()) / 1000)
        fun solveAttemptCount(): Int = solveAttempts
        fun hasPersistedCookie(): Boolean = persistedCookie() != null
        private const val SOLVE_COOLDOWN_MS = 60_000L
        private const val COOKIE_TTL_MS = 30 * 60 * 1000L
        private const val SOLVED_UA =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

        private fun currentKiller(): CloudflareKiller {
            var k = killer
            if (k == null) synchronized(killerLock) {
                k = killer ?: CloudflareKiller().also { killer = it }
            }
            return k!!
        }
        private fun resetKiller() = synchronized(killerLock) { killer = null }
        private fun noteSolveFailed() {
            resetKiller()
            solveBlockedUntilMs = System.currentTimeMillis() + SOLVE_COOLDOWN_MS
        }
        val isTv: Boolean by lazy {
            runCatching {
                val ctx = CloudStreamApp.context ?: return@runCatching false
                val uiMode = ctx.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
                uiMode == Configuration.UI_MODE_TYPE_TELEVISION ||
                    ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
            }.getOrDefault(false)
        }
        private fun prefs(): SharedPreferences? = runCatching {
            CloudStreamApp.context?.getSharedPreferences("elif_prefs", Context.MODE_PRIVATE)
        }.getOrNull()
        private fun persistCookie(cookie: String) {
            runCatching {
                prefs()?.edit()?.putString("cf_cookie", cookie)
                    ?.putLong("cf_cookie_ts", System.currentTimeMillis())?.apply()
            }
        }
        private fun persistedCookie(): String? {
            val p = prefs() ?: return null
            val ts = p.getLong("cf_cookie_ts", 0L)
            if (ts == 0L || System.currentTimeMillis() - ts > COOKIE_TTL_MS) return null
            return p.getString("cf_cookie", null)
        }
        private fun persistSolvedClearance() {
            val cookies = killer?.savedCookies?.entries
                ?.firstOrNull { it.key.contains("elif.news") }?.value ?: return
            if (cookies.isNotEmpty()) {
                persistCookie(cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
            }
        }
        private fun isChallengeText(text: String): Boolean =
            text.contains("Just a moment", true) ||
                text.contains("challenges.cloudflare.com", true) ||
                text.contains("cf-chl", true) ||
                text.contains("Verify you are human", true)
        private fun isChallengePage(code: Int, text: String): Boolean =
            text.contains("<title>Just a moment...</title>") ||
                ((code == 403 || code == 503) && isChallengeText(text))
    }

    private val browserUA = SOLVED_UA
    private val browserHeaders = mapOf(
        "User-Agent" to SOLVED_UA,
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8",
        "Accept-Language" to "ar-EG,ar;q=0.9,en-US;q=0.8,en;q=0.7",
        "sec-ch-ua" to "\"Not_A Brand\";v=\"8\", \"Chromium\";v=\"120\", \"Google Chrome\";v=\"120\"",
        "sec-ch-ua-mobile" to "?1",
        "sec-ch-ua-platform" to "\"Android\"",
        "Upgrade-Insecure-Requests" to "1"
    )

    private data class SiteFetch(val code: Int, val text: String, val via: String)

    private suspend fun fetchSite(url: String, allowSolve: Boolean): SiteFetch? {
        val saved = persistedCookie()
        val headers = if (saved == null) browserHeaders else browserHeaders + ("Cookie" to saved)
        val plain = runCatching {
            val r = app.get(url, headers = headers, timeout = 10)
            r.code to r.text
        }.getOrNull()
        if (plain != null && plain.first == 200 && !isChallengeText(plain.second)) {
            return SiteFetch(plain.first, plain.second, if (saved == null) "plain" else "plain+cookie")
        }
        if (plain != null && plain.first >= 400 && !isChallengePage(plain.first, plain.second)) {
            return SiteFetch(plain.first, plain.second, "plain")
        }
        if (!allowSolve) {
            return plain?.let { SiteFetch(it.first, it.second, "challenged-tv") }
        }
        if (System.currentTimeMillis() < solveBlockedUntilMs) {
            return plain?.let { SiteFetch(it.first, it.second, "challenged-cool") }
        }
        // ONE bounded solve attempt per call; candidates rotate
        // across cooldown windows (n first: the shipped addon's
        // domain). ANY failure — exception, timeout, challenge
        // page, non-200 — starts the cooldown, so sequential home
        // sections can never stack solve burns (v1 black screen).
        val attempt = synchronized(killerLock) { solveAttempts++ }
        val altCandidate = if (url.startsWith(mainUrl)) {
            alternativeUrl + url.removePrefix(mainUrl)
        } else url
        val candidate = if (attempt % 2 == 0) altCandidate else url
        val solved = runCatching {
            val r = app.get(candidate, headers = browserHeaders, interceptor = currentKiller(), timeout = 70)
            r.code to r.text
        }.getOrNull()
        if (solved != null && solved.first == 200 && !isChallengeText(solved.second)) {
            persistSolvedClearance()
            return SiteFetch(
                solved.first, solved.second,
                if (candidate.startsWith(alternativeUrl)) "solved-alt" else "solved"
            )
        }
        noteSolveFailed()
        return plain?.let { SiteFetch(it.first, it.second, "challenged") }
    }

    private val diagData = "$mainUrl/home8#elif-diag"

    override val mainPage = mainPageOf(
        "$mainUrl/newvideos.php" to "اخر الحلقات",
        "$mainUrl/topvideos.php" to "الملفات الآكثر مشاهدة",
        "$mainUrl/category.php?cat=movies" to "افلام",
        "$mainUrl/category.php?cat=aflam-earabiun" to "افلام عربي",
        "$mainUrl/category.php?cat=halqat-online" to "مسلسلات تركية",
        "$mainUrl/category.php?cat=arabic-series" to "مسلسلات عربية",
        "$mainUrl/category.php?cat=ajnabiat-mutarjima" to "مسلسلات اجنبية مترجمة",
        "$mainUrl/category.php?cat=indian-serie" to "مسلسلات هندية",
        "$mainUrl/category.php?cat=anime-series" to "مسلسلات انمي",
        "$mainUrl/category.php?cat=tv-progs" to "برامج ومنوعات تلفزيونية",
        diagData to "تشخيص Elif v2"
    )

    private fun cleanTitle(raw: String): String = raw.trim()
        .replace(Regex("""\s+"""), " ")
        .replace(Regex("""\s*\|\s*اليف فيديو.*$"""), "")
        .trim()
    private fun isAnimeTitle(title: String): Boolean =
        title.contains("انمي") || title.contains("أنمي") || title.contains("كرتون")
    private fun isSeriesTitle(title: String): Boolean =
        title.contains("الحلقة") || title.contains("الموسم") ||
            title.startsWith("مسلسل") || title.startsWith("برنامج") || isAnimeTitle(title)

    private fun seriesCore(title: String): String? {
        if (!title.contains("الحلقة") && !title.contains("الموسم")) return null
        var s = cleanTitle(title)
        s = s.replace(Regex("""\s*الموسم\s+.*$"""), "")
        s = s.replace(Regex("""\s*الحلقة\s+.*$"""), "")
        s = s.replace(Regex("""\s+(مترجمة|مترجم|مدبلجة|مدبلج|HD)\s*$""", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("""\s+\d{1,2}\s*$"""), "")
        return s.trim().ifBlank { null }
    }
    private fun normKey(s: String): String = s.lowercase(java.util.Locale.ROOT)
        .replace(Regex("""[^\p{L}\p{N}]+"""), "")

    private fun buildCard(title: String, href: String, poster: String?): SearchResponse {
        val year = Regex("""(19|20)\d{2}""").find(title)?.value?.toIntOrNull()
        return when {
            isAnimeTitle(title) -> newAnimeSearchResponse(title, href, TvType.Anime) {
                posterUrl = poster; this.year = year
            }
            isSeriesTitle(title) -> newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                posterUrl = poster; this.year = year
            }
            else -> newMovieSearchResponse(title, href, TvType.Movie) {
                posterUrl = poster; this.year = year
            }
        }
    }

    private fun parseCards(doc: Document): List<SearchResponse> {
        val scope = doc.selectFirst("#pm-grid") ?: doc
        val byUrl = LinkedHashMap<String, MutableList<Element>>()
        scope.select("a[href*=\"watch.php?vid=\"]").forEach { a ->
            val href = fixUrl(a.attr("href")).replace(alternativeUrl, mainUrl)
            byUrl.getOrPut(href) { mutableListOf() } += a
        }
        val merged = mutableListOf<SearchResponse>()
        for ((href, anchors) in byUrl) {
            var poster: String? = null
            var title: String? = null
            for (a in anchors) {
                val img = a.selectFirst("img")
                if (poster == null && img != null) {
                    poster = fixUrlNull(img.attr("data-src")) ?: fixUrlNull(img.attr("src"))
                }
                val candidates = listOf(
                    a.attr("title"), a.text(),
                    img?.attr("alt").orEmpty(), a.attr("aria-label")
                )
                for (candidate in candidates) {
                    val t = cleanTitle(candidate)
                    if (t.length >= 3 && !Regex("""^\d+:\d+(:\d+)?$""").matches(t) &&
                        !t.contains("للمشاهدة") && t != "▶"
                    ) { title = t; break }
                }
                if (title != null && poster != null) break
            }
            if (!title.isNullOrBlank()) merged += buildCard(title, href, poster)
        }
        val out = mutableListOf<SearchResponse>()
        val seenSeries = HashSet<String>()
        for (item in merged) {
            val core = seriesCore(item.name)
            if (core == null) { out += item; continue }
            if (!seenSeries.add(normKey(core))) continue
            out += buildCard(core, item.url, item.posterUrl)
        }
        return out
    }

    private class SectionState {
        var nextSitePage = 1
        val seen = HashSet<String>()
        val seenSeries = HashSet<String>()
    }
    private val sectionStates = HashMap<String, SectionState>()

    private fun sectionUrl(data: String, sitePage: Int): String {
        if (sitePage <= 1 || data.contains("topvideos.php")) return data
        return data + if (data.contains("?")) "&page=$sitePage" else "?page=$sitePage"
    }

    private fun pageTitleOf(text: String): String =
        Regex("""<title>([^<]{0,120})</title>""", RegexOption.IGNORE_CASE)
            .find(text.take(4000))?.groupValues?.get(1)?.trim().orEmpty()

    private fun diagCard(title: String, index: Int): SearchResponse =
        newMovieSearchResponse(title, "https://127.0.0.1/elif-diag/$index", TvType.Movie) {
            posterUrl = null
        }

    /** Last home row: fetches nothing, renders the per-section
     *  records so one screenshot names the on-device failure. */
    private fun diagnosticRow(request: MainPageRequest): HomePageResponse {
        val cards = mutableListOf<SearchResponse>()
        val contentSections = mainPage.filter { it.data != diagData }
        val recorded = contentSections.count { diagRecords.containsKey(it.data) }
        cards += diagCard(
            "تشخيص Elif v2 | جلسة | records=$recorded/${contentSections.size} | " +
                "dev=${if (isTv) "TV" else "PH"} | cookie=${if (hasPersistedCookie()) "yes" else "no"} | " +
                "cooldown=${cooldownRemainingSec()}s | solves=${solveAttemptCount()}",
            -1
        )
        contentSections.forEachIndexed { index, section ->
            val rec = diagRecords[section.data]
            cards += if (rec == null) {
                diagCard("pending | no fetch recorded | ${section.name}", index)
            } else {
                diagCard(
                    "${rec.code} | ${rec.bytes / 1024}KB | ${rec.fresh} fresh/${rec.parsed} parsed | " +
                        "${rec.state} | via=${rec.via} | ${rec.elapsedMs / 1000}s | ${rec.name}",
                    index
                )
            }
        }
        return newHomePageResponse(request.name, cards, false)
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (request.data == diagData) return diagnosticRow(request)
        val t0 = System.currentTimeMillis()
        val state = synchronized(sectionStates) {
            if (page <= 1) SectionState().also { sectionStates[request.data] = it }
            else sectionStates.getOrPut(request.data) { SectionState().apply { nextSitePage = page } }
        }
        val fresh = mutableListOf<SearchResponse>()
        var hasNext = false
        var fetches = 0
        var lastVia = "none"
        var lastCode = -1
        var lastBytes = 0
        var lastTitle = ""
        var parsedTotal = 0
        var errorText = ""
        try {
            while (fresh.size < 10 && fetches < 4) {
                val sitePage = state.nextSitePage
                val fetch = fetchSite(sectionUrl(request.data, sitePage), allowSolve = !isTv)
                fetches++
                state.nextSitePage = sitePage + 1
                if (fetch == null) break
                lastVia = fetch.via; lastCode = fetch.code
                lastBytes = fetch.text.toByteArray(Charsets.UTF_8).size
                lastTitle = pageTitleOf(fetch.text)
                if (fetch.code != 200 || isChallengeText(fetch.text)) break
                val doc = Jsoup.parse(fetch.text, request.data)
                val cards = parseCards(doc)
                parsedTotal += cards.size
                var freshHere = 0
                for (card in cards) {
                    val core = seriesCore(card.name) ?: card.name
                    if (!state.seen.add(card.url)) continue
                    if ((card.type == TvType.TvSeries || card.type == TvType.Anime) &&
                        !state.seenSeries.add(normKey(core))
                    ) continue
                    fresh += card; freshHere++
                }
                val next = sitePage + 1
                hasNext = cards.isNotEmpty() && freshHere > 0 &&
                    !request.data.contains("topvideos.php") &&
                    doc.select("a[href*=page=$next]").isNotEmpty()
                if (!hasNext) break
            }
        } catch (e: Throwable) {
            if (e.javaClass.name.endsWith("CancellationException")) throw e
            hasNext = false
            errorText = e.javaClass.simpleName + ": " + (e.message ?: "")
        }
        if (page <= 1) {
            val stateWord = when {
                errorText.isNotBlank() -> "exception"
                lastCode == -1 -> "no-response"
                lastCode == 200 && lastTitle.contains("Just a moment") -> "CF-challenge"
                lastVia.startsWith("challenged") -> "CF-challenge"
                lastCode != 200 -> "http-error"
                parsedTotal == 0 -> "zero-cards"
                else -> "content"
            }
            diagRecords[request.data] = DiagRecord(
                request.name, lastCode, lastBytes, parsedTotal, fresh.size,
                stateWord, lastVia, lastTitle, errorText,
                System.currentTimeMillis() - t0
            )
        }
        if (fresh.isEmpty() && page <= 1) {
            val diag = buildCard(
                "تشخيص Elif v2 | ${request.name} | code=$lastCode | via=$lastVia | dev=${if (isTv) "TV" else "PH"}",
                "$mainUrl/home8", null
            )
            return newHomePageResponse(request.name, listOf(diag), false)
        }
        return newHomePageResponse(request.name, fresh, hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> =
        search(query, 1)?.items ?: emptyList()

    override suspend fun search(query: String, page: Int): SearchResponseList? {
        if (query.isBlank() || page < 1) {
            return emptyList<SearchResponse>().toNewSearchResponseList(false)
        }
        val q = java.net.URLEncoder.encode(query, "UTF-8")
        val url = "$mainUrl/search.php?keywords=$q" + if (page > 1) "&page=$page" else ""
        val fetch = fetchSite(url, allowSolve = !isTv)
            ?: return emptyList<SearchResponse>().toNewSearchResponseList(false)
        if (fetch.code != 200 || isChallengeText(fetch.text)) {
            return emptyList<SearchResponse>().toNewSearchResponseList(false)
        }
        val doc = Jsoup.parse(fetch.text, url)
        val cards = parseCards(doc)
        val hasNext = cards.isNotEmpty() && doc.select("a[href*=page=${page + 1}]").isNotEmpty()
        return cards.toNewSearchResponseList(hasNext)
    }

    private val seasonOrdinals = mapOf(
        "الأول" to 1, "الاول" to 1, "الثاني" to 2, "الثالث" to 3, "الرابع" to 4,
        "الخامس" to 5, "السادس" to 6, "السابع" to 7, "الثامن" to 8, "التاسع" to 9,
        "العاشر" to 10, "الحادي عشر" to 11, "الثاني عشر" to 12
    )
    private fun seasonOfOrNull(title: String): Int? {
        Regex("""الموسم\s+(\d{1,2})""").find(title)?.let {
            return it.groupValues[1].toIntOrNull()
        }
        for ((word, num) in seasonOrdinals) {
            if (title.contains("الموسم $word") || title.contains("موسم $word")) return num
        }
        Regex("""(?:^|\s)(\d{1,2})\s+الحلقة""").find(title)?.let {
            return it.groupValues[1].toIntOrNull()
        }
        return null
    }
    private fun variantOf(title: String): String = when {
        title.contains("مدبلج") -> "مدبلج"
        title.contains("مترجم") -> "مترجم"
        title.contains("VIP") -> "VIP"
        else -> ""
    }

    private var cachedDetailUrl: String? = null
    private var cachedDetailText: String? = null

    private suspend fun diagLoadPage(url: String, title: String, plotText: String): LoadResponse =
        newMovieLoadResponse(title, url, TvType.Movie, url) {
            posterUrl = null; plot = plotText
        }

    override suspend fun load(url: String): LoadResponse {
        // Diagnostic-row cards: tap opens the full record as text.
        if (url.startsWith("https://127.0.0.1/elif-diag/")) {
            val index = url.removePrefix("https://127.0.0.1/elif-diag/")
                .toIntOrNull() ?: -1
            val contentSections = mainPage.filter { it.data != diagData }
            val plotText = if (index < 0) {
                val recorded = contentSections.count { diagRecords.containsKey(it.data) }
                "تشخيص Elif v2 | جلسة\nrecords=$recorded/${contentSections.size}\n" +
                    "dev=${if (isTv) "TV" else "PH"}\ncookie=${if (hasPersistedCookie()) "yes" else "no"}\n" +
                    "cooldown=${cooldownRemainingSec()}s\nsolves=${solveAttemptCount()}\n" +
                    "mainUrl=$mainUrl"
            } else {
                val section = contentSections.getOrNull(index)
                val rec = section?.let { diagRecords[it.data] }
                if (section == null || rec == null) {
                    "pending | no fetch recorded | ${section?.name ?: "?"}"
                } else {
                    "تشخيص Elif v2 | ${rec.name}\ncode=${rec.code}\nbytes=${rec.bytes}\n" +
                        "parsed=${rec.parsed}\nfresh=${rec.fresh}\nstate=${rec.state}\n" +
                        "via=${rec.via}\ntitle=${rec.title}\nerror=${rec.error}\n" +
                        "elapsed=${rec.elapsedMs}ms\nurl=${section.data}"
                }
            }
            return diagLoadPage(url, "تشخيص Elif v2", plotText)
        }
        val fetch = fetchSite(url, allowSolve = true)
        if (fetch == null || fetch.code != 200 || isChallengeText(fetch.text)) {
            return diagLoadPage(
                url, "تشخيص Elif v2 | تعذر فتح التفاصيل",
                "code=${fetch?.code ?: -1}\nvia=${fetch?.via ?: "null"}\n" +
                    "dev=${if (isTv) "TV" else "PH"}\nurl=$url"
            )
        }
        cachedDetailUrl = url; cachedDetailText = fetch.text
        val doc = Jsoup.parse(fetch.text, url)
        val rawTitle = doc.selectFirst("h1[itemprop=name]")?.text()?.trim()
            ?: doc.selectFirst("meta[property=\"og:title\"]")?.attr("content")
            ?: doc.title()
        val title = cleanTitle(rawTitle)
        if (title.isBlank() || title.contains("Just a moment")) {
            return diagLoadPage(
                url, "تشخيص Elif v2 | تعذر فتح التفاصيل",
                "no title\ndev=${if (isTv) "TV" else "PH"}\nurl=$url"
            )
        }
        val poster = fixUrlNull(doc.selectFirst("meta[property=\"og:image\"]")?.attr("content"))
            ?: fixUrlNull(doc.select("img[src*=\"/uploads/thumbs/\"]").firstOrNull()?.attr("src"))
        val plot = doc.selectFirst("meta[property=\"og:description\"]")?.attr("content")
            ?.trim()?.ifBlank { null }
            ?: doc.selectFirst("meta[name=\"description\"]")?.attr("content")?.trim()?.ifBlank { null }
        val year = Regex("""(19|20)\d{2}""").find(title)?.value?.toIntOrNull()
        val core = seriesCore(title) ?: title
        val coreKey = normKey(core.removePrefix("مسلسل").removePrefix("انمي").removePrefix("برنامج").trim())

        class Collected(val season: Int, val ep: Int?, val variant: String, val title: String, val href: String)
        val collected = mutableListOf<Collected>()
        val seenHrefs = HashSet<String>()
        val seenTriples = HashSet<Triple<Int, Int, String>>()
        fun addCollected(season: Int, ep: Int?, variant: String, epTitle: String, href: String) {
            val cleanHref = href.replace(alternativeUrl, mainUrl)
            if (!seenHrefs.add(cleanHref)) return
            if (ep != null && !seenTriples.add(Triple(season, ep, variant))) return
            collected += Collected(season, ep, variant, epTitle, cleanHref)
        }
        fun collectFrom(d: Document, requireCore: Boolean) {
            var trackedSeason: Int? = null
            val byUrl = LinkedHashMap<String, MutableList<Triple<Int?, Int?, String>>>()
            d.select("h1, h2, h3, h4, a[href*=\"watch.php?vid=\"]").forEach { el ->
                if (el.tagName().startsWith("h")) {
                    seasonOfOrNull(el.text())?.let { trackedSeason = it }
                    return@forEach
                }
                val href = fixUrl(el.attr("href"))
                val text = cleanTitle(el.attr("title").ifBlank { el.text() })
                val numbered = Regex("""^(\d{1,4})\s*حلقة$""").find(text)
                val parentSeason = generateSequence(el.parent()) { it.parent() }
                    .mapNotNull { parent ->
                        Regex("""(?i)season(\d{1,2})""").find(parent.id())?.groupValues?.get(1)?.toIntOrNull()
                    }.firstOrNull()
                if (numbered != null) {
                    byUrl.getOrPut(href) { mutableListOf() } +=
                        Triple(numbered.groupValues[1].toIntOrNull(), parentSeason ?: trackedSeason, text)
                } else if (text.contains("الحلقة")) {
                    val ep = Regex("""الحلقة\s+(\d{1,4})""").find(text)?.groupValues?.get(1)?.toIntOrNull()
                    byUrl.getOrPut(href) { mutableListOf() } +=
                        Triple(ep, seasonOfOrNull(text) ?: parentSeason ?: trackedSeason, text)
                }
            }
            for ((href, variants) in byUrl) {
                val best = variants.filter { it.first != null }
                    .maxByOrNull { if (it.second != null) 1 else 0 }
                    ?: variants.firstOrNull() ?: continue
                val numberedStrip = Regex("""^\d{1,4}\s*حلقة$""").matches(best.third)
                if (requireCore && !numberedStrip && coreKey.length >= 3 &&
                    !normKey(best.third).contains(coreKey)
                ) continue
                addCollected(best.second ?: seasonOfOrNull(title) ?: 1, best.first, variantOf(best.third), best.third, href)
            }
        }

        val hasStrip = doc.selectFirst(".serie_eps, #Season0, .tabcontent") != null
        collectFrom(doc, requireCore = true)

        // Per-series category (last category breadcrumb) can hold the
        // complete run when the strip is truncated; bounded pages.
        val categoryLinks = doc.select("a[href*=\"category.php?cat=\"]")
            .map { fixUrl(it.attr("href")).replace(alternativeUrl, mainUrl) }
            .distinct()
        val seriesCategory = categoryLinks.lastOrNull { link ->
            mainPage.none { it.data == link }
        }
        if ((hasStrip || title.contains("الحلقة")) && seriesCategory != null) {
            for (page in 1..24) {
                val catUrl = seriesCategory + if (page > 1) "&page=$page" else ""
                val catFetch = fetchSite(catUrl, allowSolve = !isTv) ?: break
                if (catFetch.code != 200 || isChallengeText(catFetch.text)) break
                val before = collected.size
                collectFrom(Jsoup.parse(catFetch.text, catUrl), requireCore = true)
                val catDoc = Jsoup.parse(catFetch.text, catUrl)
                if (catDoc.select("a[href*=page=${page + 1}]").isEmpty()) break
                if (page > 2 && collected.size == before && page > 8) break
            }
        }

        // Sibling seasons/variants via search; no zero-new early stop.
        var searchCore = core.removePrefix("مسلسل").removePrefix("انمي").removePrefix("برنامج").trim()
            .replace(Regex("""\s+(مترجمة|مترجم|مدبلجة|مدبلج|VIP)\s*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+\d{1,2}\s*$"""), "").trim()
        if (collected.isNotEmpty() && searchCore.length >= 3) {
            for (page in 1..8) {
                val searchUrl = "$mainUrl/search.php?keywords=" +
                    java.net.URLEncoder.encode(searchCore, "UTF-8") +
                    if (page > 1) "&page=$page" else ""
                val searchFetch = fetchSite(searchUrl, allowSolve = !isTv) ?: break
                if (searchFetch.code != 200 || isChallengeText(searchFetch.text)) break
                collectFrom(Jsoup.parse(searchFetch.text, searchUrl), requireCore = true)
            }
        }

        val counts = HashMap<Pair<Int, Int?>, Int>()
        for (c in collected) if (c.ep != null) counts[c.season to c.ep] = (counts[c.season to c.ep] ?: 0) + 1
        val episodes = collected.map { c ->
            newEpisode(c.href) {
                name = c.ep?.let { n ->
                    if ((counts[c.season to n] ?: 0) > 1 && c.variant.isNotBlank()) {
                        "الحلقة $n (${c.variant})"
                    } else "الحلقة $n"
                } ?: c.title
                season = c.season
                episode = c.ep
                posterUrl = poster
            }
        }.sortedWith(compareBy({ it.season ?: 1 }, { it.episode ?: 0 }))

        val recommendations = parseCards(doc)
            .filter { it.url != url && normKey(seriesCore(it.name) ?: it.name) != normKey(core) }
            .take(20)
        val displayTitle = if (episodes.isNotEmpty()) core else title
        return if (episodes.isNotEmpty() && (hasStrip || title.contains("الحلقة") || episodes.size >= 2)) {
            newTvSeriesLoadResponse(
                displayTitle, url,
                if (isAnimeTitle(title)) TvType.Anime else TvType.TvSeries,
                episodes
            ) {
                posterUrl = poster; this.plot = plot; this.year = year
                this.recommendations = recommendations
                trailers = trailerFor(displayTitle, isSeries = true)
            }
        } else {
            newMovieLoadResponse(
                title, url,
                if (isAnimeTitle(title)) TvType.Anime else TvType.Movie,
                url
            ) {
                posterUrl = poster; this.plot = plot; this.year = year
                this.recommendations = recommendations
                trailers = trailerFor(title)
            }
        }
    }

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


    private val digFirstHosts = listOf(
        "vidspeed", "liiivideo", "vidoba", "anafast", "mp4plus",
        "uqload", "ok.ru", "vidmoly", "mixdrop", "streamwish",
        "filemoon", "voe", "doodstream", "streamtape"
    )

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val t0 = System.currentTimeMillis()
        val pageUrl = data.trim()
        val text = if (cachedDetailUrl == pageUrl) cachedDetailText else null
        val fetch = if (text == null) fetchSite(pageUrl, allowSolve = true) else null
        val html = text ?: fetch?.text
        if (html == null || (fetch != null && (fetch.code != 200 || isChallengeText(fetch.text)))) {
            emitDebug(listOf("Elif v2", "watch-fail", "code=${fetch?.code ?: -1}", "via=${fetch?.via ?: "cache"}"), callback)
            return true
        }
        val doc = Jsoup.parse(html, pageUrl)
        val embeds = LinkedHashMap<String, String>()
        fun addEmbed(raw: String?, referer: String) {
            val src = raw?.trim().orEmpty()
            if (src.isBlank() || src.startsWith("about:") || src.contains("127.0.0.1")) return
            val abs = when {
                src.startsWith("//") -> "https:$src"
                src.startsWith("http") -> src
                else -> fixUrl(src)
            }
            if (abs.contains("elif.news") && !abs.contains("/embed")) return
            embeds.putIfAbsent(abs, referer)
        }
        addEmbed(doc.selectFirst("link[itemprop=embedUrl]")?.attr("href"), pageUrl)
        doc.select("iframe[src], [data-embed], [data-embed-url], [data-src]").forEach { el ->
            addEmbed(
                el.attr("src").ifBlank { el.attr("data-embed") }
                    .ifBlank { el.attr("data-embed-url") }.ifBlank { el.attr("data-src") },
                pageUrl
            )
        }
        // Shipped-artifact chain: watch page -> #BiBplayer a.xtgo ->
        // player page -> .embeding ul li[data-embed].
        val xtgo = doc.selectFirst("#BiBplayer a.xtgo")?.attr("href")
        var xtgoState = if (xtgo.isNullOrBlank()) "none" else "found"
        if (!xtgo.isNullOrBlank()) {
            val playerUrl = fixUrl(xtgo)
            val playerFetch = fetchSite(playerUrl, allowSolve = true)
            if (playerFetch != null && playerFetch.code == 200 && !isChallengeText(playerFetch.text)) {
                xtgoState = "ok"
                val playerDoc = Jsoup.parse(playerFetch.text, playerUrl)
                playerDoc.select(".embeding ul li, .embeding li, [data-embed], [data-embed-url], iframe[src]")
                    .forEach { el ->
                        addEmbed(
                            el.attr("data-embed").ifBlank { el.attr("data-embed-url") }
                                .ifBlank { el.attr("src") },
                            playerUrl
                        )
                    }
                Regex("""https?://[^\s"'<>\\]+/(?:embed|e|v)/[^\s"'<>\\]+""")
                    .findAll(playerFetch.text).forEach { addEmbed(it.value, playerUrl) }
            } else {
                xtgoState = "http${playerFetch?.code ?: -1}/${playerFetch?.via ?: "null"}"
            }
        }

        var emitted = 0
        var extCount = 0
        var digCount = 0
        var relayCount = 0
        var skipped = 0
        val trail = LinkedHashMap<String, Int>()
        fun note(host: String, outcome: String) {
            val short = host.removePrefix("www.").substringBefore(".").ifBlank { "?" }
            val key = "$short:$outcome"
            trail[key] = (trail[key] ?: 0) + 1
        }
        val counting: (ExtractorLink) -> Unit = { emitted++; callback(it) }
        val ranked = embeds.entries.sortedBy { (src, _) ->
            val host = hostOf(src)
            val idx = digFirstHosts.indexOfFirst { host.contains(it) }
            if (idx >= 0) idx else digFirstHosts.size
        }
        for ((src, referer) in ranked) {
            if (emitted >= 10 || System.currentTimeMillis() - t0 > 35_000) {
                skipped++; note(hostOf(src), "skip"); continue
            }
            val host = hostOf(src)
            if (src.contains(".m3u8") || src.contains(".mp4")) {
                emitDirect(host, src, referer, counting); digCount++; note(host, "direct1"); continue
            }
            val (directs, why) = digAllForDirects(src, referer)
            if (directs.isNotEmpty()) {
                for (direct in directs) {
                    emitDirect(host, direct, src, counting); digCount++
                }
                note(host, "ok${directs.size}")
                continue
            }
            val before = emitted
            runCatching { loadExtractor(src, referer, subtitleCallback, counting) }
            val extHere = emitted - before
            extCount += extHere
            note(host, "$why/ext$extHere")
        }
        if (emitted == 0) {
            for ((src, referer) in ranked.take(3)) {
                if (System.currentTimeMillis() - t0 > 45_000) break
                val before = emitted
                runCatching { relayResolve(src, referer, counting) }
                val here = emitted - before
                relayCount += here
                note(hostOf(src), "relay$here")
                if (emitted > 0) break
            }
        }
        val secs = (System.currentTimeMillis() - t0) / 1000
        emitDebug(
            listOf(
                "Elif v2", "srv=${embeds.size}", "xtgo=$xtgoState",
                "ext=$extCount", "dig=$digCount", "relay=$relayCount",
                "skip=$skipped", "t=${secs}s", "h=" + trailText(trail)
            ),
            callback
        )
        return true
    }

    private fun trailText(trail: Map<String, Int>): String =
        trail.entries.joinToString(",") { (k, n) -> if (n > 1) "${k}x$n" else k }

    private suspend fun relayResolve(
        embed: String,
        referer: String,
        callback: (ExtractorLink) -> Unit
    ) {
        val url = "https://egydead-stremio.onrender.com/relay/resolve?url=" +
            java.net.URLEncoder.encode(embed, "UTF-8") +
            "&ref=" + java.net.URLEncoder.encode(referer, "UTF-8")
        val text = runCatching { app.get(url, headers = browserHeaders, timeout = 25).text }.getOrNull() ?: return
        for (direct in extractAllDirects(text)) {
            emitDirect(hostOf(embed), direct, embed, callback)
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
        if ((referer ?: "").contains("vidspeed")) {
            val origin = Regex("""^(https?://[^/]+)""").find(referer ?: "")?.groupValues?.get(1)
            if (origin != null) { headers["Origin"] = origin; headers["Referer"] = "$origin/" }
        }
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


    private suspend fun emitDebug(
        diag: List<String>,
        callback: (ExtractorLink) -> Unit
    ) {
        runCatching {
            callback(
                newExtractorLink(
                    name,
                    "DEBUG " + diag.joinToString(" | "),
                    "https://127.0.0.1/elif-debug.m3u8",
                    ExtractorLinkType.M3U8
                ) { quality = Qualities.Unknown.value }
            )
        }
    }
}
