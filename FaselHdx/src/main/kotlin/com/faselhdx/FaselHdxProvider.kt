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
 *  - v3 (2026-12-06): REGRESSION — v2 installed and the addon does
 *    NOT open on the TV or the phone (v1's phone detail page DID
 *    load, page=200); the TV shows "Timed out waiting for 120000
 *    ms". Read the library CloudflareKiller + WebViewResolver source
 *    (recloudstream/cloudstream master, confirmed against the local
 *    stub jar) — the hang mechanism: (a) the WebView Turnstile solve
 *    waits up to the library's 60s timeout for a cf_clearance that
 *    never arrives in a background WebView (the cloud browser did
 *    11 verify-then-reset rounds on this site and never passed), so
 *    ONE challenged fetch can burn 60s; five sequential home
 *    sections burn ~300s, past the app's 120s HTTP timeout — the
 *    home never opens. (b) savedCookies is per-instance and, once a
 *    host entry is set, intercept replays it FOREVER without ever
 *    re-validating the response or re-solving — and
 *    trySolveWithSavedCookies saves ANY CookieManager string
 *    containing "cf_clearance", including a stale one from a partial
 *    attempt — so a bad clearance poisons the instance permanently.
 *    v1's per-provider instance was discarded on provider
 *    recreation (a fresh solve chance); v2's process singleton
 *    keeps the bad state forever. FIX: the killer stays shared but
 *    RECOVERABLE — one instance, discarded (fresh one created) the
 *    moment a solve fails or a replayed clearance answers 403/503,
 *    plus a 60s solve cooldown (plain fetches only) so one stuck
 *    solve cannot poison the home load; every fetch goes through a
 *    bounded OkHttp client (callTimeout 25s, well under the app's
 *    120s) — plain first, the killer only on a real CF challenge,
 *    straight through it when it already holds the host's clearance.
 *    (CI re-trigger: the first v3 run died on a transient JitPack
 *    404 for the gradle plugin POM, before any code compiled.)
 *    The v2 widened collector and the detail-text cache are kept.
 *  - v4 (2026-12-06): DIAGNOSTIC version — no fix guess, per the
 *    panel (duck.ai, 6 models, 2026-12-06) and the v4 probe. On-device
 *    v3 state (user-corrected): NOTHING shows on the TV; the catalog
 *    shows ONLY on the phone, and there the LINKS don't work (tap a
 *    title/play does nothing). The v4 probe found no clean path: the
 *    root page is a landing page with zero listings, every listing
 *    path is challenged (403) or unreachable, and the exact
 *    server-button markup is still unread — so v4 does not encode
 *    another unproven fix. Instead it surfaces the failure: (1) TV
 *    and phone paths are SPLIT — the TV home NEVER opens a WebView
 *    (plain fetch with a saved cookie only) and a failed section
 *    returns a visible DIAGNOSTIC card naming its URL, HTTP code,
 *    path taken and byte count, instead of an empty row; (2) Step 0
 *    diagnostics — a "تشخيص FaselHdx v4" home row (last row) holds
 *    one card per section with device, path taken, code, bytes,
 *    challenge-vs-content, anchor/card/fresh counts and the first
 *    three raw card HTMLs, so the phone itself answers whether
 *    cards carry a real href or are script-driven; (3) load() never
 *    fails silently — a failed detail fetch returns a visible
 *    diagnostic page (URL + code + path taken + bytes) instead of
 *    throwing; (4) session persistence — a solved clearance is
 *    saved (cookie + timestamp + user agent) and sent on every
 *    later plain request, re-solving once on a 403 and retrying
 *    once. The panel's split is recorded honestly: two models
 *    refused challenge-bypass steps and one model's plan contained
 *    errors (a chain it claimed missing already exists here; a
 *    manifest/activity change that does not apply to a plugin; a
 *    concurrency primitive this repo forbids; a fabricated
 *    challenge token that cannot work) — none of those are used.
 *    The loadLinks DEBUG gains dev=/ck=/load= markers. The user
 *    reads v4 by screenshotting the home diagnostic row (TV and
 *    phone) and tapping a title to screenshot what appears (real
 *    detail page vs diagnostic page).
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
        // v3 — ONE RECOVERABLE CloudflareKiller per app process.
        // The library's killer keeps cf_clearance in a per-instance
        // in-memory map and, once a host entry is set, replays it
        // FOREVER without re-validating or re-solving — so a stale
        // clearance poisons the instance permanently, and a solve
        // that never completes (Turnstile in a background WebView)
        // burns up to the library's 60s per challenged fetch. v2's
        // plain companion singleton therefore stayed stuck; v3
        // discards it the moment a solve fails or a replayed
        // clearance answers 403/503, so the next attempt creates a
        // FRESH one — recoverability, not a fresh killer per request
        // (no solve storm: a failed solve also starts a 60s
        // cooldown during which fetches go plain-only).
        private val killerLock = Any()
        @Volatile private var killer: CloudflareKiller? = null
        @Volatile private var killerClient: okhttp3.OkHttpClient? = null
        @Volatile private var solveBlockedUntilMs: Long = 0L

        // Hard bound per fetch, well under the app's 120s HTTP
        // timeout: one solve attempt may never hang a request.
        private const val FETCH_TIMEOUT_SEC = 25L
        // After a failed solve, no new solve for 60s.
        private const val SOLVE_COOLDOWN_MS = 60_000L

        private val plainClient: okhttp3.OkHttpClient by lazy {
            okhttp3.OkHttpClient.Builder()
                .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(FETCH_TIMEOUT_SEC, java.util.concurrent.TimeUnit.SECONDS)
                .callTimeout(FETCH_TIMEOUT_SEC, java.util.concurrent.TimeUnit.SECONDS)
                .build()
        }

        private fun getKillerClient(): okhttp3.OkHttpClient {
            var c = killerClient
            if (c == null) {
                synchronized(killerLock) {
                    c = killerClient ?: run {
                        val k = CloudflareKiller()
                        killer = k
                        okhttp3.OkHttpClient.Builder()
                            .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                            .readTimeout(FETCH_TIMEOUT_SEC, java.util.concurrent.TimeUnit.SECONDS)
                            .callTimeout(FETCH_TIMEOUT_SEC, java.util.concurrent.TimeUnit.SECONDS)
                            .addInterceptor(k)
                            .build()
                            .also { killerClient = it }
                    }
                }
            }
            return c!!
        }

        /** Discard the current killer (and its client) so the next
         *  attempt creates a FRESH one. */
        private fun resetKiller() {
            synchronized(killerLock) {
                killer = null
                killerClient = null
            }
        }

        /** A solve failed: discard the killer and start the cooldown. */
        private fun noteSolveFailed() {
            resetKiller()
            solveBlockedUntilMs = System.currentTimeMillis() + SOLVE_COOLDOWN_MS
        }

        // ---------- v4: device split + Step 0 diagnostics ----------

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

        /** One home section's Step 0 record: what the fetch
         *  returned and what the parser found in it. */
        private data class SectionDiag(
            val section: String,
            val url: String,
            val code: Int,
            val via: String,
            val bytes: Int,
            val challenge: Boolean,
            val anchors: Int,
            val cards: Int,
            val fresh: Int,
            val samples: List<String>
        )

        private val diagLock = Any()
        private val sectionDiags = LinkedHashMap<String, SectionDiag>()
        private var lastLoadUrl: String? = null
        private var lastLoadOk: Boolean = false
        private var lastLoadLine: String = ""

        private fun recordSection(d: SectionDiag) {
            synchronized(diagLock) { sectionDiags[d.section] = d }
        }

        private fun recordLoad(url: String, ok: Boolean, line: String) {
            synchronized(diagLock) {
                lastLoadUrl = url
                lastLoadOk = ok
                lastLoadLine = line
            }
        }

        // ---------- v4: session persistence (phone) ----------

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

        private fun clearPersistedCookie() {
            runCatching {
                prefs()?.edit()?.remove("cf_cookie")?.remove("cf_cookie_ts")
                    ?.remove("cf_cookie_ua")?.apply()
            }
        }

        /** The clearance the current killer holds for this host,
         *  as one Cookie header value — the proven repo pattern
         *  (Wecima2 / Cima4y poster headers). */
        private fun killerCookieHeader(host: String): String? {
            val cookies = killer?.savedCookies?.get(host) ?: return null
            if (cookies.isEmpty()) return null
            return cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        /** Short session state for the DEBUG lines: persisted
         *  cookie present, cooldown active, killer holds a
         *  clearance for the site host. */
        private fun sessionState(): String {
            val ck = if (persistedCookie() != null) "persisted" else "none"
            val cool = if (System.currentTimeMillis() < solveBlockedUntilMs) "cool" else "open"
            val kl = if (killer?.savedCookies?.containsKey("www.faselhd.cc") == true) "held" else "none"
            return "ck=$ck cool=$cool killer=$kl"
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
    }

    // Detail page cache (v2): load() and loadLinks() used to fetch the
    // SAME detail page twice; the second fetch reuses the text here
    // (keyed by URL) so opening a title costs one fetch, not two.
    private var cachedDetailUrl: String? = null
    private var cachedDetailText: String? = null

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

    // ---------- bounded fetch (v3) ----------

    /** One fetch result. `via` names the path taken, for the DEBUG
     *  line: plain (no challenge), cookie (killer replayed a saved
     *  clearance), solved (one bounded solve), stale (replayed
     *  clearance answered 403/503), cool (solve cooldown, plain
     *  only). */
    private data class FetchResult(val code: Int, val text: String?, val via: String)

    /** A single bounded OkHttp call (25s wall clock, including any
     *  WebView solve inside the interceptor). Blocking execute, the
     *  same pattern Wecima2 uses for its search client. `cookie`
     *  is a saved clearance, sent only on the plain client — the
     *  killer client replays its own saved cookies through its
     *  interceptor, so sending one there too would double it. */
    private fun rawFetch(
        client: okhttp3.OkHttpClient,
        url: String,
        referer: String?,
        cookie: String? = null
    ): FetchResult {
        val req = okhttp3.Request.Builder()
            .url(url)
            .apply {
                browserHeaders.forEach { (k, v) -> header(k, v) }
                if (referer != null) header("Referer", referer)
                if (cookie != null) header("Cookie", cookie)
            }
            .build()
        client.newCall(req).execute().use { res ->
            return FetchResult(res.code, res.body?.string(), "")
        }
    }

    private fun isCfChallenge(code: Int, text: String?): Boolean {
        if (code != 403 && code != 503) return false
        val t = text.orEmpty()
        return t.contains("Just a moment", ignoreCase = true) ||
            t.contains("challenges.cloudflare.com", ignoreCase = true) ||
            t.contains("cf-chl", ignoreCase = true) ||
            t.contains("Attention Required", ignoreCase = true) ||
            t.contains("cf_clearance", ignoreCase = true)
    }

    /**
     * v4 — EVERY site fetch goes through here.
     *  TV (allowSolve = false): plain fetch only, with the saved
     *  clearance when one is fresh — the WebView is NEVER opened
     *  from the TV home. A failure is returned as-is (code +
     *  path taken) so the caller can show it, never a hang.
     *  Phone (allowSolve = true):
     *   1. The killer already holds this host's clearance:
     *      replay it straight through. A 200 persists the
     *      clearance for later requests; a 403/503 means it went
     *      stale — the killer is discarded and ONE fresh solve
     *      is attempted (re-solve once on a 403, then retry
     *      once).
     *   2. Solve cooldown: plain fetch only, with the saved
     *      clearance when fresh.
     *   3. Plain first with the saved clearance: a 200 with it
     *      returns via "persisted" (no solve spent); a 200
     *      without one returns via "plain".
     *   4. Only a real CF challenge triggers ONE bounded (25s)
     *      solve attempt; a 200 persists the new clearance.
     *  A failed solve discards the killer and starts the
     *  cooldown; the caller gets null and fails fast instead of
     *  hanging. Returns null only on a transport error/timeout
     *  or a failed solve; any HTTP answer is returned.
     */
    private fun fetchPage(
        url: String,
        referer: String? = null,
        allowSolve: Boolean = true
    ): FetchResult? {
        val host = runCatching { java.net.URI(url).host }.getOrNull()
        val saved = persistedCookie()

        // TV: no WebView, ever. Plain (with the saved clearance
        // when fresh) or nothing.
        if (!allowSolve) {
            val r = runCatching {
                rawFetch(plainClient, url, referer, saved)
            }.getOrNull() ?: return null
            return r.copy(via = if (saved != null) "tv-persisted" else "tv-plain")
        }

        val k = killer
        if (host != null && k != null && k.savedCookies.containsKey(host)) {
            val r = runCatching { rawFetch(getKillerClient(), url, referer) }.getOrNull()
            if (r == null) {
                noteSolveFailed()
                return null
            }
            if (r.code == 200) {
                killerCookieHeader(host)?.let { persistCookie(it) }
                return r.copy(via = "cookie")
            }
            if (r.code == 403 || r.code == 503) {
                // Stale clearance: discard it AND the saved one,
                // then ONE fresh solve (re-solve once, retry once).
                resetKiller()
                clearPersistedCookie()
                val fresh = runCatching {
                    rawFetch(getKillerClient(), url, referer)
                }.getOrNull()
                if (fresh?.code == 200) {
                    killerCookieHeader(host)?.let { persistCookie(it) }
                    return fresh.copy(via = "solved")
                }
                noteSolveFailed()
                return null
            }
            return r.copy(via = "cookie")
        }
        if (System.currentTimeMillis() < solveBlockedUntilMs) {
            val r = runCatching {
                rawFetch(plainClient, url, referer, saved)
            }.getOrNull() ?: return null
            return r.copy(via = if (saved != null) "cool-persisted" else "cool")
        }
        val plain = runCatching {
            rawFetch(plainClient, url, referer, saved)
        }.getOrNull() ?: return null
        if (plain.code == 200) {
            return plain.copy(via = if (saved != null) "persisted" else "plain")
        }
        if (!isCfChallenge(plain.code, plain.text)) return plain.copy(via = "plain")
        val solved = runCatching { rawFetch(getKillerClient(), url, referer) }.getOrNull()
        if (solved?.code == 200) {
            if (host != null) killerCookieHeader(host)?.let { persistCookie(it) }
            return solved.copy(via = "solved")
        }
        noteSolveFailed()
        return null
    }

    // Sections mirror the site's own list pages.
    override val mainPage = mainPageOf(
        "$mainUrl/main" to "أحدث الإضافات",
        "$mainUrl/movies" to "الأفلام",
        "$mainUrl/series" to "المسلسلات",
        "$mainUrl/episodes" to "الحلقات",
        "$mainUrl/anime" to "الأنمي",
        // v4 — diagnostic row, LAST: no fetch, its cards are built
        // from the Step 0 records the five sections above left
        // behind (sequential home, so it runs after them).
        "$mainUrl/diag" to "تشخيص FaselHdx v4",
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

    // ---------- v4: diagnostic cards ----------

    /** Encodes a full diagnostic line into a card URL. load()
     *  intercepts the faselhdx://diag scheme and renders it as a
     *  diagnostic page — the URL is never fetched. */
    private fun diagUrl(fullLine: String): String {
        return "faselhdx://diag?d=" +
            java.net.URLEncoder.encode(fullLine, "UTF-8")
    }

    /** One diagnostic card: a compact title the user can read on
     *  the home screen; the full line rides in the URL and is
     *  shown by load() when the card is tapped. */
    private fun diagCard(title: String, fullLine: String): SearchResponse {
        return newMovieSearchResponse(title, diagUrl(fullLine), TvType.Movie) {
            this.posterUrl = null
        }
    }

    /** The first three raw card anchors of a listing page, each
     *  truncated: the panel's href check — do the cards carry a
     *  real href, or are they script-driven with no anchor for
     *  the parser to find? */
    private fun firstCardSamples(document: Document): List<String> {
        val out = ArrayList<String>()
        document.select("a[href]").forEach { a ->
            if (out.size >= 3) return@forEach
            val raw = a.attr("href").trim()
            if (raw.isBlank()) return@forEach
            val fixed = fixUrl(raw)
            val isDetail = fixed.contains("/movies/") || fixed.contains("/series/") ||
                fixed.contains("/episodes/") || fixed.contains("/anime/")
            if (!isDetail || fixed.contains("#")) return@forEach
            val html = a.outerHtml().replace(Regex("""\s+"""), " ").trim()
            out += html.take(100)
        }
        return out
    }

    /** The compact Step 0 line for one section (home card title)
     *  and the full line (diagnostic page body). */
    private fun sectionDiagLines(d: SectionDiag): Pair<String, String> {
        val short = "DIAG v4 | $devTag | ${d.section} | ${d.code} ${d.via} | ${d.bytes}B | a${d.anchors} c${d.cards} f${d.fresh}"
        val full = "$short || url=${d.url} || challenge=${d.challenge} || ${sessionState()} || samples=${d.samples.joinToString(" ~ ")}"
        return short to full
    }

    /** Cards for the diagnostic home row: one per attempted
     *  section (full Step 0 line), one session card, and the last
     *  load() outcome when one exists. */
    private fun buildDiagSectionCards(): List<SearchResponse> {
        val diags: List<SectionDiag>
        val loadLine: String
        synchronized(diagLock) {
            diags = sectionDiags.values.toList()
            loadLine = lastLoadLine
        }
        if (diags.isEmpty() && loadLine.isBlank()) {
            return listOf(
                diagCard(
                    "DIAG v4 | $devTag | no data yet",
                    "DIAG v4 | $devTag | no section fetched yet — open the home rows first, then return here. || ${sessionState()}"
                )
            )
        }
        val out = ArrayList<SearchResponse>()
        for (d in diags) {
            val (short, full) = sectionDiagLines(d)
            out += diagCard(short, full)
        }
        out += diagCard(
            "DIAG v4 | $devTag | session | ${sessionState()}",
            "DIAG v4 | $devTag | session || ${sessionState()} || killer-held=${killer?.savedCookies?.containsKey("www.faselhd.cc") == true}"
        )
        if (loadLine.isNotBlank()) {
            out += diagCard(loadLine.take(120), loadLine)
        }
        return out
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        // v4 — diagnostic row: no fetch, cards from the Step 0 store.
        if (request.data.endsWith("/diag")) {
            return newHomePageResponse(
                request.name, buildDiagSectionCards(), hasNext = false
            )
        }
        // WordPress pagination: /movies/page/2/ (verified live).
        val base = request.data.trimEnd('/')
        val url = if (page <= 1) request.data else "$base/page/$page/"
        // v4 — the TV home NEVER opens a WebView; the phone path
        // solves once and reuses the saved clearance. A failed
        // section returns a VISIBLE diagnostic card, never an
        // empty row.
        val fetched = fetchPage(url, allowSolve = !isTv)
        val code = fetched?.code ?: 0
        val via = fetched?.via ?: "none"
        val bytes = fetched?.text?.length ?: 0
        val text = fetched?.takeIf { it.code == 200 }?.text
        if (text == null) {
            val challenge = fetched?.text?.let { isChallengeText(it) } ?: false
            val d = SectionDiag(
                request.name, url, code, via, bytes, challenge, 0, 0, 0, emptyList()
            )
            recordSection(d)
            val (short, full) = sectionDiagLines(d)
            return newHomePageResponse(
                request.name, listOf(diagCard(short, full)), hasNext = false
            )
        }
        val document = Jsoup.parse(text, url)
        val samples = firstCardSamples(document)
        val anchors = document.select("a[href]").count { a ->
            val raw = a.attr("href").trim()
            if (raw.isBlank()) return@count false
            val href = fixUrl(raw)
            (href.contains("/movies/") || href.contains("/series/") ||
                href.contains("/episodes/") || href.contains("/anime/")) &&
                !href.contains("#")
        }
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
        recordSection(
            SectionDiag(
                request.name, url, code, via, bytes,
                isChallengeText(text), anchors, items.size, fresh.size, samples
            )
        )
        return newHomePageResponse(request.name, fresh, hasNext = fresh.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val url = mainUrl + "/?s=" + java.net.URLEncoder.encode(query, "UTF-8")
        val text = fetchPage(url)?.takeIf { it.code == 200 }?.text ?: return emptyList()
        return Jsoup.parse(text, url).parseCards()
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
        // v4 — a diagnostic card tap: render its full line as a
        // diagnostic page. Never fetched, never throws.
        if (url.startsWith("faselhdx://diag")) {
            val full = runCatching {
                java.net.URLDecoder.decode(
                    url.substringAfter("faselhdx://diag?d=", ""), "UTF-8"
                )
            }.getOrNull().orEmpty()
            val short = full.substringBefore(" || ").ifBlank { "تشخيص FaselHdx v4" }
            return newMovieLoadResponse(short, url, TvType.Movie, url) {
                this.plot = full.ifBlank { "لا توجد بيانات تشخيصية." }
            }
        }
        // v2 — cache the detail text so loadLinks() reuses it instead
        // of fetching the same page a second time. v3 — bounded fetch.
        // v4 — a failed detail fetch returns a VISIBLE diagnostic
        // page instead of a silent throw: the tap must always
        // produce an outcome the user can see and screenshot.
        val fetched = fetchPage(url)
        val code = fetched?.code ?: 0
        val via = fetched?.via ?: "none"
        val bytes = fetched?.text?.length ?: 0
        val rawText = fetched?.takeIf { it.code == 200 }?.text
        if (rawText == null) {
            val line = "DIAG v4 | load failed | dev=$devTag | url=$url | code=$code via=$via bytes=$bytes | ${sessionState()}"
            recordLoad(url, false, line)
            return newMovieLoadResponse(
                "تشخيص: تعذر فتح التفاصيل ($code $via)", url, TvType.Movie, url
            ) {
                this.plot = line
            }
        }
        cachedDetailUrl = url
        cachedDetailText = rawText
        val document = Jsoup.parse(rawText, url)
        val rawTitle = document.selectFirst("meta[property=\"og:title\"]")?.attr("content")
            ?: document.title()
        val title = cleanTitle(rawTitle)
        if (title.isBlank()) {
            val line = "DIAG v4 | load no-title | dev=$devTag | url=$url | code=$code via=$via bytes=$bytes"
            recordLoad(url, false, line)
            return newMovieLoadResponse(
                "تشخيص: الصفحة بلا عنوان ($code $via)", url, TvType.Movie, url
            ) {
                this.plot = line
            }
        }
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

        recordLoad(
            url, true,
            "DIAG v4 | load ok | dev=$devTag | url=$url | code=$code via=$via bytes=$bytes | title=$title | episodes=${episodes.size}"
        )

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
        val text = fetchPage(embed, data)?.takeIf { it.code == 200 }?.text ?: return false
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
        // v4 — a diagnostic page has no playback; show its DEBUG
        // line instead of fetching a non-URL.
        if (data.startsWith("faselhdx://diag")) {
            emitDebug(
                listOf(
                    "dev=$devTag",
                    "diag-page",
                    "no-playback",
                    sessionState()
                ),
                callback
            )
            return true
        }
        val diag = mutableListOf<String>()
        diag += "dev=$devTag"
        diag += sessionState()
        // Did load() run for this exact URL, and did it succeed?
        // (Answers whether the tap reached load() at all.)
        val loadState = synchronized(diagLock) {
            if (data == lastLoadUrl) {
                if (lastLoadOk) "ok" else "fail"
            } else "miss"
        }
        diag += "load=$loadState"
        // v2 — reuse the detail text load() already fetched (same URL);
        // fetch only when the cache misses (e.g. a direct play tap).
        val pageText: String?
        val pageCode: Int
        if (data == cachedDetailUrl && cachedDetailText != null) {
            pageText = cachedDetailText
            pageCode = 200
            diag += "cache=hit"
        } else {
            val fetched = fetchPage(data, mainUrl)
            pageCode = fetched?.code ?: 0
            pageText = fetched?.text
            if (pageCode == 200 && pageText != null) {
                cachedDetailUrl = data
                cachedDetailText = pageText
            }
            diag += "cache=miss"
            if (fetched != null) diag += "cf=${fetched.via}"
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
                    "DEBUG FaselHdx v4 | " + diag.joinToString(" | "),
                    "https://127.0.0.1/faselhdx-debug.m3u8",
                    ExtractorLinkType.M3U8
                ) {
                    this.quality = Qualities.Unknown.value
                }
            )
        }
    }
}
