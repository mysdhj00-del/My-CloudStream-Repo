package com.faselhdx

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
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TrailerData
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.fixUrl
import com.lagradost.cloudstream3.fixUrlNull
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.network.CloudflareKiller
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
 * FaselHdx v7 — INSTALL FIX, second attempt (2026-12-07).
 * The v6 hypothesis was WRONG, stated plainly: v6 removed
 * WebViewResolver / M3u8Helper / requestCreator / getCookieHeaders
 * because no working addon referenced them — but all four EXIST
 * in the host (verified against the real CloudStream 4.9.1 dex),
 * so removing them changed nothing and v6 showed the SAME
 * warning triangle. Decisive new evidence (his screenshot,
 * 2026-12-07 00:58): the host is CloudStream on his phone, and
 * the dialog is ErrorLoadingException "Unable to load plugin
 * FaselHdx" from AndroidRepositoryManager.kt:235 — that file
 * exists only from CloudStream 4.9.0, and line 235 is the
 * `throw` right after `PluginManager.loadPlugin(...)` returns
 * false (read from the real source, master + v4.9.0 + v4.9.1,
 * byte-identical). loadPlugin returns false when the manifest
 * is missing/unparseable, the plugin class fails to load or
 * instantiate, or load() throws — and the real cause is
 * swallowed (only logged, never shown). A full dex audit of
 * v6 against the real CloudStream 4.9.1 dex finds ZERO missing
 * references, so no single missing API explains it. v7
 * therefore shrinks the load chain to EXACTLY the APIs the
 * addons that load on his device reference (HorrorMovies v54,
 * MovieBoxIN v17, EgyDead v30, Brestj, CinaMana, FasselHD,
 * Goojara — each verified by reading its shipped dex, not by
 * assumption) and makes load() throw-proof:
 *  - setPosterHeaders (x3) REMOVED — posters load without
 *    custom headers (no working addon sets them); the
 *    posterCookieHeaders helper is deleted too. NOTE: the v6
 *    comment claimed setPosterHeaders was removed — it was
 *    NOT (three calls survived in v6); v7 really removes them.
 *  - SearchQuality + MovieSearchResponse.setQuality REMOVED —
 *    no card quality badge (no working addon sets one); the
 *    searchQualityFromString helper and the import are gone.
 *  - Episode.getData() REMOVED from the episode dedup — dedup
 *    is now Pair(season, episode) (getSeason/getEpisode are
 *    referenced by five working addons).
 *  - JSONObject.optString(String, String) -> optString(String)
 *    (the single-arg form every working addon uses).
 *  - jsoup Elements.* convenience calls (attr/first/isEmpty/
 *    text on a select() result) -> Element-level access
 *    (firstOrNull()?.attr/text, map-join for the synopsis,
 *    firstOrNull() == null for the empty check) — the form the
 *    working addons use.
 *  - Plugin.load() wraps provider construction + registration
 *    in runCatching (logged via android.util.Log) so a failure
 *    there can no longer kill the whole plugin load.
 *  - NOT reintroduced: WebViewResolver / M3u8Helper /
 *    requestCreator / getCookieHeaders.
 * Kept: .biz base URL + .downloadLinks POST fast path +
 * Brestj merges + recoverable killer + session persistence +
 * TV/phone split + Trailer v4 + the merged DEBUG line.
 * If v7 still shows the triangle, the next step is his
 * CloudStream version (update to 4.8.0+ / 4.9.1) or the full
 * "caused by" chain from the error dialog (logcat only).
 *
 * FaselHdx v6 — INSTALL FIX (2026-12-07), hypothesis now known
 * WRONG (see v7 note above). v5 would not install in Yumeiro: a
 * warning triangle at install, i.e. the dex failed to
 * load/verify. Cause, proven by dex comparison: v5 was the FIRST
 * addon in this repo to reference WebViewResolver, M3u8Helper,
 * CloudflareKiller.getCookieHeaders and nicehttp requestCreator —
 * NONE of them is referenced by ANY addon that installs and works
 * in this host (HorrorMovies, MovieBoxIN, EgyDead, Brestj,
 * CinaMana, FasselHD, and the shipped Abu-Repo FaselHD v12
 * itself). The v5 study had copied the Abu-Repo MAIN-BRANCH
 * source, but the SHIPPED working artifact (v12, 12,878 B) is
 * built from OLDER source (mainUrl faselhd.cloud, iframe +
 * loadExtractor only) and contains none of those classes. v6
 * removes every unproven reference: no WebViewResolver /
 * M3u8Helper / requestCreator / getCookieHeaders / setDuration.
 * The iframe path now fetches the iframe page
 * and emits direct .m3u8/.mp4 links as plain ExtractorLinks,
 * plus loadExtractor on the iframe URL (the shipped working
 * addon's path). Poster headers are built by hand from the saved
 * clearance (a plain Cookie header) instead of getCookieHeaders.
 * Duration is dropped (optional metadata). Also fixed in v6:
 * stage-3 loadExtractor passed a lambda that DISCARDED the
 * emitted link (found=true only) — it now forwards each link to
 * the real callback, as Brestj does.
 *
 * FaselHdx v5 — REBUILT on the WORKING Fassel addon.
 *
 * Studied repo (2026-12-06): alyabroudy1/Abu-Repo, provider FaselHD
 * v12, status 1 (Working), plugins.json lists it current
 * (12,878 B .cs3 on the builds branch), recent fixes 2026-01-05/06:
 * "Update domain to faselhds.biz", "Implement WebViewResolver and
 * CloudflareKiller", "Improve link extraction reliability",
 * "refactor FaselHD loadLinks to parallel". Full source read at
 * ~/workspace/faselhdx/evidence/v5/study/AbuRepo_FaselHD.kt
 * (252 lines) and corroborated by De3vil/Faselhd (Playwright
 * scraper: the player is an iframe whose content holds the links).
 *
 * What was learned — the data-access approach v1-v4 never had:
 *  - Base URL is NOT faselhd.cc. The working addon uses
 *    mainUrl = https://www.faselhds.biz with alternativeUrl =
 *    https://faselhd.club (the .club domain redirects to
 *    faselhd.cc). Same FaselHD catalog (Omega 2026 is film
 *    #315736 on .cc and appears on .biz listings), different
 *    theme from faselhd.cc — and the .biz theme is the one with
 *    a working provider. v5 targets .biz, with .club as fallback.
 *  - Cloudflare: plain app.get FIRST; only when the page title
 *    is exactly "Just a moment..." does it retry the SAME path on
 *    the alternative domain with the CloudflareKiller interceptor
 *    (timeout 120). No custom HTTP client, no solve on every
 *    request — the app's own client shares the solved cookies,
 *    so later plain calls work. Poster requests carry the
 *    killer's cookies as posterHeaders.
 *  - Home sections are the .biz paths (all-movies, movies_top_views,
 *    dubbed-movies, movies_top_imdb, series, recent_series, anime),
 *    each ".../page/" + page. Cards: div#postList column divs;
 *    each card is div.postDiv a (href), img data-src||src (poster),
 *    img alt (title), .quality. Type is Movie when the title
 *    contains "فيلم", else TvSeries.
 *  - load(): a page is a movie when div.epAll is empty. Poster
 *    div.posterImg img (fallback div.seasonDiv.active img
 *    data-src). Year/duration/tags from div#singleList divs
 *    ("سنة|موعد", "مدة|توقيت", "تصنيف الفيلم"). Title from the
 *    page <title> minus " - فاصل إعلاني" and the marker words.
 *    Synopsis div.singleDesc p. Series episodes come from
 *    div.epAll a; other seasons from div#seasonList
 *    div.seasonDiv (not .active) whose onclick carries "?p=<id>",
 *    fetched as $mainUrl/?p=<id> (Abu-Repo does the seasons in
 *    parallel; v5 does them sequentially — same fetches, no
 *    concurrency primitives in this repo).
 *  - loadLinks(): (1) FAST, no WebView: .downloadLinks a href
 *    -> POST it (killer interceptor, referer mainUrl, timeout
 *    120) -> div.dl-link a href = the direct link, emitted as
 *    an ExtractorLink. (2) iframe[name="player_iframe"] (plus
 *    #serverIframe / .player--iframe iframe) src -> the host's
 *    loadExtractor on the iframe URL, plus direct .m3u8/.mp4
 *    links pulled out of the iframe page and emitted as plain
 *    ExtractorLinks. v6 runs (1) first and only runs (2) when
 *    (1) finds nothing (stop at the first playable result);
 *    the Brestj generic sweep (extractors -> phone-side
 *    packed-JS dig -> relay) stays only as a fallback when
 *    both yield nothing. (v5's stage (2) used WebViewResolver
 *    + M3u8Helper; v6 removed them — see the v6 note above.)
 *  - What makes it fast: plain fetch first, solve once and
 *    reuse the cookie jar, parallel home sections by default
 *    (no sequentialMainPage), parallel seasons/loadLinks in
 *    the original (sequential here, same fetches), simple
 *    selectors, usesWebView = true.
 *
 * What v5 merges from Brestj (speed/quality) and from v3/v4:
 *  - Per-section dedup (seen URL set + one card per series) so
 *    sideways scroll shows every page once; hasNext from the
 *    fresh-card count (Abu-Repo returns page 1 only).
 *  - Per-card try/catch: one throwing card cannot kill a page.
 *  - Episode/season tracking with Arabic ordinals and compounds
 *    ("الموسم الثامن والعشرون" = 28), episodes distinct and
 *    sorted by season then episode.
 *  - Trailer v4 (original language only).
 *  - Recoverable shared CloudflareKiller (v3): discarded the
 *    moment a solve fails or a replayed clearance answers
 *    403/503, plus a 60s solve cooldown — a stale clearance
 *    can never poison the instance forever.
 *  - Session persistence (v4, panel point 4): a solved
 *    clearance is saved (30-min TTL) and sent as a Cookie
 *    header on later plain requests; one fresh solve on a 403,
 *    then retry once.
 *  - Split TV/phone paths (v4, panel point 1): the TV home
 *    NEVER opens a WebView solve — a challenged section fails
 *    fast with a single compact DIAG card instead of a blank
 *    home; the phone solves once and reuses the clearance.
 *  - Visible load() failure (v4): a failed detail fetch
 *    returns a diagnostic page (URL + code + path taken)
 *    instead of a silent throw, so a tap always produces a
 *    visible outcome. A single compact DEBUG line in
 *    loadLinks (dev=/ck=/load=/dl=/ifr=/m3u8=/fb=/scan=/relay=).
 *    The v4 full diagnostic home row is REMOVED (it costs home
 *    speed); only the failed-section card and the compact line
 *    remain.
 *
 * What v5 does NOT do (learned, recorded honestly):
 *  - faselhd.cc (the user's original site, entered via
 *    web12518x.faselhdx.life) is a DIFFERENT theme (AflamPlus):
 *    its «سيرفرات المشاهدة» servers are <li class="server--item"
 *    data-id="N"> with a FOLLOWING <li class="embed-src"
 *    data-src=""> whose data-src is EMPTY in the static HTML —
 *    the embed URLs are filled by the theme's setup.js, which
 *    404s from the sandbox, and its REST API 404s too (verified
 *    2026-12-06 from the captured live watch page in
 *    study/debug_watch_live.txt, film Deep Cover 2025). No
 *    static scrape can read those servers; v5 does not guess at
 *    them. If the .biz theme ever dies, .cc needs the setup.js
 *    AJAX route reverse-engineered from a live browser.
 *  - The Kahitdgku FasselHD API is DOWN (500 for every detail
 *    ID probed) — v5 does not build on it.
 *  - Every request carries an Android-Chrome header set.
 *  - No playable DEBUG/test link anywhere: the DEBUG source
 *    uses the unroutable 127.0.0.1 address.
 */
class FaselHdxProvider : MainAPI() {
    override var mainUrl = "https://www.faselhds.biz"
    private val alternativeUrl = ALT_URL
    override var name = "FaselHdx"
    override var lang = "ar"
    override val usesWebView = true
    override val supportedTypes = setOf(
        TvType.Movie,
        TvType.TvSeries,
        TvType.Anime,
        TvType.AsianDrama
    )
    override val hasMainPage = true

    companion object {
        private const val ALT_URL = "https://faselhd.club"
        // v3 — ONE RECOVERABLE CloudflareKiller per app process.
        // The library's killer keeps cf_clearance in a per-instance
        // in-memory map and, once a host entry is set, replays it
        // without re-validating — so a stale clearance poisons the
        // instance permanently. Discard it the moment a solve fails
        // or a replayed clearance answers 403/503, so the next
        // attempt creates a FRESH one. A failed solve also starts
        // a 60s cooldown (plain fetches only) — no solve storm.
        private val killerLock = Any()
        @Volatile private var killer: CloudflareKiller? = null
        @Volatile private var solveBlockedUntilMs: Long = 0L
        private const val SOLVE_COOLDOWN_MS = 60_000L

        private fun currentKiller(): CloudflareKiller {
            var k = killer
            if (k == null) {
                synchronized(killerLock) {
                    k = killer ?: CloudflareKiller().also { killer = it }
                }
            }
            return k!!
        }

        /** Discard the current killer so the next attempt creates
         *  a FRESH one. */
        private fun resetKiller() {
            synchronized(killerLock) { killer = null }
        }

        /** A solve failed: discard the killer and start the cooldown. */
        private fun noteSolveFailed() {
            resetKiller()
            solveBlockedUntilMs = System.currentTimeMillis() + SOLVE_COOLDOWN_MS
        }

        /** The user agent every request carries (also saved with a
         *  solved clearance, per the panel's session-persistence
         *  point). */
        private const val SOLVED_UA = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

        /** True on an Android TV / leanback device. The standard
         *  Android check: UI mode type television, or the leanback
         *  system feature. Computed once per process. */
        val isTv: Boolean by lazy {
            runCatching {
                val ctx = CloudStreamApp.context ?: return@runCatching false
                val uiMode = ctx.resources.configuration.uiMode and
                    Configuration.UI_MODE_TYPE_MASK
                uiMode == Configuration.UI_MODE_TYPE_TELEVISION ||
                    ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
            }.getOrDefault(false)
        }

        /** Short device tag used in every DEBUG line. */
        val devTag: String get() = if (isTv) "TV" else "PH"

        // ---------- session persistence ----------

        /** A solved clearance lives 30 minutes here; older than
         *  that it is dropped and the next fetch solves fresh. */
        private const val COOKIE_TTL_MS = 30 * 60 * 1000L

        private fun prefs(): SharedPreferences? {
            return runCatching {
                CloudStreamApp.context?.getSharedPreferences(
                    "faselhdx_prefs", Context.MODE_PRIVATE
                )
            }.getOrNull()
        }

        /** Save a solved clearance (cookie header + timestamp +
         *  user agent) so later plain requests can reuse it
         *  without a new WebView solve. */
        private fun persistCookie(cookieHeader: String) {
            runCatching {
                prefs()?.edit()
                    ?.putString("cf_cookie", cookieHeader)
                    ?.putLong("cf_cookie_ts", System.currentTimeMillis())
                    ?.putString("cf_cookie_ua", SOLVED_UA)
                    ?.apply()
            }
        }

        /** The saved clearance, or null when absent or stale
         *  (a stale entry is cleared on read). */
        private fun persistedCookie(): String? {
            val p = prefs() ?: return null
            val ts = p.getLong("cf_cookie_ts", 0L)
            if (ts == 0L) return null
            if (System.currentTimeMillis() - ts > COOKIE_TTL_MS) {
                runCatching {
                    p.edit().remove("cf_cookie").remove("cf_cookie_ts")
                        .remove("cf_cookie_ua").apply()
                }
                return null
            }
            return p.getString("cf_cookie", null)
        }

        /** The clearance the current killer holds for any
         *  faselhd host, as one Cookie header value — or null
         *  when the killer holds none. */
        private fun killerCookieHeader(): String? {
            val k = killer ?: return null
            val cookies = k.savedCookies.entries
                .firstOrNull { (host, _) -> host.contains("faselhd") }
                ?.value ?: return null
            if (cookies.isEmpty()) return null
            return cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        /** Save the clearance the killer just solved, so later
         *  plain requests (and the posters) can reuse it. */
        private fun persistSolvedClearance() {
            val header = killerCookieHeader() ?: return
            if (header.isNotBlank()) persistCookie(header)
        }

        /** True when a response body is a challenge page rather
         *  than real site content. */
        private fun isChallengeText(text: String): Boolean {
            return text.contains("Just a moment", ignoreCase = true) ||
                text.contains("challenges.cloudflare.com", ignoreCase = true) ||
                text.contains("Attention Required", ignoreCase = true) ||
                text.contains("cf-chl", ignoreCase = true) ||
                text.contains("Verify you are human", ignoreCase = true) ||
                text.contains("التحقق من أنك إنسان", ignoreCase = true)
        }

        /** True when a fetch result is a Cloudflare challenge
         *  (the studied repo's exact signal is the page title
         *  "Just a moment..."; a 403/503 with challenge markers
         *  counts too). */
        private fun isChallengePage(code: Int, text: String?): Boolean {
            val t = text.orEmpty()
            if (t.contains("<title>Just a moment...</title>")) return true
            if (code != 403 && code != 503) return false
            return isChallengeText(t)
        }
    }

    // Detail page cache (v2): load() and loadLinks() used to fetch the
    // SAME detail page twice; the second fetch reuses the text here
    // (keyed by URL) so opening a title costs one fetch, not two.
    private var cachedDetailUrl: String? = null
    private var cachedDetailText: String? = null

    // Did load() run for this exact URL, and did it succeed?
    // (Answers whether the tap reached load() at all.)
    @Volatile private var lastLoadUrl: String? = null
    @Volatile private var lastLoadOk: Boolean = false

    private val browserHeaders = mapOf(
        "User-Agent" to SOLVED_UA,
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8",
        "Accept-Language" to "ar-EG,ar;q=0.9,en-US;q=0.8,en;q=0.7",
        "sec-ch-ua" to "\"Not_A Brand\";v=\"8\", \"Chromium\";v=\"120\", \"Google Chrome\";v=\"120\"",
        "sec-ch-ua-mobile" to "?1",
        "sec-ch-ua-platform" to "\"Android\"",
        "Upgrade-Insecure-Requests" to "1"
    )

    private val relayBase = "https://egydead-stremio.onrender.com"

    private val seenBySection = HashMap<String, HashSet<String>>()
    private val seenSeriesBySection = HashMap<String, HashSet<String>>()

    private fun String.getIntFromText(): Int? {
        return Regex("""\d+""").find(this)?.groupValues?.firstOrNull()?.toIntOrNull()
    }

    private fun qualityFromString(q: String?): Qualities {
        val l = q.orEmpty()
        return when {
            l.contains("2160") || l.contains("4K", ignoreCase = true) -> Qualities.P2160
            l.contains("1440") -> Qualities.P1440
            l.contains("1080") -> Qualities.P1080
            l.contains("720") -> Qualities.P720
            l.contains("480") -> Qualities.P480
            l.contains("360") -> Qualities.P360
            else -> Qualities.Unknown
        }
    }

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
        title.contains("انمي", ignoreCase = true) ||
            title.contains("أنمي", ignoreCase = true) ||
            title.contains("anime", ignoreCase = true)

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

    private fun latinTitleCandidates(title: String): List<String> {
        val base = cleanTitle(title)
            .replace(Regex("""\s+-\s+.*$"""), "")
            .replace(Regex("""\s*\(.*\)"""), "")
            .replace(Regex("""\s+مترجم.*$"""), "")
            .trim()
        val candidates = arrayListOf<String>()
        val hasLatin = base.any { it in 'a'..'z' || it in 'A'..'Z' }
        if (hasLatin) candidates.add(base)
        if (base.contains(":")) {
            candidates.add(base.substringBefore(":").trim())
            candidates.add(base.substringAfter(":").trim())
        }
        return candidates.filter { it.length >= 3 }.distinct()
    }

    private val trailerHeaders = mapOf(
        "User-Agent" to SOLVED_UA,
        "Accept" to "*/*",
        "Accept-Language" to "ar-EG,ar;q=0.9,en-US;q=0.8,en;q=0.7",
        "Referer" to "https://www.google.com/",
        "Origin" to "https://www.google.com"
    )

    private suspend fun youtubeTrailerId(arabicTitle: String, year: Int?): String? {
        if (arabicTitle.contains("فاصل اعلاني", ignoreCase = true)) return null
        val candidates = latinTitleCandidates(arabicTitle)
        if (candidates.isEmpty()) return null
        val trailerKeywords = arrayOf("official trailer", "trailer", "teaser", "PV")
        val dubKeywords = listOf(
            "dub", "dubbed", "hindi", "hindi dubbed", "urdu", "french",
            "arabic", "spanish", "telugu", "tamil", "malayalam", "kannada",
            "bengali", "marathi", "punjabi", "gujarati", "bhojpuri",
            "english dub", "tamil dubbed", "telugu dubbed", "hindi trailer"
        )
        val ytHost = "https://www.youtube.com"
        for (title in candidates) {
            for (keyword in trailerKeywords) {
                try {
                    val query = "$title $keyword" +
                        if (year != null) " $year" else ""
                    val url = "$ytHost/results?search_query=" +
                        java.net.URLEncoder.encode(query, "UTF-8")
                    val resp = runCatching { app.get(url, headers = trailerHeaders) }
                        .getOrNull() ?: continue
                    val doc = Jsoup.parse(resp.text, url)
                    val searchString = doc.text()
                    if (dubKeywords.any {
                            searchString.contains(it, ignoreCase = true)
                        }
                    ) continue
                    val id = resp.text.let {
                        Regex(""""videoId":"([a-zA-Z0-9_-]{11})"""")
                            .find(it)?.groupValues?.getOrNull(1)
                    } ?: continue
                    val fullTitle = doc.text().substringBefore(id)
                    if (dubKeywords.any {
                            fullTitle.contains(it, ignoreCase = true)
                        }
                    ) continue
                    return id
                } catch (e: Exception) {
                    continue
                }
            }
        }
        return null
    }

    private suspend fun trailerFor(title: String, year: Int?): MutableList<TrailerData> {
        val id = youtubeTrailerId(title, year) ?: return mutableListOf()
        return mutableListOf(
            TrailerData(
                "https://www.youtube.com/watch?v=$id",
                "https://www.youtube.com/",
                false
            )
        )
    }

    /**
     * Plain app.get FIRST (the app's own client, whose shared cookie
     * jar keeps a solved cf_clearance for later calls). If the page
     * is a challenge and solving is allowed, retry the SAME path on
     * the alternative domain with the killer as interceptor
     * (timeout 120) — the studied repo's exact flow. If the
     * alternative domain answers a challenge too, retry the MAIN
     * domain with the killer once (same flow), persist any solved
     * clearance, and return whatever came back. A failed solve
     * discards the killer and starts the 60s cooldown; a replayed
     * clearance answering 403/503 discards the killer too.
     *
     * The `via` string tells exactly which path succeeded:
     * plain / plain+cookie / cookie (a saved clearance was reused)
     * / solved (the killer solved it) / solved-ret (solved after a
     * retry) / challenged-tv (TV, never opens a WebView solve).
     */
    private suspend fun fetchDoc(
        url: String,
        allowSolve: Boolean = true
    ): FetchResult? {
        // Retry wrapper for a single plain get with optional headers.
        suspend fun plainGet(u: String, headers: Map<String, String>): Pair<Int, String>? {
            val resp = runCatching {
                app.get(u, headers = headers)
            }.getOrNull() ?: return null
            return resp.code to resp.text
        }

        // 1) Plain first (with the saved clearance if there is one).
        val saved = persistedCookie()
        val plainHeaders = if (saved != null) {
            browserHeaders + mapOf(
                "Cookie" to saved,
                "User-Agent" to SOLVED_UA
            )
        } else {
            browserHeaders
        }
        val plain = plainGet(url, plainHeaders)
        if (plain != null) {
            val (code, text) = plain
            if (code == 200) {
                if (isChallengeText(text)) {
                    // 200 + challenge markers is still a challenge.
                } else {
                    return FetchResult(
                        code, text, if (saved != null) "plain+cookie" else "plain"
                    )
                }
            }
            // A challenge that arrived as a 403/503 body (or a
            // challenge-shaped 200): the saved clearance is stale,
            // so drop it (the next fetch solves fresh).
            if (isChallengePage(code, text)) {
                if (saved != null) {
                    runCatching {
                        prefs()?.edit()?.remove("cf_cookie")
                            ?.remove("cf_cookie_ts")?.apply()
                    }
                }
                if (!allowSolve) {
                    return FetchResult(code, text, "challenged-tv")
                }
                val coolMs = solveBlockedUntilMs - System.currentTimeMillis()
                if (coolMs > 0) {
                    return FetchResult(code, text, "challenged-cool-${coolMs / 1000}s")
                }
            } else if (code == 200) {
                // 200, not a challenge, but isChallengeText was
                // true — a challenge-shaped page that slipped
                // through; treat as a challenge.
                if (!allowSolve) {
                    return FetchResult(code, text, "challenged-tv")
                }
                val coolMs = solveBlockedUntilMs - System.currentTimeMillis()
                if (coolMs > 0) {
                    return FetchResult(code, text, "challenged-cool-${coolMs / 1000}s")
                }
            } else if (code >= 400) {
                // A non-challenge error (404, 500, ...): fail fast
                // with the code, no solve attempt.
                return FetchResult(code, text, "plain")
            }
            // Otherwise (challenge on plain): fall through to solve.
        }

        // 2) Solve: the SAME path on the alternative domain with
        //    the killer (the studied repo's exact retry). Only when
        //    solving is allowed AND the cooldown is not active.
        if (allowSolve) {
            val coolMs = solveBlockedUntilMs - System.currentTimeMillis()
            if (coolMs <= 0) {
                val altUrl = if (url.startsWith(mainUrl)) {
                    alternativeUrl + url.substring(mainUrl.length)
                } else {
                    url
                }
                val solvedAlt = runCatching {
                    val resp = app.get(
                        altUrl,
                        interceptor = currentKiller(),
                        timeout = 120
                    )
                    resp.code to resp.text
                }.getOrNull()
                if (solvedAlt != null) {
                    val (code, text) = solvedAlt
                    if (code == 200 && !isChallengeText(text)) {
                        persistSolvedClearance()
                        return FetchResult(code, text, "solved")
                    }
                    if (isChallengePage(code, text)) {
                        // The killer's answer was still a challenge:
                        // its saved clearance is stale, or the solve
                        // failed — discard the killer.
                        noteSolveFailed()
                    } else if (code == 200) {
                        return FetchResult(code, text, "solved")
                    }
                }
                // 3) One more chance: the MAIN domain with the
                //    killer (a fresh instance after a discard).
                val solvedMain = runCatching {
                    val resp = app.get(
                        url,
                        interceptor = currentKiller(),
                        timeout = 120
                    )
                    resp.code to resp.text
                }.getOrNull()
                if (solvedMain != null) {
                    val (code, text) = solvedMain
                    if (code == 200 && !isChallengeText(text)) {
                        persistSolvedClearance()
                        return FetchResult(code, text, "solved-ret")
                    }
                    if (isChallengePage(code, text)) {
                        noteSolveFailed()
                    }
                }
            }
        }

        // 4) Nothing worked — return the plain result (or null)
        //    so the caller fails fast with the real code.
        return plain?.let { (code, text) ->
            FetchResult(code, text, if (allowSolve) "challenged" else "challenged-tv")
        }
    }

    // ---------- main page (the studied repo's 7 sections) ----------

    override val mainPage = mainPageOf(
        "$mainUrl/all-movies/page/" to "الأفلام",
        "$mainUrl/movies_top_views/page/" to "الأفلام الأكثر مشاهدة",
        "$mainUrl/dubbed-movies/page/" to "الأفلام المدبلجة",
        "$mainUrl/movies_top_imdb/page/" to "الأفلام الأعلى تقييمًا",
        "$mainUrl/series/page/" to "المسلسلات",
        "$mainUrl/recent_series/page/" to "المضاف حديثًا",
        "$mainUrl/anime/page/" to "الأنمي"
    )

    /** One card from a div#postList column div — the studied repo's
     *  exact selectors: div.postDiv a (href), img data-src||src
     *  (poster), img alt (title), .quality. Type is Movie when
     *  the title contains "فيلم", else TvSeries. Returns null
     *  when the card has no URL or no title. */
    private fun Element.toSearchResult(): SearchResponse? {
        val url = select("div.postDiv a").firstOrNull()?.attr("href").orEmpty()
        val poster = select("div.postDiv a div img").firstOrNull()
            ?.attr("data-src").orEmpty()
            .ifEmpty {
                select("div.postDiv a div img").firstOrNull()?.attr("src").orEmpty()
            }
        val title = select("div.postDiv a div img").firstOrNull()?.attr("alt").orEmpty()
        if (url.isBlank() || title.isBlank()) return null
        val clean = title
            .replace(Regex("""\s+-\s+فاصل إعلاني.*$"""), "")
            .trim()
        val type = if (clean.contains("فيلم")) TvType.Movie else TvType.TvSeries
        return newMovieSearchResponse(clean, fixUrl(url), type) {
            this.posterUrl = fixUrlNull(poster)
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val sectionName = request.name
        val allowSolve = !isTv
        val url = request.data + page
        val fetch = fetchDoc(url, allowSolve = allowSolve)
        val doc = fetch?.let { Jsoup.parse(it.text, url) }
        val cards = arrayListOf<SearchResponse>()
        val seen = seenBySection.getOrPut(sectionName) { HashSet() }
        val seenSeries = seenSeriesBySection.getOrPut(sectionName) { HashSet() }
        var anchorCount = 0
        var fresh = 0
        var skipped = 0
        var thrown = 0
        if (page == 1) {
            seen.clear()
            seenSeries.clear()
        }
        if (doc != null) {
            val columns = doc.select(
                "div[id=\"postList\"] div[class=\"col-xl-2 col-lg-2 col-md-3 col-sm-3\"]"
            )
            anchorCount = columns.size
            for (cardEl in columns) {
                try {
                    val result = cardEl.toSearchResult() ?: continue
                    val cardUrl = result.url
                    if (seen.contains(cardUrl)) {
                        skipped++
                        continue
                    }
                    if (result.type != TvType.Movie) {
                        val seriesKey = cardUrl.substringBefore("?").trimEnd('/')
                        if (seenSeries.contains(seriesKey)) {
                            skipped++
                            continue
                        }
                        seenSeries.add(seriesKey)
                    }
                    seen.add(cardUrl)
                    cards.add(result)
                    fresh++
                } catch (e: Exception) {
                    thrown++
                }
            }
        }
        val via = fetch?.via ?: "null"
        val code = fetch?.code ?: -1
        // A failed section shows ONE compact DIAG card (never a
        // blank row) so the home is never silently empty and the
        // failure is readable on the TV and the phone. The card
        // opens the full diagnostic line (URL + code + path).
        if (cards.isEmpty()) {
            val diag = diagUrl(
                "DIAG v5 | $sectionName | $code $via | " +
                    "${fetch?.text?.length ?: 0}B | 0 cards | " +
                    "anchors=$anchorCount thrown=$thrown"
            )
            return newHomePageResponse(
                sectionName,
                listOf(
                    newMovieSearchResponse(
                        "DIAG v5 | $sectionName | $code $via",
                        diag,
                        TvType.Movie
                    ) {
                        this.posterUrl = null
                    }
                ),
                hasNext = false
            )
        }
        return newHomePageResponse(
            sectionName,
            cards,
            hasNext = fresh > 0
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = java.net.URLEncoder.encode(query, "UTF-8")
        val url = "$mainUrl/?s=$q"
        val fetch = fetchDoc(url, allowSolve = true)
        val doc = fetch?.let { Jsoup.parse(it.text, url) } ?: return emptyList()
        val results = arrayListOf<SearchResponse>()
        val seen = HashSet<String>()
        val seenSeries = HashSet<String>()
        val columns = doc.select(
            "div[id=\"postList\"] div[class=\"col-xl-2 col-lg-2 col-md-3 col-sm-3\"]"
        )
        for (cardEl in columns) {
            try {
                val result = cardEl.toSearchResult() ?: continue
                if (!seen.add(result.url)) continue
                if (result.type != TvType.Movie) {
                    val seriesKey = result.url.substringBefore("?").trimEnd('/')
                    if (!seenSeries.add(seriesKey)) continue
                }
                results.add(result)
            } catch (e: Exception) {
                continue
            }
        }
        return results
    }

    // ---------- diagnostic helpers ----------

    private fun diagUrl(line: String): String {
        val encoded = runCatching {
            java.net.URLEncoder.encode(line, "UTF-8")
        }.getOrDefault("")
        return "faselhdx://diag?line=$encoded"
    }

    // ---------- load (the studied repo's selectors) ----------

    override suspend fun load(url: String): LoadResponse? {
        // Tapping a DIAG card opens the full diagnostic line.
        if (url.startsWith("faselhdx://diag")) {
            val line = runCatching {
                val encoded = url.substringAfter("line=", "")
                java.net.URLDecoder.decode(encoded, "UTF-8")
            }.getOrDefault(url)
            return newMovieLoadResponse("تشخيص FaselHdx v7", url, TvType.Movie, url) {
                this.plot = line
                this.posterUrl = null
            }
        }

        // The detail page: plain first, solve once on a challenge.
        // (The user's tap always allows a solve — phone and TV.)
        val fetch = fetchDoc(url, allowSolve = true)
        lastLoadUrl = url
        if (fetch == null || fetch.code != 200 || isChallengeText(fetch.text)) {
            // A failed detail fetch returns a visible diagnostic page
            // instead of a silent throw, so a tap always produces a
            // visible outcome. (v4 lesson: a throw showed nothing.)
            lastLoadOk = false
            val line = "تشخيص: تعذر فتح التفاصيل | ${devTag} | " +
                "code=${fetch?.code ?: -1} via=${fetch?.via ?: "null"} | " +
                "${fetch?.text?.length ?: 0}B | url=$url"
            return newMovieLoadResponse(
                "تشخيص: تعذر فتح التفاصيل",
                url,
                TvType.Movie,
                url
            ) {
                this.plot = line
                this.posterUrl = null
            }
        }

        // Cache the detail text for loadLinks() reuse.
        cachedDetailUrl = url
        cachedDetailText = fetch.text
        val doc = Jsoup.parse(fetch.text, url)

        val titleRaw = doc.select("title").firstOrNull()?.text().orEmpty()
        val title = titleRaw
            .replace(" - فاصل إعلاني", "")
            .replace(Regex("""\s+-\s+فاصل إعلاني.*$"""), "")
            .replace("الموسم الأول|برنامج|فيلم|مترجم|اون لاين|مسلسل|مشاهدة|انمي|أنمي".toRegex(), "")
            .trim()
        val clean = cleanTitle(title)
        val year = Regex("""\b(19|20)\d{2}\b""").find(titleRaw)?.value?.toIntOrNull()

        val singleCols = doc.select(
            "div[id=\"singleList\"] div[class=\"col-xl-6 col-lg-6 col-md-6 col-sm-6\"]"
        )
        var tags: List<String>? = null
        for (col in singleCols) {
            val txt = col.text()
            if (txt.contains("تصنيف الفيلم")) {
                tags = col.select("a").map { it.text().trim() }
                    .filter { it.isNotBlank() }
            }
        }
        // The year from the <title> wins; the singleList year is
        // only a fallback when the title has none.
        val yearFinal = year ?: singleCols.firstOrNull {
            val t = it.text()
            t.contains("سنة") || t.contains("موعد")
        }?.text()?.getIntFromText()?.takeIf { it in 1900..2100 }

        val poster = doc.select("div.posterImg img").firstOrNull()
            ?.attr("src").orEmpty()
            .ifEmpty {
                doc.select("div.seasonDiv.active img").firstOrNull()
                    ?.attr("data-src").orEmpty()
            }
        // Elements.text() joins every <p>; the same text via
        // Element.text() over the iteration (the form the working
        // addons use).
        val synopsis = doc.select("div.singleDesc p")
            .map { it.text() }.joinToString(" ")

        val isMovie = doc.select("div.epAll").firstOrNull() == null
        val type = if (isMovie) TvType.Movie
        else if (isAnimeTitle(title)) TvType.Anime else TvType.TvSeries

        // Recommendations: the column divs (NOT the postDiv divs —
        // the studied repo selects div.postDiv here, but toSearchResult
        // looks for a div.postDiv INSIDE the element, so that call
        // always returns null; selecting the columns fixes it).
        val recommendations = doc.select(
            "div[id=\"postList\"] div[class=\"col-xl-2 col-lg-2 col-md-3 col-sm-3\"]"
        ).mapNotNull {
            runCatching { it.toSearchResult() }.getOrNull()
        }.distinctBy { it.url }

        val trailers = if (isMovie) trailerFor(clean, yearFinal) else mutableListOf()
        lastLoadOk = true

        if (isMovie) {
            return newMovieLoadResponse(clean, url, type, url) {
                this.posterUrl = fixUrlNull(poster)
                this.year = yearFinal
                this.plot = synopsis.ifBlank { null }
                this.tags = tags
                this.recommendations = recommendations
                this.trailers = trailers
            }
        }

        // A series: episodes from div.epAll a (season from the
        // active seasonDiv title — ordinals and compounds handled
        // by seasonOfOrNull), plus every OTHER season: its
        // div.seasonDiv (not .active) carries "?p=<id>" in its
        // onclick; fetch $mainUrl/?p=<id> and read its div.epAll a.
        // The studied repo fetches the seasons in parallel; v5
        // fetches them sequentially (same fetches, no concurrency
        // primitives in this repo).
        val episodes = arrayListOf<Episode>()
        val activeSeasonTitle = doc.select("div.seasonDiv.active div.title")
            .firstOrNull()?.text().orEmpty()
        val mainSeason = seasonOfOrNull(activeSeasonTitle) ?: 1
        for (a in doc.select("div.epAll a")) {
            val epNum = a.text().getIntFromText()
            val href = a.attr("href")
            if (href.isBlank() || epNum == null) continue
            episodes.add(newEpisode(fixUrl(href)) {
                this.name = "الحلقة $epNum"
                this.season = mainSeason
                this.episode = epNum
            })
        }
        for (seasonDiv in doc.select(
            "div[id=\"seasonList\"] div[class=\"col-xl-2 col-lg-3 col-md-6\"] div.seasonDiv"
        )) {
            if (seasonDiv.hasClass("active")) continue
            val onclick = seasonDiv.attr("onclick")
            // The studied repo's ?p= extraction regex always
            // yields null (it matches the whole prefix, then
            // strips it, leaving an empty string) — so its
            // other-season fetch never runs. Read the digits
            // after ?p= directly, falling back to the first
            // integer in the onclick.
            val seasonId = Regex("""[?&]p=(\d+)""").find(onclick)
                ?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: onclick.getIntFromText() ?: continue
            val seasonFetch = fetchDoc(
                "$mainUrl/?p=$seasonId",
                allowSolve = true
            ) ?: continue
            if (seasonFetch.code != 200 || isChallengeText(seasonFetch.text)) continue
            val sDoc = Jsoup.parse(seasonFetch.text, "$mainUrl/?p=$seasonId")
            val seasonTitle = sDoc.select("div.seasonDiv.active div.title")
                .firstOrNull()?.text().orEmpty()
            val season = seasonOfOrNull(seasonTitle) ?: continue
            for (a in sDoc.select("div.epAll a")) {
                val epNum = a.text().getIntFromText()
                val href = a.attr("href")
                if (href.isBlank() || epNum == null) continue
                episodes.add(newEpisode(fixUrl(href)) {
                    this.name = "الحلقة $epNum"
                    this.season = season
                    this.episode = epNum
                })
            }
        }
        val distinctEpisodes = episodes
            .distinctBy { Pair(it.season, it.episode) }
            .sortedWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }))

        return newTvSeriesLoadResponse(clean, url, type, distinctEpisodes) {
            this.posterUrl = fixUrlNull(poster)
            this.year = yearFinal
            this.plot = synopsis.ifBlank { null }
            this.tags = tags
            this.recommendations = recommendations
            this.trailers = trailers
        }
    }

    // ---------- loadLinks (the studied repo's extraction, first) ----------

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val ck = if (persistedCookie() != null) "persisted" else "none"
        val load = if (lastLoadUrl == data) (if (lastLoadOk) "ok" else "fail") else "no-load"
        var dl = 0
        var ifr = 0
        var m3u8 = 0
        var fb = 0
        var scan = 0
        var relay = 0
        var embeds = 0
        var via = "none"

        // The detail page: reuse the cached text from load() when
        // it is the same URL (one fetch per title, not two).
        val detailFetch = if (cachedDetailUrl == data && cachedDetailText != null) {
            via = "cache"
            FetchResult(200, cachedDetailText!!, "cache")
        } else {
            fetchDoc(data, allowSolve = true)
        }
        val detailText = detailFetch?.text
        val doc = detailText?.let { Jsoup.parse(it, data) }
        val page = detailFetch?.code ?: -1
        if (doc != null) via = detailFetch?.via ?: via

        // (1) DOWNLOAD — the studied repo's fast path, no WebView:
        // .downloadLinks a href -> POST it (killer interceptor,
        // referer mainUrl, timeout 120) -> div.dl-link a href.
        if (doc != null) {
            val downloadUrl = doc.select(".downloadLinks a")
                .firstOrNull()?.attr("href").orEmpty()
            if (downloadUrl.isNotBlank()) {
                dl = 1
                val player = runCatching {
                    app.post(
                        downloadUrl,
                        interceptor = currentKiller(),
                        referer = mainUrl,
                        timeout = 120
                    )
                }.getOrNull()
                val directLink = player?.let {
                    Jsoup.parse(it.text, downloadUrl)
                        .select("div.dl-link a").firstOrNull()?.attr("href").orEmpty()
                }.orEmpty()
                if (directLink.isNotBlank()) {
                    persistSolvedClearance()
                    callback.invoke(
                        newExtractorLink(
                            name,
                            "$name Download Source",
                            directLink,
                            ExtractorLinkType.VIDEO
                        ) {
                            this.referer = mainUrl
                            this.quality = Qualities.Unknown.value
                        }
                    )
                    return true
                }
            }
        }

        // (2) IFRAME — the player iframe, resolved WITHOUT
        // WebViewResolver or M3u8Helper. v5 used both and the addon
        // would not install in this host (warning triangle):
        // neither class is referenced by ANY addon that installs
        // here, so v6 drops them. Instead, like the SHIPPED
        // working addon: hand the iframe URL to the host's own
        // loadExtractor, and pull direct .m3u8/.mp4 links out of
        // the iframe page and emit each as a plain ExtractorLink.
        if (doc != null) {
            val iframeSrc = doc.select(
                "iframe[name=\"player_iframe\"], #serverIframe, .player--iframe iframe"
            ).firstOrNull()?.attr("src").orEmpty()
            if (iframeSrc.isNotBlank()) {
                ifr = 1
                val iframeUrl = fixUrl(iframeSrc)
                // (2a) the host's own extractors on the iframe URL.
                val extOk = runCatching {
                    var found = false
                    loadExtractor(iframeUrl, data, subtitleCallback) { link ->
                        found = true
                        callback(link)
                    }
                    found
                }.getOrDefault(false)
                if (extOk) return true
                // (2b) direct .m3u8/.mp4 links out of the iframe page.
                val iframeText = fetchDoc(iframeUrl, allowSolve = true)?.text
                if (iframeText != null) {
                    val direct = Regex("""https?://[^\s"'<>]+\.(m3u8|mp4)(\?[^\s"'<>]*)?""")
                        .findAll(iframeText).map { it.value }.distinct()
                    for (u in direct) {
                        m3u8++
                        persistSolvedClearance()
                        callback.invoke(
                            newExtractorLink(
                                name,
                                "$name Direct",
                                u,
                                ExtractorLinkType.VIDEO
                            ) {
                                this.referer = mainUrl
                                this.quality = Qualities.Unknown.value
                            }
                        )
                    }
                    if (direct.any()) return true
                }
            }
        }

        // (3) BRESTJ GENERIC FALLBACK — only when both studied-repo
        // paths found nothing. The generic sweep: every data-*
        // attribute, iframe, anchor, onclick, script and raw URL
        // in the detail page -> ordered candidates -> Stage 1
        // loadExtractor -> Stage 2 phone-side packed-JS dig ->
        // Stage 3 relay resolver (max 3 embeds).
        if (doc != null) {
            val candidates = arrayListOf<String>()
            for (el in doc.select("[data-embed-url]")) {
                val u = el.attr("data-embed-url")
                if (looksLikeEmbed(u) && !candidates.contains(u)) candidates.add(u)
            }
            for (el in doc.select("iframe")) {
                val src = el.attr("src")
                if (looksLikeEmbed(src) && !candidates.contains(src)) candidates.add(src)
            }
            for (el in doc.select("a[href]")) {
                val href = el.attr("href")
                if (looksLikeEmbed(href) && !candidates.contains(href)) candidates.add(href)
            }
            for (el in doc.select("[onclick]")) {
                val on = el.attr("onclick")
                Regex("""https?://[^\s"'<>]+""").findAll(on).forEach {
                    val u = it.value
                    if (looksLikeEmbed(u) && !candidates.contains(u)) candidates.add(u)
                }
            }
            for (script in doc.select("script")) {
                val s = script.data()
                Regex("""https?://[^\s"'<>]+""").findAll(s).forEach {
                    val u = it.value.trimEnd('/', '\\')
                    if (looksLikeEmbed(u) && !candidates.contains(u)) candidates.add(u)
                }
            }
            Regex("""https?://[^\s"'<>]+""").findAll(detailText.orEmpty()).forEach {
                val u = it.value.trimEnd('/', '\\')
                if (looksLikeEmbed(u) && !candidates.contains(u)) candidates.add(u)
            }
            val ordered = orderEmbeds(candidates).take(8)
            for (embed in ordered) {
                embeds++
                var ok = false
                // Stage 1: known extractor hosts. v6: the lambda
                // must FORWARD each link to the real callback —
                // the v5 version only set found=true and discarded
                // the link, so stage 1 "succeeded" while emitting
                // nothing (Brestj passes the real callback).
                ok = runCatching {
                    var found = false
                    loadExtractor(embed, data, subtitleCallback) { link ->
                        found = true
                        callback(link)
                    }
                    found
                }.getOrDefault(false)
                if (ok) return true
                // Stage 2: phone-side dig of the embed page.
                val dug = runCatching {
                    scanEmbed(embed, data, callback)
                }.getOrDefault(0)
                scan += dug
                if (dug > 0) return true
                // Stage 3: relay resolver.
                val rel = runCatching {
                    resolveViaRelay(embed, data, callback)
                }.getOrDefault(false)
                if (rel) {
                    relay++
                    return true
                }
            }
            fb = ordered.size
        }

        // Nothing playable was found: one compact DEBUG line.
        emitDebug(
            "FaselHdx v7 | dev=$devTag ck=$ck load=$load via=$via page=$page " +
                "dl=$dl ifr=$ifr m3u8=$m3u8 fb=$fb embeds=$embeds scan=$scan relay=$relay",
            callback
        )
        return false
    }

    // ---------- Brestj generic fallback helpers ----------

    private val knownEmbedHosts = listOf(
        "vidhide", "vidhidepro", "filemoon", "streamwish", "dood",
        "voe", "mixdrop", "streamtape", "upstream", "vidoza",
        "ok.ru", "vk.com", "dailymotion", "sendvid", "rapidvideo",
        "mp4upload", "yourupload", "gounlimited", "streamango",
        "vudeo", "fembed", "feurl", "embedsito", "playhydrax",
        "vidmoly", "filelions", "streamlare", "vidsrc", "vidcloud",
        "mcloud", "upcloud", "megacloud", "rabbitstream", "vidstream",
        "watchsb", "streamsb", "sbembed", "sbplay", "doodstream",
        "dood.watch", "d0000d", "d000d", "vidguard", "vidsrc.me",
        "embed.su", "multiembed", "2embed", "smashystream"
    )

    private fun looksLikeEmbed(url: String): Boolean {
        val u = url.trim()
        if (u.isBlank()) return false
        if (u.startsWith("data:") || u.startsWith("javascript:")) return false
        if (u.contains("google-analytics") || u.contains("facebook.com") ||
            u.contains("twitter.com") || u.contains("instagram.com") ||
            u.contains("whatsapp") || u.contains("telegram.me") ||
            u.contains("t.me") || u.contains("ads.") ||
            u.contains("doubleclick") || u.contains("googlesyndication")
        ) return false
        if (isSameDomainPlayer(u)) return true
        if (u.contains(".m3u8") || u.contains(".mp4")) return true
        if (u.contains("/e/") || u.contains("/embed") || u.contains("/v/") ||
            u.contains("/watch") || u.contains("/player") || u.contains("/video")
        ) return true
        return knownEmbedHosts.any { u.contains(it, ignoreCase = true) }
    }

    private fun isSameDomainPlayer(url: String): Boolean {
        return try {
            val host = java.net.URL(url).host.lowercase()
            host.contains("faselhds") || host.contains("faselhd") ||
                host.contains("faselhdx")
        } catch (e: Exception) {
            false
        }
    }

    private fun isJunkUrl(url: String): Boolean {
        return url.contains("google") || url.contains("facebook") ||
            url.contains("twitter") || url.contains("instagram") ||
            url.contains("whatsapp") || url.contains("telegram") ||
            url.contains("doubleclick") || url.contains("ads.")
    }

    /** Known extractor hosts first, same-domain players next,
     *  then direct .m3u8/.mp4, then the rest. */
    private fun orderEmbeds(urls: List<String>): List<String> {
        val scored = urls.distinct().map { u ->
            val host = runCatching { java.net.URL(u).host.lowercase() }.getOrDefault("")
            val score = when {
                knownEmbedHosts.any { host.contains(it) } -> 0
                isSameDomainPlayer(u) -> 1
                u.contains(".m3u8") || u.contains(".mp4") -> 2
                u.contains("/e/") || u.contains("/embed") -> 3
                else -> 4
            }
            score to u
        }
        return scored.sortedBy { it.first }.map { it.second }
    }

    /** The Dean-Edwards packed-JS unpacker (the packed() payload
     *  hides the real stream URL). */
    private fun unpackPackedJs(script: String): String? {
        val m = Regex(
            """eval\(function\(p,a,c,k,e,d\)\{.*?\}\('([^']*)',\s*(\d+),\s*(\d+),\s*'([^']*)'"""
        ).find(script) ?: return null
        val p = m.groupValues[1]
        val a = m.groupValues[2].toIntOrNull() ?: return null
        val c = m.groupValues[3].toIntOrNull() ?: return null
        val k = m.groupValues[4].split("|")
        if (k.isEmpty()) return null
        val sb = StringBuilder()
        var i = 0
        while (i < p.length) {
            val ch = p[i]
            if (ch.isLetterOrDigit()) {
                var j = i
                while (j < p.length && p[j].isLetterOrDigit()) j++
                val word = p.substring(i, j)
                val num = runCatching {
                    word.toIntOrNull() ?: word.toLongOrNull(36)?.toInt()
                }.getOrNull()
                if (num != null && num < k.size && k[num].isNotEmpty()) {
                    sb.append(k[num])
                } else {
                    sb.append(word)
                }
                i = j
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }

    /** Pull direct stream URLs out of a page's text: JW Player
     *  "file":, ArtPlayer videoUrl, bare .m3u8/.mp4. */
    private fun extractDirect(pageText: String): List<String> {
        val out = arrayListOf<String>()
        Regex(""""file"\s*:\s*"([^"]+\.(?:m3u8|mp4)[^"]*)"""")
            .findAll(pageText).forEach {
                val u = it.groupValues[1].replace("\\/", "/")
                if (!out.contains(u)) out.add(u)
            }
        Regex("""videoUrl\s*:\s*['"]([^'"]+\.(?:m3u8|mp4)[^'"]*)['"]""")
            .findAll(pageText).forEach {
                val u = it.groupValues[1].replace("\\/", "/")
                if (!out.contains(u)) out.add(u)
            }
        Regex("""https?://[^\s"'<>\\]+\.(?:m3u8|mp4)(?:\?[^\s"'<>\\]*)?""")
            .findAll(pageText).forEach {
                val u = it.value.replace("\\/", "/")
                if (!out.contains(u)) out.add(u)
            }
        return out
    }

    /** Emit one direct stream URL as an extractor link. The embed
     *  page is the Referer in BOTH the referer field and the
     *  headers — some hosts check one, some the other. */
    private suspend fun emitDirect(
        url: String,
        referer: String,
        callback: (ExtractorLink) -> Unit
    ) {
        val type = if (url.contains(".m3u8")) ExtractorLinkType.M3U8
        else ExtractorLinkType.VIDEO
        callback.invoke(
            newExtractorLink(
                name,
                "$name Direct",
                url,
                type
            ) {
                this.referer = referer
                this.headers = mapOf("Referer" to referer)
                this.quality = Qualities.Unknown.value
            }
        )
    }

    /** Phone-side dig of one embed page: the raw page, then the
     *  unpacked packed-JS, then direct URLs. Returns how many
     *  links were emitted. */
    private suspend fun scanEmbed(
        embedUrl: String,
        referer: String,
        callback: (ExtractorLink) -> Unit
    ): Int {
        val fetch = fetchDoc(embedUrl, allowSolve = true) ?: return 0
        if (fetch.code != 200) return 0
        var emitted = 0
        val text = fetch.text
        for (u in extractDirect(text)) {
            emitDirect(u, embedUrl, callback)
            emitted++
        }
        if (emitted > 0) return emitted
        val unpacked = unpackPackedJs(text) ?: return 0
        for (u in extractDirect(unpacked)) {
            emitDirect(u, embedUrl, callback)
            emitted++
        }
        return emitted
    }

    /** Relay resolver: the server-side path for embeds the phone
     *  cannot dig (max 3 embeds per loadLinks call, counted by
     *  the caller). */
    private suspend fun resolveViaRelay(
        embedUrl: String,
        referer: String,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val relayUrl = "$relayBase/relay/resolve?url=" +
            java.net.URLEncoder.encode(embedUrl, "UTF-8") +
            "&ref=" + java.net.URLEncoder.encode(referer, "UTF-8")
        val resp = runCatching {
            app.get(relayUrl)
        }.getOrNull() ?: return false
        if (resp.code != 200) return false
        val json = runCatching { JSONObject(resp.text) }.getOrNull() ?: return false
        val url = json.optString("url").ifBlank {
            json.optString("direct")
        }
        if (url.isBlank()) return false
        emitDirect(url, embedUrl, callback)
        return true
    }

    /** The DEBUG source: an UNROUTABLE address (never a playable
     *  test clip — a failed real source falls through to the next
     *  mirror, and a playable debug link would play as if it were
     *  the episode). */
    private suspend fun emitDebug(
        line: String,
        callback: (ExtractorLink) -> Unit
    ) {
        callback.invoke(
            newExtractorLink(
                name,
                "DEBUG $line",
                "https://127.0.0.1/faselhdx-debug.m3u8",
                ExtractorLinkType.M3U8
            ) {
                this.referer = mainUrl
                this.quality = Qualities.Unknown.value
            }
        )
    }
}

/** The result of one fetch: HTTP code, body text, and the path
 *  that produced it (plain / plain+cookie / solved / solved-ret /
 *  challenged / challenged-tv / challenged-cool-Ns / cache). */
private data class FetchResult(
    val code: Int,
    val text: String,
    val via: String
)
