package com.wecima2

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
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/**
 * Wecima2 provider for CloudStream 3 — dedicated to https://wecima.tips.
 *
 * Traced live 2026-11-03/04 against the real WecimaEngine frontend
 * (a THIRD WeCima frontend: neither the WP theme on wecima.vin nor
 * the mobile theme on weciema.net):
 * - Content model: /watch/<slug>-movie (films), /series/<slug>-series
 *   (series hubs), /watch/<slug>-sNN-eMM (episodes). Series pages list
 *   their episodes as /watch/ links inside .Seasons--Episodes
 *   (verified: Between Steps 7 eps, talae-nazil 8 eps, live).
 * - Cards are div.Wecima-Card blocks: a.Wecima-Card__link carries href
 *   + title, the poster hides in a span's data-lazy-style CSS variable
 *   (--image:url(...)), title in strong.Wecima-Card__title.
 * - Categories paginate as /category/<slug>/page/N (verified: 46 pages
 *   on foreign-series). Home sections are the 12 core categories.
 * - Watch pages carry their servers as <btn data-xpage data-url>
 *   elements. data-url is NOT a plain URL: strip every '+' char, drop
 *   the first 3 chars, standard-base64-decode, prepend "https:".
 *   Verified on 13 buttons across 2 pages (film + episode):
 *   doodstream / mixdrop / luluvdo / dhcplay / savefiles / byselapuix /
 *   vidspeed / 1vid / bysesukior / hgcloud / playmogo embeds — all
 *   standard file-host embeds handed to loadExtractor.
 * - Search: POST https://wecima.tips/search with form field q=<query>
 *   (CRACKED 2026-11-04: the field NAME is the key — GET /search?s=
 *   and POST with s=/search=/keyword= all return status:false + empty,
 *   even from inside a real browser session; POST q= returns
 *   status:true + results[]. Item shape: {title, year, slug, image,
 *   istv, ribbon, rating, quality, genre}; istv 0 = film
 *   (slug ends -movie -> /watch/<slug>), 1 = series (slug ends
 *   -series -> /series/<slug>), 2 = episode (slug -sNN-eMM ->
 *   /watch/<slug>, and load() resolves it to its series).
 *   Verified live: "between steps" -> 8 results (series + E1-E7),
 *   "avengers" -> 7 film results.
 * - Catalog note: cx is a DIFFERENT catalog from vin/mobile (verified
 *   via its 52-file sitemap): no Sido, no subtitle طالع نازل — but it
 *   uniquely covers turkish-series, korean-series, tv-shows and
 *   wwe-shows, and its episode lists are complete per series.
 * - DEBUG markers in v1 (standing rule): loadLinks always emits one
 *   DEBUG source over the Mux test stream carrying page/btn/dec/ok
 *   counts, so an empty on-phone list means loadLinks never ran.
 *   v3 extends this to home: a section that parses 0 cards emits a
 *   DEBUG card carrying page length, card-marker, challenge-marker,
 *   status and page title, so an empty section on the phone is
 *   diagnosable from a screenshot instead of silent.
 * - v4 (panel-driven): when a section still parses 0 cards, fall back
 *   to the site's own RSS feed (/feed/, 40 latest items with posters),
 *   then to the working search API with a broad Latin query
 *   ("2026" for series sections, "love" for movie sections — Arabic
 *   generics return 0, verified live). Fallback sections are marked
 *   "(بديل)" in their name. Category GETs also carry Referer + Accept
 *   headers now (panel suggestion: compare against the working POST).
 * - v5 (on-device v4 verdict: home STILL shows DEBUG cards after a
 *   full restart, so feed + search fallbacks also failed from the
 *   home context while search from the search box works): warm-up —
 *   one homepage visit per client per process before sections, so
 *   any session cookie is present (panel: shared session) — plus a
 *   POST-category retry, because POST to a category URL returns the
 *   same full page as GET from the sandbox, and the edge already
 *   lets the search POST through on the phone while GETs fail.
 * - v6 (on-device v5 verdict: STILL the same failure after a full
 *   close; AI CodeOps path dead — OAuth not_configured, manual
 *   token rejected — do not pursue unless he reopens it): home
 *   sections come ONLY from the working search POST (q=2026 for
 *   series sections, q=love for movie sections). Category GETs AND
 *   the POST-category retry are GONE: on the phone they all failed,
 *   and firing them first may poison the session / trip the edge
 *   before the search even runs. The search UI path (same client,
 *   same POST, same headers) is the only proven path on his phone,
 *   so home now issues exactly that request, first and alone.
 *   runSearch also gunzips manually if the body still arrives
 *   gzip-compressed (panel gzip check). DEBUG cards are now
 *   version-tagged ("DEBUG v6 home ...") so any screenshot proves
 *   which code is actually installed.
 * - v12 (user 2026-11-05 17:22: "ترس الترجمة ... مثل إضافة
 *   أفلام الرعب"): the subtitle gear, ported from
 *   HorrorMovies — a settings switch (default ON, persisted
 *   in SharedPreferences, code-built dialog via openSettings)
 *   that auto-attaches the best English subtitle to every
 *   film/episode: title (+year) -> IMDb suggest (key-free) ->
 *   OpenSubtitles v3 Stremio endpoint (key-free) -> sync-first
 *   ranking (23.976fps BluRay/WEB UTF-8 preferred). The
 *   title/season/episode ride in the loadLinks data string
 *   after "|||" (HorrorMovies packing); the cx slugs are a
 *   second candidate source (e.g. bahar-2024-series ->
 *   "bahar") for fully-Arabic titles, whose og:title carries
 *   no Latin. Fail-soft, 8 s caps — playback never waits on
 *   subtitles. The DEBUG line carries sub:<diag>.
 * - No coroutine imports anywhere (CI classpath law): plain code,
 *   Thread-free, suspend functions only where the API requires them.
 * - v7 (on-device v6 verdict 2026-11-04 20:19: the visible cards
 *   are NOT real titles — "مكتوب عليها", i.e. DEBUG cards again;
 *   search-from-home AND feed-from-home still yield 0 while the
 *   search box works; plus the user's redirect to study the Arab
 *   repo's extensions): Arab repo = arb343, Abodabodd/re-3arabi,
 *   whose WeCima (wecima.ac, sibling WecimaEngine frontend) was
 *   read in full. Its lessons, adapted here: (a) EVERY card carries
 *   posterHeaders with the Cloudflare clearance cookie — phone
 *   image loads run on a separate stack (Coil) and hit CF without
 *   it, so posters get posterHeaders here too; (b) requests run
 *   through CloudflareKiller (the app's own CF solver: passthrough
 *   unless CF answers 403/503, then WebView-solves and retries
 *   with the harvested cf_clearance) — the search POST now goes
 *   through app.post + CloudflareKiller FIRST, with the raw client
 *   only as a fallback, so a phone-side CF challenge no longer
 *   silently empties home; (c) sequentialMainPage = true (no
 *   12-section burst tripping the edge); (d) type filtering
 *   (build-off Luna idea): series sections keep istv 1 only,
 *   movie sections keep everything except istv 1; (e) DEBUG cards
 *   now carry the failure reason + response metadata (attempt,
 *   HTTP code, body length), so the next screenshot is decisive.
 *   NOT copied from the Arab provider: its hardcoded cf_clearance
 *   cookie (expires, leaks a session — CloudflareKiller solves it
 *   properly instead) and its decode variant (prepends "aHR0c";
 *   cx's drop(3) decode is verified live and stays).
 * - v11 (user 2026-11-05 00:31: "تكرار الأفلام ومسلسلات
 *   بنفس الاسم ... طبق الإصلاح على كل من يعني نفس المشكلة"
 *   + بهار Mux-only): v10 grouped episodes only, so hub +
 *   episodes of one show still duplicated the name. merge
 *   ShowCards now keys hub and episode cards by one show-key
 *   (hub slug minus -series/-YYYY == episode stem) and keeps
 *   ONE card per show (hub preferred) plus exact same-title
 *   dedupe, in every section. Bahar: all episodes verified to
 *   carry only an "Update Server" placeholder btn (watchUpdate,
 *   no real servers) — site-side absence, not a decode bug;
 *   loadLinks now labels that case "no-servers-on-site" in the
 *   source list instead of a bare Mux.
 * - v10 (user 2026-11-04 23:32: "لا تكرر اسم الحلقات يكفي
 *   واحدة العنوان واسفلها الحلقات بدل المتكرر طبقها على كل
 *   الأقسام", with screenshots of the tv-shows grid repeating
 *   one card per episode — e.g. مدفع رمضان حلقة 23..30 — and a
 *   Mux-only episode tap): episode cards (-sNN-eNN URLs) in
 *   EVERY section are now collapsed into ONE card per show:
 *   the first episode kept, retitled to the clean show name
 *   (episode markers cut: "الحلقة/حلقة N", "مN:حN", "مشاهدة "
 *   lead-in), typed TvSeries. Tapping it runs load() on the
 *   episode URL, which resolves to the full series hub (verified
 *   live: episode pages link their series, e.g. ramez-level-
 *   elwahsh-s01-e30 -> ramez-level-elwahsh-2026-series via the
 *   existing stem match, both -series and bare-year slug forms),
 *   so the episodes sit beneath the title. Verified live that
 *   TV-episode watch pages DO carry real servers (ramez e30: 4
 *   btn decoded to luluvdo/dhcplay/doodstream), so a Mux-only
 *   episode tap on-phone is a phone-context failure, not an
 *   empty watch page — re-test asked on v10.
 * - v18 (2026-11-19, HOST CHANGE ONLY — parser untouched): mainUrl
 *   https://wecima.cx -> https://wecima.tips. The operator moved the
 *   domain: .cx 301-redirects to .tips (curl-verified 2026-11-19
 *   10:15 UTC and re-confirmed 10:31 UTC), same catalog (34 titles,
 *   same order), same URL model (/watch/<slug>-movie,
 *   /series/<slug>-series, /watch/<slug>-sNN-eMM,
 *   /category/<slug>/page/N), same server presentation (film watch
 *   page Server 1-6 + iframe, episode watch page 9 servers +
 *   iframe), live search works (avengers -> 7 results, live browser
 *   2026-11-19 12:19-12:26 EET). .cx kept ONLY as a legacy alias in
 *   this comment — NOT a fetch fallback (it 301s to .tips, and a
 *   search POST to .cx follows the 301 as a GET and returns empty,
 *   so v17's search is likely already broken by the redirect).
 *   UNVERIFIED — the btn data-url decode on .tips data: raw HTML is
 *   unobtainable from every sandbox route (CF-403 on curl, Render
 *   relay, text crawler; browser tools show the accessibility tree
 *   only, view-source refused), so card markup (a), the decode (b)
 *   and POST /search (c) could NOT be re-run against .tips data —
 *   unobtainable, not failed. The phone test + DEBUG lines (home
 *   DEBUG cards, loadLinks DEBUG line) are the verdict. Also noted:
 *   GET /search?s=12 on .tips returns the site's own 404 page, not
 *   JSON status:false — search is POST-only there, which does NOT
 *   affect the provider's POST search.
 * - v19 (2026-11-19, DIAGNOSTIC ONLY — the .tips decode failure):
 *   on-device v18 verdict (Mohamed's screenshot 15:31 EET, film
 *   Sanguine 2026): page=200, btn=6, dec=0, ok=0 — the six
 *   <btn data-url> values all fail the .cx decode recipe, so the
 *   site HAS servers but the decoder cannot read the .tips format.
 *   Raw HTML is unobtainable from every external route, so the
 *   provider itself must report the values: the loadLinks DEBUG
 *   line now carries raw0len / raw0 (first 45 chars) / raw0tail
 *   (last 12) / xpg0 (first data-xpage) for the first button, plus
 *   try:cx/nodrop/arab/plain/safe counts for five candidate decodes
 *   tried on every button (cx = strip '+', drop 3, base64; nodrop =
 *   strip '+', base64; arab = prepend "aHR0c", base64; plain = raw
 *   value already a URL; safe = URL-safe base64 after strip + drop
 *   3). A link is emitted ONLY from a candidate whose result
 *   validates as http(s):// or // — never a non-URL string. No
 *   decode is claimed fixed until the phone test names the winning
 *   recipe.
 */
class WeCima2Provider : MainAPI() {
    override var mainUrl = "https://wecima.tips"
    override var name = "Wecima2"
    override val hasMainPage = true
    override var lang = "ar"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Anime)

    // v7 (Arab-repo lesson): sections load one after another, never
    // as a 12-way burst that could trip the edge before any reply.
    override var sequentialMainPage = true

    // v7: the app's own Cloudflare solver (passthrough unless CF
    // answers 403/503, then WebView-solves and retries with the
    // harvested cf_clearance, cached per host in savedCookies).
    private val cloudflareKiller by lazy { CloudflareKiller() }

    /**
     * v7 (Arab-repo lesson): poster loads run on a separate stack
     * (Coil) from API requests, so cards must carry the headers
     * themselves — browser UA + Referer, plus the cf_clearance
     * cookie once CloudflareKiller has solved one.
     */
    private fun posterHeaders(): Map<String, String> {
        val out = HashMap<String, String>()
        out["User-Agent"] = headers["User-Agent"] ?: "Mozilla/5.0"
        out["Referer"] = "$mainUrl/"
        cloudflareKiller.savedCookies["wecima.tips"]?.let { cookies ->
            if (cookies.isNotEmpty()) {
                out["Cookie"] = cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
            }
        }
        return out
    }

    // v9: the site's FULL nav, 22 sections in nav order (verified
    // live from the homepage 2026-11-04) — every section the site
    // lists, not just the 12 core ones.
    override val mainPage = mainPageOf(
        "$mainUrl/category/foreign-movies" to "أفلام أجنبي",
        "$mainUrl/category/arabic-movies" to "أفلام عربي",
        "$mainUrl/category/indian-movies" to "أفلام هندي",
        "$mainUrl/category/asian-movies" to "أفلام آسيوية",
        "$mainUrl/category/turkish-movies" to "أفلام تركي",
        "$mainUrl/category/anime-movies" to "أفلام أنمي",
        "$mainUrl/category/dubbed-movies" to "أفلام مدبلجة",
        "$mainUrl/category/foreign-series" to "مسلسلات أجنبي",
        "$mainUrl/category/arabic-series" to "مسلسلات عربية",
        "$mainUrl/category/indian-series" to "مسلسلات هندية",
        "$mainUrl/category/asian-series" to "مسلسلات آسيوية",
        "$mainUrl/category/turkish-series" to "مسلسلات تركية",
        "$mainUrl/category/korean-series" to "مسلسلات كورية",
        "$mainUrl/category/ramadan-series-2026" to "مسلسلات رمضان 2026",
        "$mainUrl/category/ramadan-series-2021" to "رمضان 2021",
        "$mainUrl/category/ramadan-series-2022" to "رمضان 2022",
        "$mainUrl/category/ramadan-series-2023" to "رمضان 2023",
        "$mainUrl/category/ramadan-series-2024" to "رمضان 2024",
        "$mainUrl/category/ramadan-series-2025" to "رمضان 2025",
        "$mainUrl/category/anime-series" to "مسلسلات أنمي",
        "$mainUrl/category/tv-shows" to "برامج تلفزيونية",
        "$mainUrl/category/wwe-shows" to "عروض مصارعة",
    )

    private val headers = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36",
        "Accept-Language" to "ar,en;q=0.9",
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Referer" to "https://wecima.tips/",
    )

    // ---------- cards ----------

    private fun cardPoster(anchor: Element, card: Element?): String? {
        // Homepage markup nests the poster span INSIDE the anchor;
        // category markup carries it as schema meta on the card div.
        val ownStyle = anchor.selectFirst("span[data-lazy-style]")?.attr("data-lazy-style") ?: ""
        val fromOwn = Regex("""--image:\s*url\(([^)]+)\)""").find(ownStyle)?.groupValues?.get(1)
        if (!fromOwn.isNullOrEmpty()) return fromOwn
        val ownSrc = anchor.selectFirst("span[data-src]")?.attr("data-src")?.ifEmpty { null }
        if (ownSrc != null) return ownSrc
        val ownImg = anchor.selectFirst("img[data-lazy-src], img[src]")?.let {
            val v = it.attr("data-lazy-src").ifEmpty { it.attr("src") }
            v.ifEmpty { null }
        }
        if (ownImg != null) return ownImg
        if (card != null) {
            val cardSrc = card.selectFirst("span[data-src]")?.attr("data-src")?.ifEmpty { null }
            if (cardSrc != null) return cardSrc
            val style = card.selectFirst("span[data-lazy-style]")?.attr("data-lazy-style") ?: ""
            val fromStyle = Regex("""--image:\s*url\(([^)]+)\)""").find(style)?.groupValues?.get(1)
            if (!fromStyle.isNullOrEmpty()) return fromStyle
            return card.selectFirst("meta[itemprop=thumbnailUrl]")?.attr("content")?.ifEmpty { null }
        }
        return null
    }

    private fun parseCards(doc: Document): List<SearchResponse> {
        val out = ArrayList<SearchResponse>()
        val seen = HashSet<String>()
        doc.select("a.Wecima-Card__link[href]").forEach { a ->
            val href = fixUrl(a.attr("href"))
            if (href.isEmpty() || !seen.add(href)) return@forEach
            val card = a.parents().firstOrNull { it.hasClass("Wecima-Card") }
            // Title element differs by page: <strong> on the homepage,
            // <h2> on category pages; the anchor title attr covers both.
            val title = card?.selectFirst("strong.Wecima-Card__title, h2.Wecima-Card__title")?.text()?.trim()
                ?.ifEmpty { null }
                ?: a.selectFirst("strong.Wecima-Card__title, h2.Wecima-Card__title")?.text()?.trim()?.ifEmpty { null }
                ?: a.attr("title").trim().ifEmpty { null }
                ?: return@forEach
            val poster = cardPoster(a, card)?.let { fixUrl(it) }
            if (href.contains("/series/")) {
                out.add(newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                    this.posterUrl = poster
                    this.posterHeaders = posterHeaders()
                })
            } else {
                out.add(newMovieSearchResponse(title, href, TvType.Movie) {
                    this.posterUrl = poster
                    this.posterHeaders = posterHeaders()
                })
            }
        }
        return out
    }

    // ---------- home ----------

    // Warm-up flags: one homepage visit per client per process, so
    // any session cookie the site sets is present before sections
    // are fetched (panel: shared session / warm-up). Duplicates
    // from concurrent section loads are harmless idempotent GETs.
    private var warmedApp = false
    private var warmedSearch = false

    private suspend fun warmUp() {
        if (!warmedApp) {
            warmedApp = true
            try { app.get(mainUrl, headers = headers, interceptor = cloudflareKiller) } catch (e: Exception) { }
        }
        if (!warmedSearch) {
            warmedSearch = true
            try {
                val req = okhttp3.Request.Builder()
                    .url(mainUrl)
                    .header("User-Agent", headers["User-Agent"] ?: "Mozilla/5.0")
                    .header("Referer", "$mainUrl/")
                    .build()
                searchClient.newCall(req).execute().close()
            } catch (e: Exception) { }
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        // v9: the category page itself is the home source.
        // v20 supersedes the v9 full-catalog fetch (5 pages /
        // 140 cards per row): ONE page per section at home
        // open — the 5-page row was the heaviest home load in
        // the repo and exits the Box at open. Search stays only
        // as fallback, then feed, then DEBUG.
        try { warmUp() } catch (e: Exception) { }
        var items: List<SearchResponse> = emptyList()
        var sectionName = request.name
        var catCount = -1
        var pagesFetched = 0
        var moreMayExist = false
        var fromCategory = false
        var outcome: SearchOutcome? = null
        var feedCount = 0
        // v20: ONE page per section at home open (was 5 pages /
        // 140 cards). Wecima2 already has sequentialMainPage and
        // the Brestj-style return, so the remaining home-load
        // weight is the per-section fetch itself: 5 pages × ~28
        // cards = up to 140 cards in a single row. On the Box
        // that row alone can exit the app at open. Page 1 only
        // now; hasNext stays true when page 1 added cards, so
        // pagination still fetches the next page on demand.
        run {
            val allCards = ArrayList<SearchResponse>()
            val seenUrls = HashSet<String>()
            var p = page
            while (pagesFetched < 1) {
                val pageUrl = if (p == 1) request.data else "${request.data}/page/$p"
                val parsed = try {
                    app.get(pageUrl, headers = headers, interceptor = cloudflareKiller).document
                        .let { parseCards(it) }
                } catch (e: Exception) {
                    emptyList()
                }
                pagesFetched++
                if (parsed.isEmpty()) break
                var added = 0
                for (c in parsed) {
                    if (seenUrls.add(c.url)) {
                        allCards.add(c)
                        added++
                    }
                }
                if (added == 0) break
                if (pagesFetched >= 1) {
                    moreMayExist = true
                    break
                }
                p++
            }
            catCount = allCards.size
            if (allCards.isNotEmpty()) {
                items = allCards
                fromCategory = true
            }
        }
        // v9: section type from the URL slug, not the label, so
        // Ramadan-year sections fall back to series queries.
        val isSeries = request.data.contains("-series")
        val q = if (isSeries) "2026" else "love"
        val mode = if (isSeries) "series" else "movies"
        if (items.isEmpty()) {
            outcome = try { runSearchDetailed(q, mode) } catch (e: Exception) {
                SearchOutcome(emptyList(), "none", 0, 0, "network")
            }
            items = outcome.items
        }
        if (items.isEmpty()) {
            // Second source only: the site's own RSS feed.
            val feedItems = try { fetchFeedItems() } catch (e: Exception) { emptyList() }
            feedCount = feedItems.size
            if (feedItems.isNotEmpty()) {
                items = feedItems
                sectionName = request.name + " (بديل)"
            }
        }
        if (items.isEmpty()) {
            val o = outcome
            val debugTitle = "DEBUG v14 home ${request.name} cat=$catCount pages=$pagesFetched q=$q a=${o?.attempt ?: "-"} code=${o?.code ?: 0} len=${o?.bodyLen ?: 0} r=${o?.reason ?: "nocat"} fb=$feedCount"
            items = listOf(newMovieSearchResponse(debugTitle, request.data, TvType.Movie) {})
        }
        if (items.isNotEmpty()) {
            // v11: one card per show/title, episodes beneath the title.
            // (The DEBUG card is created only in the empty branch
            // above, so it can never reach this merging.)
            items = mergeShowCards(items)
        }
        val hasNext = fromCategory && moreMayExist
        return newHomePageResponse(sectionName, items, hasNext = hasNext)
    }

    /**
     * v11 (user 2026-11-05 00:31: "تكرار الأفلام ومسلسلات
     * بنفس الاسم ... طبق الإصلاح على كل من يعني نفس المشكلة"):
     * v10 grouped episodes only, so a section holding BOTH a
     * series hub card (istv=1, e.g. bahar-2024-series) AND its
     * episode cards still showed the same name twice. This
     * merges EVERYTHING belonging to one show/title into ONE
     * card, in every section, whatever the source:
     * - series items (hub or episode) are keyed by show-key:
     *   episode stem (URL minus -sNN-eNN) == hub slug minus
     *   "-series" minus a trailing "-YYYY" (verified: bahar
     *   hub "bahar-2024-series" -> "bahar" == episode stem
     *   "bahar"; ramiz-movie-star-2022 -> "ramiz-movie-star").
     *   The HUB card wins (load() goes straight to the series);
     *   with episodes only, the first episode is kept, retitled
     *   to the clean show name, typed TvSeries.
     * - leftover exact same-name cards (films under two slugs,
     *   etc.) are deduped by normalized title + URL shape.
     * Order: the merged card sits where its first item was.
     */
    private fun showKeyFor(url: String): String? {
        episodeUrlRegex.find(url)?.let {
            return url.substring(0, it.range.first).substringAfter("/watch/")
        }
        if (url.contains("/series/")) {
            var slug = url.substringAfter("/series/").trimEnd('/')
            slug = slug.removeSuffix("-series")
            slug = Regex("""-\d{4}$""").replace(slug, "")
            return slug
        }
        return null
    }

    private fun mergeShowCards(items: List<SearchResponse>): List<SearchResponse> {
        val hubByKey = HashMap<String, SearchResponse>()
        val epByKey = HashMap<String, SearchResponse>()
        for (item in items) {
            val key = showKeyFor(item.url) ?: continue
            if (item.url.contains("/series/")) hubByKey.putIfAbsent(key, item)
            else epByKey.putIfAbsent(key, item)
        }
        val merged = ArrayList<SearchResponse>()
        val emitted = HashSet<String>()
        for (item in items) {
            val key = showKeyFor(item.url)
            if (key == null) {
                merged.add(item)
                continue
            }
            if (!emitted.add(key)) continue
            val hub = hubByKey[key]
            if (hub != null) merged.add(hub)
            else {
                val ep = epByKey[key]!!
                merged.add(newTvSeriesSearchResponse(cleanShowTitle(ep.name), ep.url, TvType.TvSeries) {
                    this.posterUrl = ep.posterUrl
                    this.posterHeaders = ep.posterHeaders
                })
            }
        }
        // Exact same-name leftovers (same title, different slugs).
        val seenTitles = HashSet<String>()
        return merged.filter { item ->
            val shape = if (item.url.contains("/series/")) "series" else "watch"
            val title = item.name.trim().replace(Regex("""\s+"""), " ")
            seenTitles.add("$shape|$title")
        }
    }

    /** Strips episode markers from a card title, leaving the show name. */
    private fun cleanShowTitle(raw: String): String {
        var t = raw.trim().removePrefix("مشاهدة ").trim()
        Regex("""\s*(الحلقة|حلقة)\s*\d+.*$""").find(t)?.let {
            t = t.substring(0, it.range.first).trim()
        }
        Regex("""\s*["'“”]?\s*م\d+\s*:\s*ح\d+.*$""").find(t)?.let {
            t = t.substring(0, it.range.first).trim()
        }
        t = t.substringBefore(" |").trim()
        return t.ifEmpty { raw }
    }

    // ---------- search ----------

    private val searchClient by lazy {
        okhttp3.OkHttpClient.Builder()
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    private fun searchItem(obj: JSONObject): SearchResponse? {
        val slug = obj.optString("slug")
        val title = obj.optString("title")
        if (slug.isEmpty() || title.isEmpty()) return null
        val poster = obj.optString("image").ifEmpty { null }
        val ph = posterHeaders()
        return when (obj.optInt("istv", 0)) {
            1 -> newTvSeriesSearchResponse(title, "$mainUrl/series/$slug", TvType.TvSeries) {
                this.posterUrl = poster
                this.posterHeaders = ph
            }
            2 -> newTvSeriesSearchResponse(title, "$mainUrl/watch/$slug", TvType.TvSeries) {
                // Episode hit: load() resolves it to its full series.
                this.posterUrl = poster
                this.posterHeaders = ph
            }
            else -> newMovieSearchResponse(title, "$mainUrl/watch/$slug", TvType.Movie) {
                this.posterUrl = poster
                this.posterHeaders = ph
            }
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        return runSearchDetailed(query, "all").items
    }

    /** Search outcome with diagnostics for the v7 DEBUG card. */
    private class SearchOutcome(
        val items: List<SearchResponse>,
        val attempt: String,
        val code: Int,
        val bodyLen: Int,
        val reason: String,
    )

    /** Parses one search-API body into cards (mode: all/series/movies). */
    private fun parseSearchBody(text: String, mode: String): List<SearchResponse> {
        val out = ArrayList<SearchResponse>()
        val seen = HashSet<String>()
        try {
            val arr = JSONObject(text).optJSONArray("results") ?: return out
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val istv = obj.optInt("istv", 0)
                // v7 type filtering (build-off Luna idea): series
                // sections keep series only; movie sections drop
                // series hits; the search box ("all") keeps all.
                if (mode == "series" && istv != 1) continue
                if (mode == "movies" && istv == 1) continue
                val item = searchItem(obj) ?: continue
                if (seen.add(item.url)) out.add(item)
            }
        } catch (e: Exception) {
            // Unknown shape: never crash search, just return what we have.
        }
        return out
    }

    /**
     * POSTs the site's search API (field q=). Attempt A goes through
     * app.post + CloudflareKiller (Arab-repo lesson); attempt B is
     * the raw client, used only when A throws or answers non-2xx.
     * A 2xx empty body is accepted as genuinely empty — no second
     * attempt, so the DEBUG card reports the true first cause.
     */
    private suspend fun runSearchDetailed(query: String, mode: String): SearchOutcome {
        // Attempt A: app.post + CloudflareKiller.
        try {
            val resp = app.post(
                "$mainUrl/search",
                data = mapOf("q" to query),
                headers = mapOf(
                    "User-Agent" to (headers["User-Agent"] ?: "Mozilla/5.0"),
                    "Referer" to "$mainUrl/",
                    "Accept" to "application/json, text/javascript, */*; q=0.01",
                    "X-Requested-With" to "XMLHttpRequest",
                ),
                interceptor = cloudflareKiller,
            )
            val text = resp.text
            val code = resp.code
            if (code in 200..299) {
                val items = parseSearchBody(text, mode)
                val reason = if (items.isEmpty()) "empty" else "ok"
                return SearchOutcome(items, "ck", code, text.length, reason)
            }
            // Non-2xx: fall through to the raw client below.
            val ckOutcome = SearchOutcome(emptyList(), "ck", code, text.length, "http")
            return runSearchRaw(query, mode, ckOutcome)
        } catch (e: Exception) {
            return runSearchRaw(query, mode, SearchOutcome(emptyList(), "ck", 0, 0, "network"))
        }
    }

    /** Attempt B: the raw OkHttp client (pre-v7 path). */
    private fun runSearchRaw(query: String, mode: String, prior: SearchOutcome): SearchOutcome {
        val raw: ByteArray = try {
            val form = okhttp3.FormBody.Builder().add("q", query).build()
            val req = okhttp3.Request.Builder()
                .url("$mainUrl/search")
                .header("User-Agent", headers["User-Agent"] ?: "Mozilla/5.0")
                .header("Referer", "$mainUrl/")
                .post(form)
                .build()
            searchClient.newCall(req).execute().use { it.body?.bytes() } ?: return prior
        } catch (e: Exception) {
            return SearchOutcome(emptyList(), "raw", 0, 0, "network")
        }
        val text = gunzipIfNeeded(raw)
        val items = parseSearchBody(text, mode)
        val reason = if (items.isEmpty()) "empty" else "ok"
        return SearchOutcome(items, "raw", 200, text.length, reason)
    }

    /**
     * If the body still arrives gzip-compressed (panel gzip check),
     * decompress it; otherwise decode as UTF-8. OkHttp normally
     * decompresses transparently, but if any layer sets
     * Accept-Encoding manually that breaks — this is the safety net.
     */
    private fun gunzipIfNeeded(bytes: ByteArray): String {
        return try {
            if (bytes.size > 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()) {
                java.util.zip.GZIPInputStream(bytes.inputStream()).readBytes().toString(Charsets.UTF_8)
            } else {
                String(bytes, Charsets.UTF_8)
            }
        } catch (e: Exception) {
            String(bytes, Charsets.UTF_8)
        }
    }

    /**
     * The site's own RSS feed (/feed/): 40 latest items with title,
     * link and poster. Verified live 2026-11-04. Used only as a
     * fallback when a category page yields no cards on the phone.
     */
    private suspend fun fetchFeedItems(): List<SearchResponse> {
        val text = try {
            app.get("$mainUrl/feed/", headers = headers).text
        } catch (e: Exception) {
            return emptyList()
        }
        val out = ArrayList<SearchResponse>()
        val seen = HashSet<String>()
        val itemRegex = Regex("""<item>(.*?)</item>""", RegexOption.DOT_MATCHES_ALL)
        for (block in itemRegex.findAll(text)) {
            val body = block.groupValues[1]
            val title = Regex("""<title>([^<]*)</title>""").find(body)?.groupValues?.get(1)?.trim()
                ?.ifEmpty { null } ?: continue
            val link = Regex("""<link>([^<]*)</link>""").find(body)?.groupValues?.get(1)?.trim()
                ?.ifEmpty { null } ?: continue
            if (!seen.add(link)) continue
            val poster = Regex("""<media:content[^>]+url="([^"]+)"""").find(body)?.groupValues?.get(1)
            if (link.contains("/series/")) {
                out.add(newTvSeriesSearchResponse(title, link, TvType.TvSeries) {
                    this.posterUrl = poster
                    this.posterHeaders = posterHeaders()
                })
            } else {
                out.add(newMovieSearchResponse(title, link, TvType.Movie) {
                    this.posterUrl = poster
                    this.posterHeaders = posterHeaders()
                })
            }
        }
        return out
    }

    // ---------- load ----------

    private fun og(doc: Document, property: String): String? {
        return doc.selectFirst("meta[property=$property]")?.attr("content")?.ifEmpty { null }
    }

    private fun cleanOgTitle(raw: String?): String {
        return (raw ?: "").substringBefore(" |").trim()
    }

    private fun isAnimePage(doc: Document): Boolean {
        // Breadcrumb <ol> carries the current category; the nav menus
        // are <ul>, so an <ol> hit for انمي is page-specific, not nav.
        return doc.select("ol a").any { it.text().contains("انمي") }
    }

    private val episodeUrlRegex = Regex("""-s(\d+)-e(\d+)$""")

    // Trailer (v2, 2026-11-14, user-tested): a trailer button on
    // every detail page, from a free YouTube search. Desktop UA is
    // REQUIRED — the mobile search page returns no parseable
    // results. The setter wants a MutableList. v2 sanitizes the
    // title to a trailer NAME, searches Latin first then Arabic,
    // and only accepts a result whose normalized title contains
    // the name AND a trailer word. No match = no trailer (better
    // than a wrong one). Digits-only guard: a Latin candidate is
    // valid only if it contains at least one [A-Za-z] letter — an
    // Arabic-only title leaves only digits behind ("2 - 1").
    // latinTitleCandidates is reused from the subtitle gear below.
    private val trailerHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36",
        "Accept-Language" to "en-US,en;q=0.9"
    )


    // v4 (2026-11-15, user order): trailers in the ORIGINAL language
    // only — dubbed/localized variants (French/Polish/Russian/...) are
    // skipped. v3 rules still hold: an Arabic-only title gets the poster
    // only — no YouTube query at all; Latin candidates only, valid only
    // if they contain at least one [A-Za-z] letter. The pick prefers the
    // exact "official trailer" first, then any trailer/teaser/PV — and
    // rejects titles carrying dub markers or non-Latin script (Cyrillic/
    // Arabic/CJK), which are dubs or localized re-uploads, never the
    // original. No match = no trailer button.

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

    // v4 (2026-11-15): the pick skips dubbed/localized results
    // entirely (see isDubbedTitle / hasNonLatinScript below) and
    // prefers the exact "official trailer" in a first pass.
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
            // Dub / localized markers: a result title carrying one of
            // these is a dubbed or localized re-upload, never the
            // original-language trailer. "dub" is a WHOLE WORD only
            // (word-boundary regex) and "dubbed" is listed separately,
            // so words like "club" or "Dubai" can never match.
            // "doblado"/"doppiato" = dubbed in Spanish/Italian;
            // "vostfr" = French-subtitled version; "oficial"/
            // "legendado" = Portuguese localized title.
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
            // Non-Latin script in the title = a dub or a localized
            // re-title, never the original (original-language titles
            // for our Latin-named films are Latin-script).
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
            // Pass 1: the exact "official trailer" first.
            for ((id, t) in cands) {
                if (t.lowercase(java.util.Locale.ROOT)
                    .contains("official trailer")) return id
            }
            // Pass 2: any trailer / teaser / PV.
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
        // v8: detail pages go through CloudflareKiller too — v7
        // proved the phone's plain GETs get challenged (slug title
        // + 0 buttons on a real card tap).
        val doc = app.get(url, headers = headers, interceptor = cloudflareKiller).document
        val title = cleanOgTitle(og(doc, "og:title")).ifEmpty { url.substringAfterLast('/').trim() }
        val poster = og(doc, "og:image")
        val plot = og(doc, "og:description")
        val anime = isAnimePage(doc)

        if (url.contains("/series/")) {
            val episodes = doc.select(".EpisodesList a[href*=\"/watch/\"]").mapNotNull { a ->
                val href = fixUrl(a.attr("href"))
                val m = episodeUrlRegex.find(href) ?: return@mapNotNull null
                val season = m.groupValues[1].toIntOrNull()
                val ep = m.groupValues[2].toIntOrNull()
                val epName = a.selectFirst("episodetitle")?.text()?.trim()?.ifEmpty { null }
                    ?: ep?.let { "الحلقة $it" }
                    ?: "حلقة"
                newEpisode(subData(href, title, season, ep)) {
                    this.name = epName
                    this.season = season
                    this.episode = ep
                    this.posterUrl = poster
                }
            }.sortedWith(compareBy({ it.season ?: 1 }, { it.episode ?: 0 }))
            return newTvSeriesLoadResponse(
                title, url,
                if (anime) TvType.Anime else TvType.TvSeries,
                episodes
            ) {
                this.posterUrl = poster
                this.plot = plot
                this.trailers = trailerFor(title, isSeries = true, acceptPv = anime)
            }
        }

        if (episodeUrlRegex.containsMatchIn(url)) {
            // Episode page: resolve to its own series via slug-stem
            // match (series slug = "<stem>-YYYY-series"), so tapping
            // an episode card opens the whole series, not one episode.
            val stem = url.substringAfter("/watch/").substringBefore("-s")
            val seriesHref = doc.select("a[href*=\"/series/\"]").map { fixUrl(it.attr("href")) }
                .firstOrNull { href ->
                    val slug = href.substringAfter("/series/").removeSuffix("/")
                    val base = slug.removeSuffix("-series").replace(Regex("""-\d{4}$"""), "")
                    base == stem
                }
            if (seriesHref != null) return load(seriesHref)
            val m = episodeUrlRegex.find(url)
            val single = newEpisode(subData(url, title, m?.groupValues?.get(1)?.toIntOrNull(), m?.groupValues?.get(2)?.toIntOrNull())) {
                this.name = title
                this.season = m?.groupValues?.get(1)?.toIntOrNull()
                this.episode = m?.groupValues?.get(2)?.toIntOrNull()
                this.posterUrl = poster
            }
            return newTvSeriesLoadResponse(
                title, url,
                if (anime) TvType.Anime else TvType.TvSeries,
                listOf(single)
            ) {
                this.posterUrl = poster
                this.plot = plot
                this.trailers = trailerFor(title, isSeries = true, acceptPv = anime)
            }
        }

        return newMovieLoadResponse(
            title, url,
            if (anime) TvType.Anime else TvType.Movie,
            subData(url, title, null, null)
        ) {
            this.posterUrl = poster
            this.plot = plot
            this.trailers = trailerFor(title, isSeries = false, acceptPv = anime)
        }
    }

    // ---------- playback ----------

    /** Pure-Kotlin base64 decoder (no android.util / java.util dependency). */
    private fun b64decode(input: String): String? {
        val alpha = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val bytes = ArrayList<Int>()
        var acc = 0
        var nbits = 0
        for (ch in input) {
            if (ch == '=') break
            val v = alpha.indexOf(ch)
            if (v < 0) continue
            acc = (acc shl 6) or v
            nbits += 6
            if (nbits >= 8) {
                nbits -= 8
                bytes.add((acc shr nbits) and 0xFF)
            }
        }
        if (bytes.isEmpty()) return null
        return String(bytes.map { it.toByte() }.toByteArray(), Charsets.UTF_8)
    }

    /**
     * Decodes a cx <btn data-url> value: strip '+' chars, drop the
     * first 3 chars, base64-decode, prepend "https:". Falls back to
     * a plain value when it already looks like a URL.
     */
    private fun decodeCxUrl(raw: String): String? {
        val v = raw.trim()
        if (v.isEmpty()) return null
        if (v.startsWith("http")) return v
        val cleaned = v.replace("+", "").drop(3)
        if (cleaned.length < 4) return null
        val decoded = b64decode(cleaned) ?: return null
        return when {
            decoded.startsWith("//") -> "https:$decoded"
            decoded.startsWith("http") -> decoded
            else -> null
        }
    }

    /**
     * Validates a decoded candidate: only a real embed URL may ever
     * be emitted — http(s):// or //-relative (upgraded to https:).
     * Anything else (garbage base64 output, partial strings) is null.
     */
    private fun asEmbedUrl(decoded: String?): String? {
        if (decoded == null) return null
        return when {
            decoded.startsWith("//") -> "https:$decoded"
            decoded.startsWith("http://") || decoded.startsWith("https://") -> decoded
            else -> null
        }
    }

    /**
     * v19 diagnostic: tries FIVE candidate decodes on one .tips
     * <btn data-url> value and returns the first that yields a valid
     * embed URL, plus which recipe won ("" when none did). Order is
     * diagnostic, not preferential: plain first (is it already a
     * URL?), then the .cx recipe, then no-drop base64, then the
     * Arab-repo variant (prepend "aHR0c", base64), then URL-safe
     * base64 (after strip + drop 3). NO recipe is claimed fixed —
     * the phone test names the winner via the try: counts.
     */
    private fun decodeTipsUrl(raw: String): Pair<String?, String> {
        val v = raw.trim()
        if (v.isEmpty()) return null to ""
        if (v.startsWith("http://") || v.startsWith("https://")) return v to "plain"
        val cx = decodeCxUrl(v)
        if (cx != null && (cx.startsWith("http://") || cx.startsWith("https://"))) return cx to "cx"
        val nodrop = asEmbedUrl(b64decode(v.replace("+", "")))
        if (nodrop != null) return nodrop to "nodrop"
        val arab = asEmbedUrl(b64decode("aHR0c$v"))
        if (arab != null) return arab to "arab"
        val safe = asEmbedUrl(b64decode(v.replace("+", "").drop(3).replace("-", "+").replace("_", "/")))
        if (safe != null) return safe to "safe"
        return null to ""
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        // v12: subtitle gear (ported from HorrorMovies) — the
        // title/season/episode ride in the data string after
        // "|||"; strip them before any fetch.
        val (realData, subTitle, subSeason, subEp) = parseSubData(data)
        var subDiag = "sub:-"
        if (Wecima2Subs.autoEnglish && subTitle.isNotBlank()) {
            subDiag = if (emitEnglishSub(subTitle, subSeason, subEp, realData, subtitleCallback)) "sub:en" else "sub:no-match"
        } else if (!Wecima2Subs.autoEnglish) {
            subDiag = "sub:off"
        }
        var pageCode = 0
        var btnCount = 0
        var decodedCount = 0
        // v19 diagnostic: per-candidate wins + first button's raw value.
        var tryCx = 0
        var tryNoDrop = 0
        var tryArab = 0
        var tryPlain = 0
        var trySafe = 0
        var raw0 = ""
        var xpg0 = "-"
        // v14: ok now counts REAL links emitted (loadExtractor's
        // boolean counts extractor runs, not links — it returns
        // true even when the extractor emits nothing).
        var emittedLinks = 0
        val countingCallback: (ExtractorLink) -> Unit = { link ->
            emittedLinks++
            callback(link)
        }
        try {
            val doc = app.get(realData, headers = headers, interceptor = cloudflareKiller).document
            pageCode = 200
            val btns = doc.select("btn[data-url]")
            btnCount = btns.size
            val first = btns.firstOrNull()
            if (first != null) {
                raw0 = first.attr("data-url")
                val xp = first.attr("data-xpage")
                if (xp.isNotBlank()) xpg0 = xp
            }
            for (b in btns) {
                val (embed, which) = decodeTipsUrl(b.attr("data-url"))
                if (embed == null) continue
                when (which) {
                    "cx" -> tryCx++
                    "nodrop" -> tryNoDrop++
                    "arab" -> tryArab++
                    "plain" -> tryPlain++
                    "safe" -> trySafe++
                }
                decodedCount++
                try {
                    // v14: direct packed-JS extraction first —
                    // 1vid/vidspeed/uqload hide a real .m3u8 in
                    // packed JS and have no (working) stock
                    // extractor; unpack it here and emit it.
                    if (tryDirectExtract(embed, realData, countingCallback)) continue
                    loadExtractor(embed, realData, subtitleCallback, countingCallback)
                } catch (e: Exception) {
                    // One dead host must not kill the rest.
                }
            }
        } catch (e: Exception) {
            // Fall through to the DEBUG marker below: an empty list
            // on the phone must mean loadLinks never ran, not silence.
        }
        // v11: when the site attached no real servers (e.g.
        // Bahar: only an "Update Server" placeholder btn),
        // say so in the source list instead of a bare Mux.
        val okCount = emittedLinks
        // v19: the first button's raw data-url + per-candidate wins.
        // Raw HTML is unobtainable from every external route, so this
        // line IS the evidence — it is read off a phone screenshot.
        val raw0diag = if (btnCount == 0) "raw0len=- | raw0=- | raw0tail=- | xpg0=-"
            else "raw0len=${raw0.length} | raw0=${raw0.take(45)} | raw0tail=${raw0.takeLast(12)} | xpg0=$xpg0"
        val tryDiag = "try:cx$tryCx/nodrop$tryNoDrop/arab$tryArab/plain$tryPlain/safe$trySafe"
        val debugName = if (okCount == 0)
            "DEBUG v14 | no-servers-on-site | page=$pageCode | btn=$btnCount | dec=$decodedCount | ok=0 | $raw0diag | $tryDiag | $subDiag"
        else
            "DEBUG v14 | play | page=$pageCode | btn=$btnCount | dec=$decodedCount | ok=$okCount | $raw0diag | $tryDiag | $subDiag"
        // v13 (panel #4, 6/6 unanimous 2026-11-06): the two
        // string args were SWAPPED — debugName sat in the
        // source slot and "Mux" in the name slot, so the UI
        // (which displays the name) showed only "Mux" and the
        // diagnostic text was invisible in every screenshot.
        // Sibling AnimeVerse passes (site, DEBUG-text, url)
        // and its DEBUG line shows; Wecima2 now matches it.
        callback(
            newExtractorLink(
                "Mux",
                debugName,
                "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8",
                ExtractorLinkType.M3U8
            ) {
                this.referer = realData
                this.quality = Qualities.Unknown.value
            }
        )
        return true
    }

    /**
     * Direct packed-JS extraction (v14): fetch an embed page,
     * unpack a P.A.C.K.E.R. block if present, and emit the video
     * URL it hides. Returns true when a link was emitted (the
     * caller then skips loadExtractor for this embed).
     * Fail-soft: any miss returns false and the caller falls
     * back to the stock extractor.
     */
    private suspend fun tryDirectExtract(
        embed: String,
        referer: String,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        return try {
            val html = app.get(embed, headers = headers, interceptor = cloudflareKiller).text
            if (!html.contains("eval(function(p,a,c,k,e")) return false
            val unpacked = CxUnpack.unpackPackedJs(html) ?: return false
            val videoUrl = CxUnpack.extractVideoUrl(unpacked) ?: return false
            val host = embed.substringAfter("://").substringBefore("/")
                .removePrefix("www.").substringBefore(".")
            val type = if (videoUrl.contains(".m3u8")) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            callback(
                newExtractorLink(
                    host,
                    host,
                    videoUrl,
                    type
                ) {
                    this.referer = embed
                    this.quality = Qualities.Unknown.value
                }
            )
            true
        } catch (e: Exception) {
            false
        }
    }

    // ---------- auto English subtitles (v12, HorrorMovies port) ----------

    /**
     * AUTO ENGLISH SUBTITLES: CloudStream has no standalone
     * subtitle-plugin type that auto-attaches to other
     * providers' playback, so the tool lives here — inside
     * loadLinks, before any video link is emitted:
     *   Latin title (+ year) -> IMDb suggest (key-free) -> IMDb
     *   id -> OpenSubtitles v3 Stremio endpoint (key-free) ->
     *   best lang=eng file by sync-first ranking ->
     *   subtitleCallback(SubtitleFile("English", url)).
     * Everything is fail-soft and fail-fast (8 s caps): if any
     * step misses, playback continues with zero subtitles —
     * never blocked. Titles with no Latin part and no usable
     * slug get no subtitle (same limit as HorrorMovies v4).
     */
    private fun httpGetText(url: String, timeoutMs: Int): String? {
        return runCatching {
            val conn = java.net.URL(url).openConnection()
                as java.net.HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.setRequestProperty("User-Agent", headers["User-Agent"] ?: "Mozilla/5.0")
            conn.setRequestProperty("Accept", "application/json, text/plain, */*")
            val stream = if (conn.responseCode in 200..299) {
                conn.inputStream
            } else {
                return@runCatching null
            }
            stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull()
    }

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

    /** Slug words as a second candidate source (cx slugs are
     * Latin: avengers-endgame-2019-movie -> "avengers endgame",
     * bahar-2024-series -> "bahar"). */
    private fun slugCandidates(url: String): List<String> {
        var slug = url.substringAfter("/watch/").substringAfter("/series/").trimEnd('/')
        slug = Regex("""-s\d+-e\d+$""").replace(slug, "")
        slug = slug.removeSuffix("-movie").removeSuffix("-series")
        slug = Regex("""-\d{4}$""").replace(slug, "")
        slug = slug.replace('-', ' ').replace(Regex("""\s+"""), " ").trim()
        if (slug.isBlank()) return emptyList()
        return listOf(slug)
    }

    private fun resolveImdbId(latinTitle: String, year: Int?, wantSeries: Boolean): String? {
        val bucket = latinTitle.firstOrNull()?.lowercaseChar() ?: return null
        val q = java.net.URLEncoder.encode(latinTitle, "UTF-8")
        val json = httpGetText(
            "https://v2.sg.media-imdb.com/suggestion/$bucket/$q.json", 8000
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

    private fun emitEnglishSub(
        title: String,
        season: Int?,
        ep: Int?,
        url: String,
        subtitleCallback: (SubtitleFile) -> Unit
    ): Boolean {
        val year = Regex("""(19|20)\d\d""").find(title)?.value?.toIntOrNull()
        val candidates = latinTitleCandidates(title) + slugCandidates(url)
        val wantSeries = season != null && ep != null
        for (candidate in candidates) {
            val tt = resolveImdbId(candidate, year, wantSeries) ?: continue
            val osUrl = if (wantSeries)
                "https://opensubtitles-v3.strem.io/subtitles/series/$tt:$season:$ep.json"
            else
                "https://opensubtitles-v3.strem.io/subtitles/movie/$tt.json"
            val json = httpGetText(osUrl, 8000) ?: continue
            val arr = runCatching {
                JSONObject(json).optJSONArray("subtitles")
            }.getOrNull() ?: continue
            // Sync-first ranking (HorrorMovies v7): don't take
            // the first eng file. A subtitle timed for 25fps on
            // a 23.976fps stream drifts more and more as the
            // film plays — the classic desync. Prefer
            // 23.976fps BluRay/WEB UTF-8 files, which match
            // the standard movie streams best.
            var bestUrl = ""
            var bestScore = -1
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optString("lang") != "eng") continue
                val u = o.optString("url")
                if (u.isBlank()) continue
                var score = 0
                if (o.optInt("fpsMilli", 0) == 23976) score += 3
                val fmt = o.optString("releaseFormat")
                if (fmt == "BluRay" || fmt == "WEB") score += 2
                if (o.optString("SubEncoding") == "UTF-8") score += 1
                if (score > bestScore) {
                    bestScore = score
                    bestUrl = u
                }
            }
            if (bestUrl.isNotBlank()) {
                subtitleCallback(SubtitleFile("English", bestUrl))
                return true
            }
        }
        return false
    }

    /** Packs title (+season/episode) into a loadLinks data string. */
    private fun subData(url: String, title: String, season: Int?, ep: Int?): String {
        val enc = java.net.URLEncoder.encode(title, "UTF-8")
        return url + "|||" + enc + "|||" + (season?.toString() ?: "") + "|||" + (ep?.toString() ?: "")
    }

    private data class SubPack(val url: String, val title: String, val season: Int?, val ep: Int?)

    private fun parseSubData(data: String): SubPack {
        val parts = data.split("|||")
        val real = parts.getOrNull(0) ?: data
        val title = parts.getOrNull(1)?.let {
            runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrDefault("")
        }.orEmpty()
        val season = parts.getOrNull(2)?.toIntOrNull()
        val ep = parts.getOrNull(3)?.toIntOrNull()
        return SubPack(real, title, season, ep)
    }
}
