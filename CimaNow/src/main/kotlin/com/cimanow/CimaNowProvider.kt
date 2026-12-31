package com.cimanow

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.CommonActivity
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
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/**
 * CimaNow v9 (2026-12-31): cimanow.cc (سيما ناو), built to the
 * Brestj/MovizLand/HotCima/Elif standing spec after the third-party
 * cimanow addon crashed on the user's CloudStream 4.9.0+ with a
 * NoSuchMethodError on the Episode constructor. This build uses only
 * helper constructors (newEpisode / new*SearchResponse /
 * newExtractorLink), never a direct Episode(...) call.
 *
 * Site: WordPress, theme "Cima Now New". Landing / is marketing;
 * catalog at /الاحدث/ (1628 pages), /الاكثر-مشاهدة/, /category/<slug>/.
 * Sandbox is Cloudflare-walled on HTML (403 challenge; sitemaps pass),
 * so structure was mapped via sitemap census (121 categories) + text
 * crawler + studied reference code (kemo1111 MyPrivateCinema CimaNow
 * parser/watch, verified by its author 2026-11-28; Arabico's shipped
 * CimaNow artifact is actually Braflix, ImZaw source is an old shape
 * with the crashing constructor — neither copied). Home ships every
 * presented section: latest, most-watched, Ramadan 2026-2017, series
 * and film mains, programs, kids, plays, concerts, complete seasons,
 * series/program year shelves, release years 2026-2010, diagnostic
 * row last. Excluded: غير مصنف, news, per-title tags, Quality terms,
 * actor/director/writer archives, assemblies (no archive page),
 * parent categories (union duplicates), release years before 2010.
 * Grid cards only (div.owl-body > a): the featured slider repeats
 * identically on every category/search page, proven page 1 vs 2.
 * All pages sideways (cursor + seen sets + fetch-ahead, hasNext from
 * pager only; past-end = landing fallback, zero cards, lane ends),
 * one poster per series home + search, complete episodes (hub list +
 * sibling-hub/search merge, dedup season/episode/variant), full paged
 * search, Trailer v4, unroutable DEBUG with stage + per-host trail.
 *
 * Playback chain (studied, NOT byte-proven from the sandbox): detail
 * watch button is a freex2line shortlink whose base64 decodes to
 * <detail>/watching/; the watching page needs a token from a Turnstile
 * gate and is served encrypted (legacy XOR / AtobConfig formats);
 * decrypted page lists servers ul#watch li[data-index][data-id];
 * each server resolves via core.php?action=switch to an iframe embed
 * (upns/uqload/filemoon/ok/vk classes), then dig-first + extractor +
 * relay last. v1 tries automatic stages only and names the failing
 * stage in DEBUG (freex/watch/dec/sw); if the token gate blocks on
 * device, that screenshot decides the next step. Home safety (Elif
 * v2 lesson): plain 10 s, ONE bounded solve per call, cooldown on any
 * solver failure, Throwable isolation, DIAG card on any empty first
 * page, diagnostic row, load() diagnostic page instead of throwing.
 * Home can never return nothing.
 *
 * v2 (2026-12-31): black screen on device. Proven arithmetic defect:
 * Elif v2 per-section bounds were copied onto 141 sequential sections
 * without rescaling (first row up to ~110 s with solve + fetch-ahead;
 * challenged-network full home tens of minutes). v2 caps first paint:
 * home page-1 plain-only 6 s, no solve on the first two rows, ONE
 * deferred solve from the third row per 10 min, per-section elapsed
 * budget, and a circuit breaker (5 consecutive network failures ->
 * remaining rows instant DIAG) so a challenged/blackhole network
 * still paints visible rows within seconds.
 *
 * v3 (2026-12-31): episodes/seasons not grouped under one poster for
 * ANY content type (series, programs, shows; films stay films).
 * Proven mechanism from fixture + crawler + sitemap census (49,900
 * posts, 2,210 hubs): card titles are the BARE series name (episode
 * number lives in li[aria-label=episode] as spaceless الحلقةNN,
 * season/variant in tabs), so the v2 title-marker core returned null
 * and search/recommendations repeated one poster per episode (search
 * الكبير اوى: 93 raw cards). Worse, episode-number extraction required
 * الحلقة + space in text or الحلقة-N in the slug, but 9,377 episode
 * posts use compact جN-حN slugs (all of الكبير اوي ج6/ج7/ج8, بيت بابا
 * ج2, سندس ج2/ج3, Beast Games) — collection found zero episodes and
 * load() on the hub fell back to a Movie (his screenshot: مسلسل
 * الكبير اوى ج6 opened as فيلم). v3: parseCards collapses every
 * series-shaped card (episode li / hub URL / series category) by
 * stripped-title key on every surface, preferring the hub URL as the
 * poster target; episode extraction accepts spaceless الحلقةNN,
 * compact -حN slugs and ordinal words; season also from slug جN;
 * sibling hubs discovered from raw anchors (hub season tabs + search
 * pages), never from collapsed cards; a series-shaped load with zero
 * collected episodes returns a TvSeries with a diagnostic plot note,
 * never a mislabeled Movie. Simulated: الكبير اوي 90 episodes
 * {6:30, 7:30, 8:30} one poster, بيت بابا 49 {1:25, 2:24}, سندس 80
 * {1:30, 2:25, 3:25}, Beast Games (program) 30 {1:10, 2:10, 3:10},
 * عروق الملح 6 S1, films stay Movie.
 *
 * v4 (2026-12-31): collection incomplete (season 8 eps 14-30 only):
 * the search pager uses &page=N, the merge asked &paged=N and got
 * the landing fallback, ending after page 1. v4 fixed the parameter,
 * bound 16 pages / 75 s deadline, plot names collected count.
 *
 * v5 (2026-12-31): complete but slow; Mohamed ordered a rebuild to
 * Brestj lightness. Profile: load() merge was up to 16 sequential
 * search pages + 8 sequential sibling hubs; home fetch-ahead up to
 * 4 fetches per row across 141 sequential rows; loadLinks serial
 * switch fetches (solve allowed per server) + serial digs; trailer
 * fetch unbounded; no caching. v5: hub-first collection with
 * expected-count early exit («الموسم N (X حلقة)»), search merge
 * pages and sibling hubs fetched in parallel (bounded executor +
 * raw HttpURLConnection, no coroutines), merge deadline 30 s,
 * session caches (page text 5 min, collected series 30 min so
 * reopening is instant), home fetch-ahead capped 2/3 with 8 s
 * first-page budget, parallel switch + dig in loadLinks with
 * tighter deadlines, trailer fetch capped 5 s. Completeness and
 * grouping unchanged.
 *
 * v6 (2026-12-31): v5 still slow on device, and entering الكبير
 * اوى from the Ramadan section showed one season eps 13-30 only.
 * Investigation proved the Ramadan entry is not special (card =
 * ج8 hub, expected set complete); the 18-episode shape needs one
 * gate zeroing search pages 2-6: (1) merge deadline set BEFORE
 * page 1, a Cloudflare solve burning up to 70 s ate the whole
 * 30 s merge budget; (2) a challenged parallel batch was dropped
 * silently with no retry; (3) parallelSiteFetch awaited futures
 * in order, one hung fetch discarded completed batch-mates;
 * (4) pager max regex on raw text vs WP &#038;page= escaping;
 * (5) partial collections and landing text were cached and
 * re-served. Panel consensus (duck.ai) applied where it fits:
 * parallelism capped at 4, progressive loadLinks emission with
 * an 8 s per-server dig budget, never cache errors/empty/landing,
 * session reuse kept, servers deferred until play. Sections stay
 * 141 per Mohamed's standing order. Fixes: merge deadline starts
 * after page 1; failed batch pages retried sequentially through
 * fetchSite; completed futures harvested first; pager read from
 * DOM anchors; series cached only when complete or cleanly
 * exhausted; canonical hierarchical category URLs (sitemap
 * census: 27 categories, incl. all Ramadan years) so home rows
 * skip one redirect round trip each.
 *
 * v7 (2026-12-31): home loads ONE section, the rest all DIAG cards
 * (Mohamed: «يحمل قسم واح فقط الباقي كله تشخيص», phone). Code
 * arithmetic indicts five gates: (1) a landing-fallback 200 was
 * accepted as fetch success, so soft-blocked rows parsed zero cards
 * and never triggered a solve; (2) ONE deferred home solve per
 * 10 min (homeSolveMarkedMs) poisoned every later row once the
 * single attempt was spent, even when the harvested clearance was
 * not reusable by raw plain fetches; (3) the circuit breaker
 * condemned all remaining rows to instant DIAG for 120 s with no
 * recovery probe, and re-armed on the first probe failure;
 * (4) a 403/503 without known challenge markers returned as
 * http-error with no solve attempt; (5) section DIAG cards pointed
 * at /home/ (the landing fallback itself), so tapping one showed
 * "no title (landing fallback?)" instead of the section record.
 * v7 recovery, Brestj-light: landing fallback is a challenge
 * everywhere (home, detail, search, merge); 403/503/429 always
 * solve-eligible; first row plain-only for first paint, recovery
 * solve from row 2, globally bounded by the 60 s failure cooldown
 * only (no 10-min mark); solved mode reuses the killer clearance
 * path when plain+cookie still challenges; plain responses feed a
 * cookie jar sent on every plain fetch; breaker removed — every
 * row plain-fetches and can recover, consecutive-failure count
 * resets on any success, no negative caching; fetch-ahead only
 * when a page parsed cards but all were duplicates (fewer
 * requests, panel consensus); section DIAG cards open their own
 * record. Sections stay 141.
 *
 * v8 (2026-12-31): Mohamed verdict on v7 «نفس الوضع» (rows still
 * diagnostic on his phone), then ordered the home lightened:
 * «خفف الأقسام اجعل أقسام المضافة حديثة والأكثر مشاهدة والأفلام
 * الأجنبية والتركية المدبلج عربي واقسام رمضان» + «والأفلام عربية».
 * This reverses the all-sections spec FOR CimaNow by his word.
 * Home is now ONLY: أحدث الإضافات, الأكثر مشاهدة, أفلام أجنبية,
 * أفلام عربية, مسلسلات تركية مدبلجة (the census shows no single
 * Turkish-dubbed category, only year shelves 2021-2017, shipped
 * as presented), مسلسلات رمضان 2026-2017, diagnostic row last —
 * 19 content rows instead of 140. With few rows each can afford
 * stronger recovery: solve allowed from row 1 (phone; TV stays
 * plain-only), killer-first once plain is proven landing/
 * challenged in the session, solve failure cooldown 60 s only,
 * longer per-row budget. First paint stays fast on a healthy
 * network (plain first, 6 s); a challenged first row pays one
 * bounded solve instead of painting a DIAG card.
 *
 * v9 (2026-12-31): v8 on device still challenged — section DIAG
 * أفلام أجنبية code=403 bytes=6109 state=CF-challenge
 * via=challenged-cool title=Just a moment... and detail عروق
 * الملح الحلقة 6 code=403 via=challenged-cool (phone). The
 * background solve itself fails for this site on his network,
 * while the Wecima2 interceptor pattern is proven on his phone.
 * Diff vs Wecima2: Wecima2 uses ONE lazy killer for the process
 * lifetime (never reset), interceptor on EVERY fetch (passthrough
 * unless 403/503, so the first challenged response is solved with
 * fresh state), no explicit timeout (host default), simple desktop
 * headers + Referer, and a homepage warm-up through the killer.
 * v8 instead plain-fetched first (repeated raw hits can escalate
 * the challenge), reset the killer on every failure (discarding
 * savedCookies), capped the solve at 45 s, and sent a mobile UA
 * with sec-ch-ua client hints. Mirrors probed live 2026-12-31:
 * cimanow.net/.tv/.online/www 301 to cimanow.cc (same CF zone),
 * .live/.me/.info leave to other sites, .site is a parked 402 —
 * no weaker mirror. Render relay egress also challenged
 * (/relay/resolve on cimanow.cc -> diag code 403) — no catalog
 * proxy route. v9 layers routes: (1) manual-pass harvest — the
 * settings gear opens the site in a foreground WebView, Mohamed
 * passes the check once, «تم — احفظ الجلسة» saves cf_clearance +
 * the WebView's exact UA (clearance is UA+IP bound); plain fetches
 * then reuse both (via=manual). (2) Wecima2-aligned automatic:
 * persistent killer, interceptor-first site fetches, host-default
 * timeout, simple desktop headers + Referer, homepage warm-up
 * (via=killer). (3) plain fallback (via=plain). DIAG via= names
 * the route that served or failed (challenged-manual /
 * challenged-cool). Home stays lightened per his order.
 *
 * v10 (2026-12-31): Mohamed: problem persists; ordered study of
 * the Arabic-repo addon and fixing our defects. Shipped-artifact
 * study (evidence/v10): mehdigm4life/mehdigm-stream CimaNow v12
 * status 1, pushed 2026-12-31, 272,732 B, manifest 12 — dex has
 * NO CloudflareKiller at all. Its catalog route: direct fetch
 * with the device native WebView UA everywhere, WebKit
 * CookieManager synced both ways, Referer /home/; on 403 the
 * direct exit is marked blocked 5 min and a free SOCKS5 proxy
 * pool is harvested from public feeds, probed against the flat
 * category page (must contain pagination), then used sticky.
 * OmarC v11 status 0 and ramailo v32 status 2 confirm the
 * CookieManager + /home/ Referer shapes; Arabico v9 status 2
 * shipped artifact is still Braflix manifest -1; kemo v5
 * status 1 uses CfSession WebView; re-3arabi/Abu-Repo ship no
 * CimaNow. OUR DEFECTS named from the diff: (1) desktop UA on
 * site/killer fetches while the killer WebView solves as the
 * native UA, and a persisted killer cookie was replayed under
 * the desktop UA (clearance is UA-bound); (2) WebKit
 * CookieManager never read, so any clearance already in the
 * WebView jar was invisible; (3) Referer / instead of /home/;
 * (4) no alternate exit — challenged IP + failed background
 * solve meant cooldown DIAG forever; (5) killer-first + warm-up
 * extra challenged hits on every row; (6) hierarchical category
 * URLs instead of the flat shape every working addon uses.
 * v10 merges the proven mechanism without its unsafe parts:
 * native UA everywhere, CookieManager sync, /home/ Referer,
 * flat categories, direct first, then sticky SOCKS5 pool
 * (probed, TLS verification left ON — the studied addon
 * disables it, we do not — and no site cookies sent via proxy),
 * then killer, manual harvest kept first. via=direct/proxy/
 * killer/manual names the route.
 * v11 (2026-12-31): v10 still failing on device; Mohamed ordered
 * full latitude («احذف رتب أسأل اعمل اختبارات المهم اعطني نتيجة
 * ممتاز»). Defects named from code arithmetic: no overall fetch
 * deadline (worst first row far past host patience), transport
 * divergence from the studied addon (HttpURLConnection vs their
 * OkHttp), narrow SOCKS5-only probe pool, 5-min direct block
 * stranding rows, native-UA fallback cached forever, gear harvest
 * refusing passes without cf_clearance, background killer solve
 * proven failing. Live-probed routes: HTML/wp-json/graphql/
 * mirrors/relay/reader/translate/archive all walled or stale;
 * sitemaps pass (titles only); RSS /feed/?category_name=<slug>
 * PASSES with real catalog items for every lightened section
 * (10/page, paged) — feed catalog fallback. v11 layers: manual
 * (gear fixed) -> direct OkHttp -> probed sticky SOCKS5+HTTP
 * exit pool (port-ranked, deadline-bounded) -> visible WebView
 * render (alpha 0 pass-through, chrome-compatible UA, JS-fetch
 * session after pass) -> killer (deadline-capped) -> feed
 * fallback -> DIAG via= naming the route. Hard deadline per
 * fetchSite call; TLS verification stays ON.
 *
 * v12 (2026-12-31): v11 partial on device — الأكثر مشاهدة real
 * posters, أفلام أجنبية/عربية grey feed cards, render overlay
 * text bleeding through («لا جديد نفس المشكلة»). Divergence:
 * solve/render was allowed only on home call 1, so once the
 * render session hit the site anti-VPN warning (not in the
 * challenge markers, parsed zero cards) later rows had no
 * fresh render/killer attempt and fell to poster-less feed.
 * v12: solve/render allowed on every home row (cooldowns and
 * hard deadlines still bound burns), anti-VPN warning is a
 * challenge marker, zero-card 200 retries once without
 * advancing the cursor, render container alpha=0 with images
 * off (no bleed), render JS fetches paced, and feed cards get
 * keyless IMDb-suggestion posters (exact title + year match,
 * m.media-amazon.com) so the feed fallback is never grey.
 */
class CimaNowProvider : MainAPI() {
    override var mainUrl = "https://cimanow.cc"
    override var name = "CimaNow"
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

        /** Per-section home diagnostic record (Brestj v19 pattern). */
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
        fun hasManualCookie(): Boolean = manualCookie() != null
        private const val SOLVE_COOLDOWN_MS = 60_000L
        // v8 home budget (19 content rows, lightened per Mohamed):
        // plain first 6 s, recovery solve from row 1 on phone.
        private const val HOME_PLAIN_TIMEOUT_SEC = 6L
        private const val HOME_SECTION_BUDGET_MS = 20_000L
        // v11: home solve/render burn only on the first row;
        // later rows reuse the proven route or feed fallback.
        private const val HOME_SOLVE_MIN_CALL = 1
        // v7: no 10-min solve mark, no circuit breaker. Solve
        // attempts are bounded only by the 60 s failure cooldown;
        // every row plain-fetches so recovery is always possible.
        @Volatile var homeCalls: Int = 0
        @Volatile var homeLastCallMs: Long = 0L
        @Volatile var homeFirstCallMs: Long = 0L
        @Volatile var homeConsecFail: Int = 0
        @Volatile var solvedModeUntilMs: Long = 0L
        @Volatile var plainBypassUntilMs: Long = 0L
        @Volatile var plainChallengeStreak: Int = 0
        // v8: plain proven landing/challenged this session ->
        // killer-first on later fetches (few rows, affordable).
        @Volatile var plainProvenBadUntilMs: Long = 0L
        val cookieJar =
            java.util.concurrent.ConcurrentHashMap<String, String>()
        @Volatile var firstRowElapsedMs: Long = -1L
        // v5 session caches + bounded executor for parallel plain
        // fetches (raw HttpURLConnection in plain threads; the CI
        // classpath has no coroutines library). v6: pool capped at
        // 4 (panel consensus: open parallelism hurts on a
        // challenged network; 3-5 concurrent is the sweet spot).
        val fetchPool: java.util.concurrent.ExecutorService =
            java.util.concurrent.Executors.newFixedThreadPool(4) { r ->
                Thread(r, "cimanow-fetch").apply { isDaemon = true }
            }
        const val TEXT_CACHE_TTL_MS = 5 * 60 * 1000L
        val textCache =
            java.util.concurrent.ConcurrentHashMap<String, Pair<Long, String>>()
        class CachedSeries(
            val ts: Long, val displayTitle: String, val poster: String?,
            val basePlot: String?, val year: Int?, val anime: Boolean,
            val episodes: List<Episode>,
            val recommendations: List<SearchResponse>,
            val trailers: MutableList<TrailerData>
        )
        const val SERIES_CACHE_TTL_MS = 30 * 60 * 1000L
        val seriesCache =
            java.util.concurrent.ConcurrentHashMap<String, CachedSeries>()
        val seriesKeyByUrl =
            java.util.concurrent.ConcurrentHashMap<String, String>()
        private const val COOKIE_TTL_MS = 30 * 60 * 1000L
        // v9 manual harvest: cf_clearance from a foreground WebView
        // pass typically lives far longer than a killer harvest;
        // 12 h TTL, then the gear pass is asked for again (DIAG
        // via=challenged-manual names the expired state).
        private const val MANUAL_COOKIE_TTL_MS = 12 * 60 * 60 * 1000L
        private const val SOLVED_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8 Pro) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        // v10 (mehdigm v12 diff): one UA everywhere — the device
        // native WebView UA, so clearance minted by any WebView
        // (killer/manual) is replayed under the UA that minted it.
        @Volatile private var nativeUaCache: String? = null
        fun nativeUa(): String {
            nativeUaCache?.let { return it }
            val ua = runCatching {
                CloudStreamApp.context?.let { WebSettings.getDefaultUserAgent(it) }
            }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            // v11 defect fix: never cache the fallback UA — a null
            // context on first call poisoned the UA process-wide.
            if (ua != null) nativeUaCache = ua
            return ua ?: SOLVED_UA
        }
        /** Chrome-compatible UA: native WebView UA minus the
         *  «; wv» / «Version/4.0» markers (mehdigm gateway lesson;
         *  the markers flag an embedded WebView to the WAF). */
        fun chromeUa(raw: String = nativeUa()): String = raw
            .replace("; wv", "")
            .replace(Regex("""Version/\d+\.\d+\s+"""), "")
            .replace(Regex("""\s+"""), " ").trim()
        /** UA that minted the persisted solved/render clearance. */
        fun solvedUa(): String? {
            if (persistedCookie() == null) return null
            return prefs()?.getString("cf_ua", null)?.ifBlank { null }
        }
        fun preferredUa(): String = manualUa() ?: solvedUa() ?: nativeUa()
        // v10 proxy pool state (mehdigm mechanism, in-memory +
        // last working spec persisted; no credentials exist in
        // free SOCKS5 specs, host:port only).
        @Volatile var directBlockedUntilMs: Long = 0L
        @Volatile var lastProxyHarvestFailMs: Long = 0L
        val workingProxies =
            java.util.concurrent.CopyOnWriteArrayList<String>()
        val deadProxies: MutableSet<String> =
            java.util.concurrent.ConcurrentHashMap.newKeySet()
        val proxyFailCounts =
            java.util.concurrent.ConcurrentHashMap<String, Int>()
        val proxyCookieJars = java.util.concurrent.ConcurrentHashMap<
            String, java.util.concurrent.ConcurrentHashMap<String, String>>()
        val proxyLock = Any()
        val proxyPool: java.util.concurrent.ExecutorService =
            java.util.concurrent.Executors.newFixedThreadPool(32) { r ->
                Thread(r, "cimanow-proxy").apply { isDaemon = true }
            }
        const val PROXY_PREF_SPEC = "proxy_spec"
        const val PROXY_PREF_TS = "proxy_spec_ts"
        fun proxyCount(): Int = workingProxies.size
        fun directBlockedSec(): Long =
            maxOf(0L, (directBlockedUntilMs - System.currentTimeMillis()) / 1000)
        // v11 session route flags: a proven route is tried first,
        // a proven-dead route is skipped inside its window, so
        // later rows never re-pay a dead stage (v10 stranding).
        @Volatile var proxyDeadUntilMs: Long = 0L
        @Volatile var renderOkUntilMs: Long = 0L
        @Volatile var renderFailUntilMs: Long = 0L
        @Volatile var renderAttempts: Int = 0
        @Volatile var renderWebView: WebView? = null
        @Volatile var renderContainer: FrameLayout? = null
        @Volatile var feedOk: Boolean = false
        // v12: keyless poster lookup cache (feed cards).
        val posterCache =
            java.util.concurrent.ConcurrentHashMap<String, String>()
        @Volatile var lastRenderFetchMs: Long = 0L
        @Volatile var lastFeedVia: String = "none"

        private fun currentKiller(): CloudflareKiller {
            var k = killer
            if (k == null) synchronized(killerLock) {
                k = killer ?: CloudflareKiller().also { killer = it }
            }
            return k!!
        }
        private fun resetKiller() = synchronized(killerLock) { killer = null }
        private fun noteSolveFailed() {
            // v9 (Wecima2 alignment): the killer is process-lifetime
            // and NEVER reset on failure — v8 reset it, discarding
            // savedCookies, so every retry solved from zero state.
            // Cooldown alone bounds the burns.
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
            CloudStreamApp.context?.getSharedPreferences("cimanow_prefs", Context.MODE_PRIVATE)
        }.getOrNull()
        private fun persistCookie(cookie: String) {
            // Never overwrite a manual harvest with a killer one:
            // the manual clearance + exact UA pair is the proven
            // route; a killer cookie without its WebView UA is not.
            if (manualCookie() != null) return
            runCatching {
                prefs()?.edit()?.putString("cf_cookie", cookie)
                    ?.putLong("cf_cookie_ts", System.currentTimeMillis())
                    ?.putBoolean("cf_manual", false)?.apply()
            }
        }
        private fun persistedCookie(): String? {
            val p = prefs() ?: return null
            val ts = p.getLong("cf_cookie_ts", 0L)
            val ttl = if (p.getBoolean("cf_manual", false)) {
                MANUAL_COOKIE_TTL_MS
            } else COOKIE_TTL_MS
            if (ts == 0L || System.currentTimeMillis() - ts > ttl) return null
            return p.getString("cf_cookie", null)
        }
        /** v9: manually harvested clearance (gear WebView pass). */
        fun manualCookie(): String? {
            val p = prefs() ?: return null
            if (!p.getBoolean("cf_manual", false)) return null
            return persistedCookie()
        }
        /** Exact UA of the harvesting WebView (clearance is
         *  UA-bound; plain fetches must present the same UA). */
        fun manualUa(): String? {
            if (manualCookie() == null) return null
            return prefs()?.getString("cf_ua", null)?.ifBlank { null }
        }
        private fun clearManualCookie() {
            runCatching {
                prefs()?.edit()?.remove("cf_cookie")?.remove("cf_cookie_ts")
                    ?.remove("cf_ua")?.remove("cf_manual")?.apply()
            }
        }
        private fun persistSolvedClearance() {
            val cookies = killer?.savedCookies?.entries
                ?.firstOrNull { it.key.contains("cimanow.cc") }?.value ?: return
            if (cookies.isNotEmpty()) {
                persistCookie(cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
            }
        }
        fun isLandingText(text: String): Boolean =
            text.contains("عندما يكون للمشاهدة")
        private fun isChallengeText(text: String): Boolean =
            text.contains("Just a moment", true) ||
                text.contains("challenges.cloudflare.com", true) ||
                text.contains("cf-chl", true) ||
                text.contains("Verify you are human", true) ||
                text.contains("Attention Required", true) ||
                text.contains("ستوب!") ||
                text.contains("المخرج عايز كدة") ||
                // v12: site anti-VPN warning interstitial (bled
                // through the render overlay on device, parsed
                // zero cards, was accepted as valid HTML).
                text.contains("السيرفر شافك") ||
                text.contains("اقفل الـ VPN") ||
                text.contains("VPN أو بطل") ||
                // v7: the landing fallback is a soft-block shape.
                // A 200 landing page accepted as success parsed zero
                // cards and never triggered a solve, so every home
                // row after the first stayed a DIAG card.
                isLandingText(text)
        private fun isChallengePage(code: Int, text: String): Boolean =
            text.contains("<title>Just a moment...</title>") ||
                ((code == 403 || code == 503) && isChallengeText(text))
    }

    private val browserUA: String get() = preferredUa()
    private val browserHeaders: Map<String, String> get() = mapOf(
        "User-Agent" to preferredUa(),
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8",
        "Accept-Language" to "ar-EG,ar;q=0.9,en-US;q=0.8,en;q=0.7",
        "sec-ch-ua" to "\"Not_A Brand\";v=\"8\", \"Chromium\";v=\"120\", \"Google Chrome\";v=\"120\"",
        "sec-ch-ua-mobile" to "?1",
        "sec-ch-ua-platform" to "\"Android\"",
        "Upgrade-Insecure-Requests" to "1"
    )

    // v9 site headers, Wecima2-proven shape: simple desktop UA +
    // Referer, no client hints. When a manual harvest exists its
    // exact WebView UA replaces the desktop UA (cf_clearance is
    // UA+IP bound — a mismatched UA re-challenges).
    private fun siteHeaders(ua: String = preferredUa()): Map<String, String> = mapOf(
        // Native WebView UA (mehdigm v12), never desktop —
        // clearance is UA-bound and the solver WebView is native.
        "User-Agent" to ua,
        "Accept-Language" to "ar,en-US;q=0.9,en;q=0.8",
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        // v10: every working Arabic addon sends /home/ as
        // Referer for catalog fetches, not the landing root.
        "Referer" to "$mainUrl/home/"
    )

    private data class SiteFetch(val code: Int, val text: String, val via: String, val finalUrl: String = "")

    /** Killer route (kept, now after direct + proxy): app.get +
     *  interceptor, passthrough unless CF answers 403/503. No
     *  warm-up hit (v10 defect fix: extra challenged request on
     *  every process start bought nothing). */
    private suspend fun killerFetch(
        url: String, timeoutSec: Long = 30L
    ): SiteFetch? {
        synchronized(killerLock) { solveAttempts++ }
        val solved = runCatching {
            val r = app.get(
                url, headers = siteHeaders(),
                interceptor = currentKiller(), timeout = timeoutSec
            )
            Triple(r.code, r.text, r.url)
        }.getOrNull()
        if (solved != null && solved.first == 200 && !isChallengeText(solved.second)) {
            persistSolvedClearance()
            solvedModeUntilMs = System.currentTimeMillis() + COOKIE_TTL_MS
            directBlockedUntilMs = 0L
            return SiteFetch(solved.first, solved.second, "killer", solved.third)
        }
        return null
    }

    private fun isValidSiteFetch(f: SiteFetch?): Boolean =
        f != null && f.code == 200 && !isChallengeText(f.text)

    private fun isNonChallengeError(f: SiteFetch?): Boolean =
        f != null && f.code >= 400 && f.code != 403 && f.code != 503 &&
            f.code != 429 && !isChallengePage(f.code, f.text)

    // ── v10 SOCKS5 proxy pool (mehdigm v12 mechanism) ──────────
    // When the direct exit is challenged and the background
    // solve fails, a different exit IP is the proven route.
    // Safety deltas from the studied addon: TLS certificate and
    // hostname verification stay ON (theirs disables both), and
    // no site cookies (clearance/session) are ever sent through
    // a proxy — only cookies that exit itself issued.
    // v11: SOCKS5 + HTTP feeds (wider pool compensates TLS
    // verification staying ON), port-ranked candidates.
    private val proxyFeeds = listOf(
        "socks5" to "https://raw.githubusercontent.com/vakhov/fresh-proxy-list/master/socks5.txt",
        "socks5" to "https://raw.githubusercontent.com/monosans/proxy-list/main/proxies/socks5.txt",
        "socks5" to "https://cdn.jsdelivr.net/gh/proxifly/free-proxy-list@main/proxies/protocols/socks5/data.txt",
        "socks5" to "https://raw.githubusercontent.com/TheSpeedX/SOCKS-List/master/socks5.txt",
        "http" to "https://cdn.jsdelivr.net/gh/proxifly/free-proxy-list@main/proxies/protocols/http/data.txt",
        "http" to "https://raw.githubusercontent.com/monosans/proxy-list/main/proxies/http.txt",
        "http" to "https://raw.githubusercontent.com/vakhov/fresh-proxy-list/master/http.txt"
    )
    private val probeUa =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8 Pro) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private fun markProxyFailure(spec: String) {
        val fails = (proxyFailCounts[spec] ?: 0) + 1
        proxyFailCounts[spec] = fails
        if (fails >= 3) {
            deadProxies.add(spec)
            workingProxies.remove(spec)
            proxyCookieJars.remove(spec)
            proxyClients.remove(spec)
        } else if (workingProxies.size > 1 && workingProxies.remove(spec)) {
            workingProxies.add(spec)
        }
    }

    private fun persistWorkingProxy(spec: String) {
        runCatching {
            prefs()?.edit()?.putString(PROXY_PREF_SPEC, spec)
                ?.putLong(PROXY_PREF_TS, System.currentTimeMillis())?.apply()
        }
    }

    private fun probeExit(spec: String, probeUrl: String): Long? {
        val t0 = System.currentTimeMillis()
        val r = rawFetch(
            probeUrl, 7_000, proxySpec = spec, uaOverride = probeUa
        )
        return if (r != null && r.code == 200 &&
            !isChallengeText(r.text) &&
            r.text.contains("cimanow", true) &&
            r.text.contains("pagination", true)
        ) System.currentTimeMillis() - t0 else null
    }

    /** Harvest + probe free exits against the flat category
     *  page, hard-bounded by deadlineMs (v11: v10 checked the
     *  deadline only between batches and blew host patience).
     *  Verified target 4, common ports first. Blocking. */
    private fun ensureProxies(deadlineMs: Long): List<String> {
        if (workingProxies.isNotEmpty()) return workingProxies.toList()
        synchronized(proxyLock) {
            if (workingProxies.isNotEmpty()) return workingProxies.toList()
            if (System.currentTimeMillis() - lastProxyHarvestFailMs < 120_000L) {
                return emptyList()
            }
            val probeUrl = "$mainUrl/category/" + encSeg("افلام-اجنبية") + "/"
            // Last working exit from a previous process first.
            runCatching {
                val spec = prefs()?.getString(PROXY_PREF_SPEC, null)
                val ts = prefs()?.getLong(PROXY_PREF_TS, 0L) ?: 0L
                if (!spec.isNullOrBlank() &&
                    System.currentTimeMillis() - ts < MANUAL_COOKIE_TTL_MS &&
                    !deadProxies.contains(spec)
                ) {
                    if (probeExit(spec, probeUrl) != null) {
                        workingProxies.add(spec)
                        lastProxyHarvestFailMs = 0L
                        return workingProxies.toList()
                    }
                    deadProxies.add(spec)
                }
            }
            if (deadProxies.size > 900) deadProxies.clear()
            val feedFutures = proxyFeeds.map { (scheme, feed) ->
                proxyPool.submit(java.util.concurrent.Callable {
                    val text = rawFetch(
                        feed, 8_000, forceDirect = true,
                        uaOverride = probeUa
                    )?.text.orEmpty()
                    text.lineSequence().map { line ->
                        line.trim().removePrefix("socks5h://")
                            .removePrefix("socks5://")
                            .removePrefix("https://")
                            .removePrefix("http://")
                    }.filter {
                        Regex("""^\d+\.\d+\.\d+\.\d+:\d+$""").matches(it)
                    }.take(140).map { "$scheme://$it" }
                        .filterNot { deadProxies.contains(it) }.toList()
                })
            }
            val candidates = feedFutures.flatMap {
                runCatching {
                    it.get(9, java.util.concurrent.TimeUnit.SECONDS)
                }.getOrDefault(emptyList())
            }.distinct().sortedBy { spec ->
                // Carrier-friendly ports first.
                when (spec.substringAfterLast(':').toIntOrNull()) {
                    1080, 8080, 3128, 80, 443 -> 0
                    1081, 4145, 9050, 9999 -> 1
                    else -> 2
                }
            }
            val verified = java.util.concurrent.ConcurrentHashMap<String, Long>()
            val probeFutures = candidates.take(260).map { spec ->
                proxyPool.submit(java.util.concurrent.Callable {
                    if (verified.size < 4 &&
                        System.currentTimeMillis() < deadlineMs
                    ) {
                        val ms = probeExit(spec, probeUrl)
                        if (ms != null) verified[spec] = ms
                        else deadProxies.add(spec)
                    }
                    Unit
                })
            }
            // Wait only until target met or deadline; stragglers
            // finish in background and are harvested next call
            // via deadProxies/verified side effects only.
            while (verified.size < 4 &&
                System.currentTimeMillis() < deadlineMs &&
                probeFutures.any { !it.isDone }
            ) {
                Thread.sleep(50)
            }
            val sorted = verified.entries.sortedBy { it.value }.map { it.key }
            for (spec in sorted) {
                if (!workingProxies.contains(spec)) workingProxies.add(spec)
            }
            if (workingProxies.isEmpty()) {
                lastProxyHarvestFailMs = System.currentTimeMillis()
                proxyDeadUntilMs = System.currentTimeMillis() + 120_000L
            } else {
                lastProxyHarvestFailMs = 0L
                proxyDeadUntilMs = 0L
                persistWorkingProxy(workingProxies.first())
            }
            return workingProxies.toList()
        }
    }

    /** v11: hard deadline per call, enforced between every
     *  stage. Route order: manual -> render-session JS-fetch
     *  (proven) -> direct -> exit pool -> visible WebView
     *  render -> killer -> null/DIAG (feed fallback at caller). */
    private suspend fun fetchSite(
        url: String, allowSolve: Boolean, plainTimeoutSec: Long = 10L,
        deadlineMs: Long = System.currentTimeMillis() + 40_000L
    ): SiteFetch? {
        val t0 = System.currentTimeMillis()
        val manual = manualCookie()
        if (manual != null) {
            val raw = rawFetch(url, (plainTimeoutSec * 1000).toInt(), forceDirect = true)
            if (isValidSiteFetch(raw)) {
                plainChallengeStreak = 0
                plainProvenBadUntilMs = 0L
                directBlockedUntilMs = 0L
                return SiteFetch(raw!!.code, raw.text,
                    if (raw.via == "cache") "cache" else "manual", raw.finalUrl)
            }
            if (isNonChallengeError(raw)) {
                return SiteFetch(raw!!.code, raw.text, "manual", raw.finalUrl)
            }
            clearManualCookie()
            val auto = fetchAuto(url, allowSolve, plainTimeoutSec, t0, deadlineMs)
            if (auto != null && isValidSiteFetch(auto)) return auto
            return raw?.let {
                SiteFetch(it.code, it.text, "challenged-manual", it.finalUrl)
            } ?: auto
        }
        return fetchAuto(url, allowSolve, plainTimeoutSec, t0, deadlineMs)
    }

    private suspend fun fetchAuto(
        url: String, allowSolve: Boolean, plainTimeoutSec: Long,
        t0: Long, deadlineMs: Long
    ): SiteFetch? {
        var lastRaw: SiteFetch? = null
        val siteUrl = url.contains("cimanow.cc")
        // Proven render session: JS-fetch inside the passed
        // WebView (same origin, cookies, TLS fingerprint).
        if (siteUrl && !isTv &&
            System.currentTimeMillis() < renderOkUntilMs
        ) {
            val rendered = renderFetch(url, deadlineMs)
            if (isValidSiteFetch(rendered)) return rendered
            lastRaw = rendered ?: lastRaw
        }
        if (System.currentTimeMillis() >= directBlockedUntilMs &&
            System.currentTimeMillis() < deadlineMs
        ) {
            val raw = rawFetch(url, (plainTimeoutSec * 1000).toInt(), forceDirect = true)
            lastRaw = raw ?: lastRaw
            if (isValidSiteFetch(raw)) {
                plainChallengeStreak = 0
                plainProvenBadUntilMs = 0L
                return SiteFetch(raw!!.code, raw.text,
                    if (raw.via == "cache") "cache" else "direct", raw.finalUrl)
            }
            if (isNonChallengeError(raw)) {
                return SiteFetch(raw!!.code, raw.text, "direct", raw.finalUrl)
            }
            if (raw != null && (raw.code == 403 || raw.code == 503 ||
                    raw.code == 429 || isChallengeText(raw.text))
            ) {
                // v11: 90 s, not 5 min — a clearance gained
                // meanwhile must be retryable on later rows.
                directBlockedUntilMs = System.currentTimeMillis() + 90_000L
            }
        }
        // Exit pool (skip inside proven-dead window).
        var pool: List<String> = emptyList()
        if (System.currentTimeMillis() >= proxyDeadUntilMs &&
            deadlineMs - System.currentTimeMillis() > 9_000L
        ) {
            pool = ensureProxies(
                minOf(t0 + 16_000L, deadlineMs - 8_000L)
            )
        }
        for (spec in pool.take(3)) {
            if (System.currentTimeMillis() >= deadlineMs) break
            val r = rawFetch(
                url, maxOf((plainTimeoutSec * 1000).toInt(), 10_000),
                proxySpec = spec
            )
            if (isValidSiteFetch(r)) {
                proxyFailCounts.remove(spec)
                persistWorkingProxy(spec)
                return SiteFetch(r!!.code, r.text, "proxy", r.finalUrl)
            }
            if (isNonChallengeError(r)) {
                return SiteFetch(r!!.code, r.text, "proxy", r.finalUrl)
            }
            lastRaw = r ?: lastRaw
            markProxyFailure(spec)
        }
        // Visible WebView render (phone): the background killer
        // solve is proven failing for this site; a real visible
        // WebView is the strongest automatic route left.
        if (siteUrl && allowSolve && !isTv &&
            System.currentTimeMillis() >= renderFailUntilMs &&
            deadlineMs - System.currentTimeMillis() > 12_000L
        ) {
            val rendered = renderFetch(url, deadlineMs)
            if (isValidSiteFetch(rendered)) return rendered
            lastRaw = rendered ?: lastRaw
        }
        // Killer last, deadline-capped via app.get timeout.
        if (allowSolve && !isTv &&
            System.currentTimeMillis() >= solveBlockedUntilMs &&
            deadlineMs - System.currentTimeMillis() > 10_000L
        ) {
            val budgetSec = minOf(
                30L, (deadlineMs - System.currentTimeMillis()) / 1000L
            )
            val solved = killerFetch(url, budgetSec)
            if (solved != null) {
                plainChallengeStreak = 0
                plainProvenBadUntilMs = 0L
                return solved
            }
            noteSolveFailed()
        }
        plainProvenBadUntilMs = System.currentTimeMillis() + COOKIE_TTL_MS
        return lastRaw?.let {
            SiteFetch(it.code, it.text,
                when {
                    it.via.startsWith("challenged") -> it.via
                    pool.isNotEmpty() -> "challenged-proxy"
                    System.currentTimeMillis() < renderFailUntilMs ->
                        "challenged-render"
                    System.currentTimeMillis() < solveBlockedUntilMs ->
                        "challenged-cool"
                    else -> "challenged"
                }, it.finalUrl)
        }
    }

    // ── v11 visible WebView render route ─────────────────────
    // Background killer solve is proven failing for this site
    // (v6-v10). A real visible WebView (alpha 0 full-screen
    // pass-through container, mehdigm gateway precedent) runs
    // Chromium's visibility/rAF observers like the phone
    // browser; after one pass, same-origin JS fetch inside the
    // session serves later pages invisibly. Phone only, one
    // session per process, failure cooldown 10 min.
    private fun evalJs(wv: WebView, script: String, timeoutMs: Long): String? {
        val latch = java.util.concurrent.CountDownLatch(1)
        val box = arrayOfNulls<String>(1)
        Handler(Looper.getMainLooper()).post {
            runCatching {
                wv.evaluateJavascript(script) { value ->
                    box[0] = value
                    latch.countDown()
                }
            }.onFailure { latch.countDown() }
        }
        if (!latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)) {
            return null
        }
        val raw = box[0] ?: return null
        if (raw == "null") return null
        return runCatching {
            JSONArray("[$raw]").optString(0)
        }.getOrNull() ?: raw
    }

    private fun ensureRenderSession(): WebView? {
        renderWebView?.let { return it }
        val latch = java.util.concurrent.CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            runCatching {
                val activity = CommonActivity.activity
                if (activity == null || activity.isFinishing ||
                    activity.isDestroyed
                ) return@runCatching
                val root = activity.window?.decorView as? ViewGroup
                    ?: return@runCatching
                val container = object : FrameLayout(activity) {
                    override fun dispatchTouchEvent(
                        ev: android.view.MotionEvent?
                    ): Boolean = false
                }.apply {
                    alpha = 0.0f
                    visibility = View.VISIBLE
                    isFocusable = false
                    isFocusableInTouchMode = false
                    isClickable = false
                }
                val wv = WebView(activity).apply {
                    alpha = 1.0f
                    visibility = View.VISIBLE
                    isFocusable = false
                    isFocusableInTouchMode = false
                    isClickable = false
                }
                wv.settings.javaScriptEnabled = true
                wv.settings.domStorageEnabled = true
                @Suppress("DEPRECATION")
                wv.settings.databaseEnabled = true
                wv.settings.useWideViewPort = true
                wv.settings.loadWithOverviewMode = true
                wv.settings.loadsImagesAutomatically = false
                wv.settings.userAgentString = chromeUa()
                runCatching {
                    CookieManager.getInstance()
                        .setAcceptThirdPartyCookies(wv, true)
                }
                wv.webChromeClient = WebChromeClient()
                wv.webViewClient = WebViewClient()
                val matchParent = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                container.addView(wv, matchParent)
                root.addView(container, matchParent)
                renderContainer = container
                renderWebView = wv
            }
            latch.countDown()
        }
        latch.await(5, java.util.concurrent.TimeUnit.SECONDS)
        return renderWebView
    }

    private fun dropRenderSession() {
        val wv = renderWebView
        val container = renderContainer
        renderWebView = null
        renderContainer = null
        renderOkUntilMs = 0L
        Handler(Looper.getMainLooper()).post {
            runCatching {
                (container?.parent as? ViewGroup)?.removeView(container)
                wv?.stopLoading()
                wv?.destroy()
            }
        }
    }

    private fun harvestRenderCookies() {
        runCatching {
            val cookie = CookieManager.getInstance()
                .getCookie("https://cimanow.cc") ?: return
            if (cookie.isBlank()) return
            if (manualCookie() == null) {
                prefs()?.edit()
                    ?.putString("cf_cookie", cookie)
                    ?.putLong("cf_cookie_ts", System.currentTimeMillis())
                    ?.putString("cf_ua", chromeUa())
                    ?.putBoolean("cf_manual", false)?.apply()
            }
            cookie.split(";").forEach { part ->
                val kv = part.trim().split("=", limit = 2)
                if (kv.size == 2 && kv[1].isNotBlank()) {
                    cookieJar[kv[0].trim()] = kv[1].trim()
                }
            }
        }
    }

    private fun renderFetch(url: String, deadlineMs: Long): SiteFetch? {
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        val wv = ensureRenderSession() ?: return null
        renderAttempts++
        // Proven session: JS fetch same-origin first. Paced:
        // rapid same-origin fetches trip the site anti-VPN /
        // automation warning (v12 device evidence).
        if (System.currentTimeMillis() < renderOkUntilMs) {
            val paceWait = lastRenderFetchMs + 1_200L -
                System.currentTimeMillis()
            if (paceWait > 0) Thread.sleep(minOf(paceWait, 1_200L))
            lastRenderFetchMs = System.currentTimeMillis()
            val jsUrl = JSONArray().put(asciiUrl(url)).toString()
                .removePrefix("[").removeSuffix("]")
            evalJs(
                wv,
                "window.__cn=null;window.__cnErr=null;" +
                    "fetch($jsUrl,{credentials:'include'})" +
                    ".then(function(r){return r.text();})" +
                    ".then(function(t){window.__cn=t;})" +
                    ".catch(function(e){window.__cnErr=''+e;});'started'",
                3_000
            )
            while (System.currentTimeMillis() < deadlineMs) {
                Thread.sleep(400)
                val html = evalJs(
                    wv,
                    "window.__cn?window.__cn:''", 3_000
                )
                if (!html.isNullOrBlank()) {
                    if (!isChallengeText(html)) {
                        harvestRenderCookies()
                        return SiteFetch(200, html, "render", url)
                    }
                    break
                }
                val err = evalJs(
                    wv, "window.__cnErr?window.__cnErr:''", 2_000
                )
                if (!err.isNullOrBlank()) break
            }
            // Session expired/challenged: fall through to a
            // fresh visible pass below.
            renderOkUntilMs = 0L
        }
        // Fresh visible pass: load the page itself and wait for
        // the catalog to render past the challenge.
        Handler(Looper.getMainLooper()).post {
            runCatching {
                wv.loadUrl(
                    asciiUrl(url),
                    mapOf("Referer" to "$mainUrl/home/")
                )
            }
        }
        while (System.currentTimeMillis() < deadlineMs) {
            Thread.sleep(700)
            val probe = evalJs(
                wv,
                "JSON.stringify({t:document.title," +
                    "h:document.documentElement.outerHTML.length," +
                    "c:!!document.querySelector(" +
                    "'div.owl-body,article,.pagination,div.episodes-list')})",
                3_000
            ) ?: continue
            val titleOk = !probe.contains("Just a moment", true) &&
                !probe.contains("ستوب!")
            val cards = probe.contains("\"c\":true")
            val big = Regex(""""h":(\d+)""").find(probe)
                ?.groupValues?.get(1)?.toIntOrNull() ?: 0
            if (titleOk && cards && big > 8_000) {
                val html = evalJs(
                    wv, "document.documentElement.outerHTML", 5_000
                )
                if (!html.isNullOrBlank() && !isChallengeText(html)) {
                    renderOkUntilMs =
                        System.currentTimeMillis() + COOKIE_TTL_MS
                    renderFailUntilMs = 0L
                    directBlockedUntilMs = 0L
                    harvestRenderCookies()
                    if (cacheable(url)) {
                        textCache[url] =
                            System.currentTimeMillis() to html
                    }
                    return SiteFetch(200, html, "render", url)
                }
            }
        }
        renderFailUntilMs = System.currentTimeMillis() + 600_000L
        dropRenderSession()
        return SiteFetch(403, "", "challenged-render", url)
    }

    private fun asciiUrl(url: String): String {
        val sb = StringBuilder(url.length)
        for (c in url) {
            if (c.code < 128) sb.append(c)
            else for (b in c.toString().toByteArray(Charsets.UTF_8)) {
                sb.append('%').append(String.format("%02X", b.toInt() and 0xFF))
            }
        }
        return sb.toString()
    }

    private fun cacheable(url: String): Boolean =
        url.contains("cimanow.cc") && !url.contains("/watching/") &&
            !url.contains("core.php")

    // v11 transport: OkHttp everywhere (the studied addon's
    // transport; v10 copied its route onto HttpURLConnection,
    // whose HTTP/1.1 + header/TLS shape the WAF scores worse).
    // TLS certificate + hostname verification stay ON.
    private val hybridDns = object : Dns {
        override fun lookup(hostname: String): List<java.net.InetAddress> {
            try {
                return Dns.SYSTEM.lookup(hostname)
            } catch (e: java.net.UnknownHostException) {
                // Carrier DNS failure fallback (mehdigm hybridDns):
                // DoH JSON over a plain connection, bounded.
                val doh = runCatching {
                    val conn = java.net.URL(
                        "https://cloudflare-dns.com/dns-query?name=" +
                            java.net.URLEncoder.encode(hostname, "UTF-8") +
                            "&type=A"
                    ).openConnection() as java.net.HttpURLConnection
                    conn.connectTimeout = 5_000
                    conn.readTimeout = 5_000
                    conn.setRequestProperty("Accept", "application/dns-json")
                    val text = conn.inputStream.use {
                        String(it.readBytes(), Charsets.UTF_8)
                    }
                    Regex(""""data"\s*:\s*"([0-9.]+)"""")
                        .findAll(text).map { it.groupValues[1] }
                        .filter { it.count { c -> c == '.' } == 3 }
                        .map { java.net.InetAddress.getByName(it) }.toList()
                }.getOrDefault(emptyList())
                if (doh.isNotEmpty()) return doh
                throw e
            }
        }
    }
    private val directClient: OkHttpClient by lazy {
        OkHttpClient.Builder().dns(hybridDns)
            .followRedirects(false).followSslRedirects(false)
            .connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }
    private val proxyClients =
        java.util.concurrent.ConcurrentHashMap<String, OkHttpClient>()
    private fun proxyClientFor(spec: String): OkHttpClient? {
        proxyClients[spec]?.let { return it }
        val scheme = spec.substringBefore("://", "socks5").lowercase()
        val hp = spec.substringAfter("://")
        val host = hp.substringBeforeLast(':').trim()
        val port = hp.substringAfterLast(':').trim().toIntOrNull()
            ?: return null
        if (host.isBlank() || port !in 1..65535) return null
        val type = if (scheme.startsWith("socks")) {
            java.net.Proxy.Type.SOCKS
        } else java.net.Proxy.Type.HTTP
        val client = OkHttpClient.Builder().dns(hybridDns)
            .proxy(java.net.Proxy(type, java.net.InetSocketAddress(host, port)))
            .followRedirects(false).followSslRedirects(false)
            .connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        proxyClients[spec] = client
        return client
    }

    /** Blocking plain GET (OkHttp): browser headers + persisted
     *  clearance cookie, manual redirects, hard call timeout,
     *  5 min text cache for site pages. Safe from executor
     *  threads. */
    private fun rawFetch(
        url: String, timeoutMs: Int, referer: String? = null,
        proxySpec: String? = null, forceDirect: Boolean = false,
        uaOverride: String? = null
    ): SiteFetch? {
        // Sticky exit: parallel merge/switch fetches reuse the
        // working proxy once the direct exit is blocked, so
        // collection pages share the exit that passed.
        val effectiveProxy = proxySpec ?: if (
            !forceDirect && url.contains("cimanow.cc") &&
            System.currentTimeMillis() < directBlockedUntilMs
        ) workingProxies.firstOrNull() else null
        if (cacheable(url)) {
            textCache[url]?.let { (ts, text) ->
                if (System.currentTimeMillis() - ts < TEXT_CACHE_TTL_MS) {
                    return SiteFetch(200, text, "cache", url)
                }
            }
        }
        var current = url
        repeat(6) {
            val hdrs = if (current.contains("cimanow.cc")) {
                if (uaOverride != null) siteHeaders(uaOverride)
                else siteHeaders()
            } else browserHeaders
            val jar = HashMap<String, String>()
            if (effectiveProxy != null) {
                // Only cookies this exit itself issued; site
                // clearance/session never travels via proxy.
                proxyCookieJars[effectiveProxy]?.let { jar.putAll(it) }
            } else {
                jar.putAll(cookieJar)
                val persisted = if (current.contains("cimanow.cc")) {
                    persistedCookie()
                } else null
                persisted?.split(";")?.forEach { part ->
                    val kv = part.trim().split("=", limit = 2)
                    if (kv.size == 2) jar[kv[0].trim()] = kv[1].trim()
                }
                // WebKit CookieManager is a cookie source:
                // clearance minted by any WebView pass lives there.
                if (current.contains("cimanow.cc")) {
                    runCatching {
                        val cm = CookieManager.getInstance()
                        val combined = listOfNotNull(
                            cm.getCookie("https://cimanow.cc"),
                            cm.getCookie(asciiUrl(current))
                        ).joinToString("; ")
                        combined.split(";").forEach { part ->
                            val kv = part.trim().split("=", limit = 2)
                            if (kv.size == 2 && kv[1].isNotBlank()) {
                                jar[kv[0].trim()] = kv[1].trim()
                            }
                        }
                    }
                }
            }
            val baseClient = if (effectiveProxy != null) {
                proxyClientFor(effectiveProxy) ?: return null
            } else directClient
            val client = baseClient.newBuilder()
                .readTimeout(timeoutMs.toLong(),
                    java.util.concurrent.TimeUnit.MILLISECONDS)
                .callTimeout(timeoutMs * 2L + 2_000L,
                    java.util.concurrent.TimeUnit.MILLISECONDS)
                .build()
            val reqBuilder = Request.Builder().url(asciiUrl(current))
            for ((k, v) in hdrs) reqBuilder.header(k, v)
            if (jar.isNotEmpty()) {
                reqBuilder.header(
                    "Cookie",
                    jar.entries.joinToString("; ") { "${it.key}=${it.value}" }
                )
            }
            if (referer != null) {
                reqBuilder.header("Referer", asciiUrl(referer))
            }
            val resp = runCatching {
                client.newCall(reqBuilder.build()).execute()
            }.getOrNull() ?: return null
            resp.use { r ->
                val code = r.code
                runCatching {
                    r.headers("Set-Cookie").forEach { sc ->
                        val kv = sc.substringBefore(";").trim()
                            .split("=", limit = 2)
                        if (kv.size == 2 && kv[1].isNotBlank() &&
                            kv[1] != "deleted"
                        ) {
                            if (effectiveProxy != null) {
                                proxyCookieJars.getOrPut(effectiveProxy) {
                                    java.util.concurrent.ConcurrentHashMap()
                                }[kv[0].trim()] = kv[1].trim()
                            } else {
                                cookieJar[kv[0].trim()] = kv[1].trim()
                                if (current.contains("cimanow.cc")) {
                                    runCatching {
                                        CookieManager.getInstance()
                                            .setCookie(asciiUrl(current), sc)
                                    }
                                }
                            }
                        }
                    }
                    if (effectiveProxy == null &&
                        current.contains("cimanow.cc")
                    ) {
                        runCatching { CookieManager.getInstance().flush() }
                    }
                }
                if (code in 301..308) {
                    val loc = r.header("Location") ?: return null
                    current = java.net.URL(
                        java.net.URL(asciiUrl(current)), loc
                    ).toString()
                    return@repeat
                }
                val bodyText = runCatching { r.body?.string() }
                    .getOrNull() ?: return SiteFetch(code, "", "plain", current)
                val text = if (bodyText.length > 4_000_000) {
                    bodyText.substring(0, 4_000_000)
                } else bodyText
                // Never cache errors, challenge pages, empty
                // bodies or the landing fallback.
                if (code == 200 && cacheable(url) && text.isNotBlank() &&
                    !isChallengeText(text)
                ) {
                    if (textCache.size > 400) textCache.clear()
                    textCache[url] = System.currentTimeMillis() to text
                }
                return SiteFetch(code, text, "plain", current)
            }
        }
        return null
    }

    /** Fetch many plain pages in parallel; results in input order,
     *  null past the deadline. v6 (investigation fix 3): completed
     *  futures are harvested first — awaiting in input order let
     *  one hung fetch (DNS lookup has no timeout in
     *  HttpURLConnection) consume the deadline and discard
     *  completed batch-mates, zeroing whole merge batches. */
    private fun parallelSiteFetch(
        urls: List<String>, timeoutMs: Int, deadlineMs: Long
    ): List<SiteFetch?> {
        if (urls.isEmpty()) return emptyList()
        val futures = urls.map { u ->
            fetchPool.submit(java.util.concurrent.Callable { rawFetch(u, timeoutMs) })
        }
        val out = arrayOfNulls<SiteFetch>(urls.size)
        val pending = futures.indices.toMutableSet()
        // A legit fetch is bounded by connect+read timeouts; wait
        // at most that plus grace for stragglers, never the whole
        // caller deadline, so one DNS-hung slot cannot stall the
        // batch (its retry runs sequentially afterwards).
        val waitUntil = minOf(
            deadlineMs,
            System.currentTimeMillis() + timeoutMs * 2L + 2_000L
        )
        while (pending.isNotEmpty()) {
            val done = pending.filter { futures[it].isDone }
            for (i in done) {
                out[i] = runCatching { futures[i].get() }.getOrNull()
                pending.remove(i)
            }
            if (pending.isEmpty()) break
            val remaining = waitUntil - System.currentTimeMillis()
            if (remaining <= 0) break
            Thread.sleep(minOf(25L, remaining))
        }
        for (i in pending) runCatching { futures[i].cancel(true) }
        return out.toList()
    }

    private fun encSeg(s: String): String =
        java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    // v10: flat category URLs — the shape every working Arabic
    // addon uses (mehdigm v12, ramailo v32). v6 hierarchical
    // canonical URLs skipped a redirect but were not the shape
    // proven on device; flat follows the redirect when needed.
    private fun cat(slug: String): String =
        "$mainUrl/category/${encSeg(slug)}/"

    private val diagData = "$mainUrl/home/#cimanow-diag"

    override val mainPage = mainPageOf(*buildSections().toTypedArray())

    private fun buildSections(): List<Pair<String, String>> {
        // v8 lightened home per Mohamed's order (2026-12-31):
        // أحدث الإضافات, الأكثر مشاهدة, الأفلام الأجنبية, الأفلام
        // العربية, التركية المدبلجة عربي, أقسام رمضان. The census
        // shows no single Turkish-dubbed category — only year
        // shelves مسلسلات-تركية-مدبلجة-2021..2017 — shipped as
        // presented. Ramadan years 2026-2017 as presented.
        val out = mutableListOf<Pair<String, String>>()
        out += "$mainUrl/${encSeg("الاحدث")}/" to "أحدث الإضافات"
        out += "$mainUrl/${encSeg("الاكثر-مشاهدة")}/" to "الأكثر مشاهدة"
        out += cat("افلام-اجنبية") to "أفلام أجنبية"
        out += cat("افلام-عربية") to "أفلام عربية"
        for (y in 2021 downTo 2017) {
            out += cat("مسلسلات-تركية-مدبلجة-$y") to "مسلسلات تركية مدبلجة $y"
        }
        for (y in 2026 downTo 2017) out += cat("رمضان-$y") to "مسلسلات رمضان $y"
        out += diagData to "تشخيص CimaNow v12"
        return out
    }

    private fun cleanTitle(raw: String): String = raw.trim()
        .replace(Regex("""\s+"""), " ")
        .replace(Regex("""\s*\|\s*سيما ناو.*$"""), "")
        .trim()

    private fun isAnimeTitle(title: String): Boolean =
        title.contains("انمي") || title.contains("أنمي") || title.contains("انيميشن") ||
            title.contains("كرتون")

    /** Series core for one-poster grouping: strip episode/season
     *  suffixes and variant markers. Null when not episode-shaped. */
    private fun seriesCore(title: String): String? {
        if (!title.contains("الحلقة") && !title.contains("الموسم") &&
            !Regex("""\sج\d{1,2}\s*$""").containsMatchIn(title)
        ) return null
        var s = cleanTitle(title)
        s = s.replace(Regex("""\s*الحلقة\s+.*$"""), "")
        s = s.replace(Regex("""\s*الموسم\s+.*$"""), "")
        s = s.replace(Regex("""\s+ج\d{1,2}\s*$"""), "")
        s = s.replace(Regex("""\s+(مترجمة|مترجم|مدبلجة|مدبلج|HD)\s*$""", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("""\s+(19|20)\d{2}\s*$"""), "")
        return s.trim().ifBlank { null }
    }

    private fun normKey(s: String): String = s.lowercase(java.util.Locale.ROOT)
        .replace(Regex("""[^\p{L}\p{N}]+"""), "")
        .replace("ة", "ه").replace("ى", "ي").replace("إ", "ا")
        .replace("أ", "ا").replace("آ", "ا")

    /** Bare series name for one-poster grouping. Card titles on this
     *  site carry no episode/season markers (those live in the episode
     *  li and tabs), so grouping keys off the stripped title itself:
     *  type prefix, episode/season/part suffixes, variant and year
     *  removed for the KEY only. Applies to series, programs and
     *  shows alike; films never pass through here. */
    private fun stripSeriesTitle(title: String): String {
        var s = cleanTitle(title)
        s = s.replace(Regex("""^(مسلسل|برنامج|انمي|أنمي|فيلم)\s+"""), "")
        s = s.replace(Regex("""\s*الحلقة\s*.*$"""), "")
        s = s.replace(Regex("""\s*الموسم\s+.*$"""), "")
        s = s.replace(Regex("""\s+ج\d{1,2}(\s+(مترجمة|مترجم|مدبلجة|مدبلج))?\s*$""", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("""\s+(مترجمة|مترجم|مدبلجة|مدبلج|VIP|HD)\s*$""", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("""\s+(19|20)\d{2}\s*$"""), "")
        return s.trim()
    }

    private fun buildCard(
        title: String, href: String, poster: String?, year: Int?,
        isSeries: Boolean, animeHint: Boolean = isAnimeTitle(title)
    ): SearchResponse {
        val y = year ?: Regex("""(19|20)\d{2}""").find(title)?.value?.toIntOrNull()
        return when {
            animeHint -> newAnimeSearchResponse(title, href, TvType.Anime) {
                posterUrl = poster; this.year = y
            }
            isSeries -> newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                posterUrl = poster; this.year = y
            }
            else -> newMovieSearchResponse(title, href, TvType.Movie) {
                posterUrl = poster; this.year = y
            }
        }
    }

    private fun posterFrom(img: Element?): String? {
        if (img == null) return null
        val lazy = img.attr("data-src").trim()
        if (lazy.isNotBlank() && !lazy.contains("loading.svg")) return fixUrlNull(lazy)
        val src = img.attr("src").trim()
        if (src.isNotBlank() && !src.contains("loading.svg")) return fixUrlNull(src)
        return null
    }

    /** Grid cards (div.owl-body > a). The featured slider repeats on
     *  every page and is never parsed. Layered fallbacks, first
     *  nonempty shape wins. Every series-shaped card (episode li, hub
     *  URL, series/program category) collapses to ONE poster per
     *  series/program/show by stripped-title key on every surface
     *  (home, search, recommendations); the hub URL is preferred as
     *  the poster target so load() starts from a season hub and
     *  merges sibling parts. Films are never collapsed. */
    private fun parseCards(doc: Document): List<SearchResponse> {
        var anchors = doc.select("div.owl-body > a[href]")
        if (anchors.isEmpty()) anchors = doc.select("a[href]:has(> ul li[aria-label=title]), a[href]:has(li[aria-label=title])")
        if (anchors.isEmpty()) {
            anchors = doc.select("a[href*=\"/selary/\"]").filter {
                it.selectFirst("img") != null
            }.let { org.jsoup.select.Elements(it) }
        }
        class Raw(
            val title: String, val href: String, val poster: String?,
            val year: Int?, val isSeries: Boolean
        )
        val byUrl = LinkedHashMap<String, Raw>()
        for (a in anchors) {
            runCatching {
                val href = fixUrl(a.attr("href")).trim()
                if (href.isBlank() || href.contains("/news/") ||
                    href.contains("/category/") || href.contains("freex2line")
                ) return@runCatching
                val titleEl = a.selectFirst("li[aria-label=title]")
                val rawTitle = titleEl?.ownText()?.trim()?.ifBlank { null }
                    ?: a.selectFirst("img")?.attr("alt")?.trim().orEmpty()
                if (rawTitle.isBlank()) return@runCatching
                val title = cleanTitle(rawTitle)
                val year = a.selectFirst("li[aria-label=year]")?.text()
                    ?.let { Regex("""(19|20)\d{2}""").find(it)?.value?.toIntOrNull() }
                val tabs = a.select("li[aria-label=tab]").map { it.text().trim() }
                val category = tabs.firstOrNull().orEmpty()
                val isSeries = href.contains("/selary/") ||
                    a.selectFirst("li[aria-label=episode]") != null ||
                    category.contains("مسلسل") || category.contains("برامج") ||
                    category.contains("رمضان") || title.contains("الحلقة")
                val poster = posterFrom(a.selectFirst("img.lazy[data-src]"))
                    ?: posterFrom(a.selectFirst("img"))
                byUrl.putIfAbsent(href, Raw(title, href, poster, year, isSeries))
            }
        }
        val out = mutableListOf<SearchResponse>()
        val posterIndexByKey = HashMap<String, Int>()
        for (raw in byUrl.values) {
            if (!raw.isSeries) {
                out += buildCard(raw.title, raw.href, raw.poster, raw.year, false)
                continue
            }
            val core = stripSeriesTitle(raw.title).ifBlank { raw.title }
            val key = normKey(core)
            val existing = posterIndexByKey[key]
            if (existing == null) {
                posterIndexByKey[key] = out.size
                out += buildCard(
                    core, raw.href, raw.poster, raw.year, true,
                    animeHint = isAnimeTitle(raw.title)
                )
            } else if (raw.href.contains("/selary/") &&
                !out[existing].url.contains("/selary/")
            ) {
                out[existing] = buildCard(
                    core, raw.href, raw.poster ?: out[existing].posterUrl,
                    raw.year, true, animeHint = isAnimeTitle(raw.title)
                )
            }
        }
        return out
    }

    private fun hasNextPage(doc: Document, sitePage: Int): Boolean {
        val next = sitePage + 1
        if (doc.selectFirst("a[href*=\"/page/$next/\"], a[href*=\"&page=$next\"], a[href*=\"paged=$next\"], a.next, link[rel=next]") != null) {
            return true
        }
        return doc.select("a.page-numbers, .pagination a, nav.pagination a")
            .any { it.text().trim() == next.toString() }
    }

    private class SectionState {
        var nextSitePage = 1
        var feedPage = 1
        var feedMode = false
        val seen = HashSet<String>()
        val seenSeries = HashSet<String>()
    }
    private val sectionStates = HashMap<String, SectionState>()

    private fun sectionUrl(data: String, sitePage: Int): String {
        if (sitePage <= 1) return data
        val base = if (data.endsWith("/")) data else "$data/"
        return "${base}page/$sitePage/"
    }

    private fun pageTitleOf(text: String): String =
        Regex("""<title>([^<]{0,120})</title>""", RegexOption.IGNORE_CASE)
            .find(text.take(4000))?.groupValues?.get(1)?.trim().orEmpty()

    private fun diagCard(title: String, index: Int): SearchResponse =
        newMovieSearchResponse(title, "https://127.0.0.1/cimanow-diag/$index", TvType.Movie) {
            posterUrl = null
        }

    // ── v11 RSS feed catalog fallback ────────────────────────
    // Live-proven 2026-12-31 from datacenter egress: HTML is
    // CF-walled, but /feed/?category_name=<slug> passes with
    // real catalog items (10/page, &paged=N) for every
    // lightened section. No posters in feed (poster=null
    // honest); detail/playback still need HTML routes.
    private class FeedItem(
        val title: String, val link: String, val pubDate: String,
        val cats: List<String>, val desc: String
    )

    private fun feedItems(query: String): List<FeedItem> {
        val fetch = rawFetch(
            "$mainUrl/feed/?$query", 8_000, forceDirect = true,
            uaOverride = probeUa
        ) ?: return emptyList()
        if (fetch.code != 200 || !fetch.text.contains("<item>")) {
            lastFeedVia = "feed-${fetch.code}"
            return emptyList()
        }
        feedOk = true
        lastFeedVia = "feed"
        fun unesc(t: String): String = t
            .replace("&amp;", "&").replace("&quot;", "\"")
            .replace("&#8211;", "-").replace("&#8230;", "...")
            .replace("&lt;", "<").replace("&gt;", ">")
            .replace(Regex("""&#\d+;"""), "").trim()
        return Regex("""<item>(.*?)</item>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(fetch.text).mapNotNull { m ->
                val it = m.groupValues[1]
                val title = Regex("""<title>(.*?)</title>""",
                    RegexOption.DOT_MATCHES_ALL).find(it)
                    ?.groupValues?.get(1)?.let { unesc(it) }
                    ?: return@mapNotNull null
                val link = Regex("""<link>(.*?)</link>""")
                    .find(it)?.groupValues?.get(1)?.trim()
                    ?: return@mapNotNull null
                if (link.contains("/news/")) return@mapNotNull null
                val pub = Regex("""<pubDate>(.*?)</pubDate>""")
                    .find(it)?.groupValues?.get(1).orEmpty()
                val cats = Regex(
                    """<category[^>]*>(?:<!\[CDATA\[)?(.*?)(?:\]\]>)?</category>"""
                ).findAll(it).map { unesc(it.groupValues[1]) }.toList()
                val desc = Regex(
                    """<description><!\[CDATA\[(.*?)\]\]>""",
                    RegexOption.DOT_MATCHES_ALL
                ).find(it)?.groupValues?.get(1)?.let { unesc(it) }
                    .orEmpty()
                FeedItem(cleanTitle(title), link, pub, cats, desc)
            }.toList()
    }

    /** v12 keyless poster for a feed card: IMDb suggestion
     *  endpoint (no key), exact normalized title match, year
     *  must agree when the card carries one. Query prefers the
     *  Latin title inside the slug (foreign films), else the
     *  cleaned Arabic title. Poster host m.media-amazon.com
     *  verified live 200 image/jpeg, no referer needed.
     *  Returns null on any miss — never a wrong poster. */
    private fun lookupPoster(title: String, link: String): String? {
        val year = Regex("""(19|20)\d{2}""").find(title)?.value
        val slug = runCatching {
            java.net.URLDecoder.decode(
                link.trim('/').substringAfterLast('/'), "UTF-8"
            )
        }.getOrDefault("")
        val latin = slug.split('-').filter {
            it.matches(Regex("[A-Za-z0-9']+"))
        }.joinToString(" ").trim()
        val arabic = stripSeriesTitle(title)
            .replace(Regex("""\s+(19|20)\d{2}\s*$"""), "").trim()
        val query = when {
            latin.length >= 3 -> latin
            arabic.isNotBlank() -> arabic
            else -> return null
        }
        val cacheKey = normKey(query) + "|" + (year ?: "")
        posterCache[cacheKey]?.let { return it }
        val url = "https://v3.sg.media-imdb.com/suggestion/x/" +
            java.net.URLEncoder.encode(query.lowercase(), "UTF-8")
                .replace("+", "%20") + ".json"
        val fetch = rawFetch(url, 5_000, forceDirect = true)
            ?: return null
        if (fetch.code != 200) return null
        val arr = runCatching {
            org.json.JSONObject(fetch.text).optJSONArray("d")
        }.getOrNull() ?: return null
        val want = normKey(query)
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("l")
            if (normKey(name) != want) continue
            val y = o.optInt("y", -1)
            if (year != null && y > 0 &&
                kotlin.math.abs(y - year.toInt()) > 1
            ) continue
            val img = o.optJSONObject("i")
                ?.optString("imageUrl")?.ifBlank { null }
                ?: continue
            posterCache[cacheKey] = img
            return img
        }
        return null
    }

    /** Resolve feed posters in parallel, bounded ~7 s total;
     *  misses stay null (grey) rather than blocking the row. */
    private fun feedPosters(items: List<FeedItem>): Map<String, String> {
        val futures = items.take(18).map { item ->
            item.link to fetchPool.submit(
                java.util.concurrent.Callable {
                    lookupPoster(item.title, item.link)
                }
            )
        }
        val out = HashMap<String, String>()
        val waitUntil = System.currentTimeMillis() + 7_000L
        for ((link, f) in futures) {
            val remaining = waitUntil - System.currentTimeMillis()
            if (remaining <= 0) break
            val poster = runCatching {
                f.get(remaining, java.util.concurrent.TimeUnit.MILLISECONDS)
            }.getOrNull()
            if (poster != null) out[link] = poster
        }
        return out
    }

    private fun feedCards(items: List<FeedItem>): List<SearchResponse> {
        val posters = feedPosters(items)
        val out = mutableListOf<SearchResponse>()
        val posterIndexByKey = HashMap<String, Int>()
        for (item in items) {
            val isSeries = item.link.contains("/selary/") ||
                item.title.contains("الحلقة") ||
                item.cats.any {
                    it.contains("مسلسل") || it.contains("برامج") ||
                        it.contains("رمضان")
                } || (item.title.startsWith("مسلسل") ||
                    item.title.startsWith("برنامج"))
            if (!isSeries) {
                out += buildCard(
                    item.title, item.link, posters[item.link], null, false
                )
                continue
            }
            val core = stripSeriesTitle(item.title).ifBlank { item.title }
            val key = normKey(core)
            if (!posterIndexByKey.containsKey(key)) {
                posterIndexByKey[key] = out.size
                out += buildCard(
                    core, item.link, posters[item.link], null, true,
                    animeHint = isAnimeTitle(item.title)
                )
            }
        }
        return out
    }

    /** Feed query for a home section, or null. أحدث الإضافات
     *  merges the main category feeds by pubDate (main feed is
     *  news-only); الأكثر مشاهدة uses comment_count order. */
    private fun sectionFeedItems(data: String, page: Int): List<FeedItem> {
        val slug = try {
            java.net.URLDecoder.decode(
                data.removePrefix("$mainUrl/category/")
                    .trim('/'), "UTF-8"
            )
        } catch (_: Exception) { "" }
        return when {
            data.contains(encSeg("الاحدث")) -> {
                val merged = listOf(
                    "افلام-اجنبية", "افلام-عربية", "رمضان-2026"
                ).flatMap { catSlug ->
                    feedItems(
                        "category_name=${encSeg(catSlug)}&paged=$page"
                    )
                }
                merged.sortedByDescending { it.pubDate }
                    .distinctBy { it.link }.take(18)
            }
            data.contains(encSeg("الاكثر-مشاهدة")) ->
                feedItems("orderby=comment_count&paged=$page")
            slug.isNotBlank() && data.contains("/category/") ->
                feedItems("category_name=${encSeg(slug)}&paged=$page")
            else -> emptyList()
        }
    }

    /** Last home row: fetches nothing, renders per-section records. */
    private fun diagnosticRow(request: MainPageRequest): HomePageResponse {
        val cards = mutableListOf<SearchResponse>()
        val contentSections = mainPage.filter { it.data != diagData }
        val recorded = contentSections.count { diagRecords.containsKey(it.data) }
        cards += diagCard(
            "تشخيص CimaNow v12 | جلسة | records=$recorded/${contentSections.size} | " +
                "dev=${if (isTv) "TV" else "PH"} | cookie=${if (hasPersistedCookie()) "yes" else "no"} | " +
                "manual=${if (hasManualCookie()) "yes" else "no"} | " +
                "cooldown=${cooldownRemainingSec()}s | solves=${solveAttemptCount()} | " +
                "proxy=${proxyCount()} | directBlocked=${directBlockedSec()}s | " +
                "feed=${if (feedOk) "ok" else lastFeedVia} | render=$renderAttempts | " +
                "firstRow=${if (firstRowElapsedMs < 0) "?" else "${firstRowElapsedMs / 1000}s"} | " +
                "consecFail=$homeConsecFail | solvedMode=${if (System.currentTimeMillis() < solvedModeUntilMs) "on" else "off"}",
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
        // v8 first-paint budget: plain first (6 s) on every row;
        // with 19 content rows a challenged row — including the
        // first — may pay one bounded solve (45 s cap, 60 s
        // failure cooldown) instead of painting a DIAG card.
        // TV stays plain-only (WebView solve burns there).
        var callIndex = 0
        var allowHomeSolve = false
        val state = synchronized(sectionStates) {
            if (page <= 1) {
                if (t0 - homeLastCallMs > 60_000L) {
                    homeCalls = 0; homeConsecFail = 0
                    plainProvenBadUntilMs = 0L
                    homeFirstCallMs = t0
                    firstRowElapsedMs = -1L
                }
                homeLastCallMs = t0
                homeCalls++
                callIndex = homeCalls
                // v12: solve/render on EVERY row — v11 allowed
                // it only on call 1, so a session dying at row 3
                // stranded all later rows on grey feed cards.
                // Cooldowns + hard deadlines bound the burns.
                allowHomeSolve = !isTv
            }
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
            val budgetMs = if (page <= 1) HOME_SECTION_BUDGET_MS else 15_000L
            val maxFetches = if (page <= 1) 2 else 3
            while (fresh.size < 10 && fetches < maxFetches &&
                (fetches == 0 || System.currentTimeMillis() - t0 < budgetMs)
            ) {
                val sitePage = state.nextSitePage
                val fetch = fetchSite(
                    sectionUrl(request.data, sitePage),
                    allowSolve = if (page <= 1) allowHomeSolve else !isTv,
                    plainTimeoutSec = HOME_PLAIN_TIMEOUT_SEC,
                    // v11 hard row deadline: first row may pay
                    // harvest/render once; later rows stay light.
                    deadlineMs = t0 + if (page <= 1 && callIndex <= 2) {
                        35_000L
                    } else 25_000L
                )
                fetches++
                if (fetch == null) break
                lastVia = fetch.via; lastCode = fetch.code
                lastBytes = fetch.text.toByteArray(Charsets.UTF_8).size
                lastTitle = pageTitleOf(fetch.text)
                if (fetch.code != 200 || isChallengeText(fetch.text)) break
                val doc = Jsoup.parse(fetch.text, request.data)
                val cards = parseCards(doc)
                if (cards.isEmpty()) {
                    // v12: 200 with zero cards = warning/soft-block
                    // shape. Do not advance the cursor; kill the
                    // render session that served it and retry once
                    // through the remaining routes.
                    renderOkUntilMs = 0L
                    if (fetches < maxFetches) continue
                    break
                }
                // v7: cursor advances only on a real content page;
                // a failed fetch must not skip a site page.
                state.nextSitePage = sitePage + 1
                parsedTotal += cards.size
                var freshHere = 0
                for (card in cards) {
                    val core = stripSeriesTitle(card.name).ifBlank { card.name }
                    if (!state.seen.add(card.url)) continue
                    if ((card.type == TvType.TvSeries || card.type == TvType.Anime) &&
                        !state.seenSeries.add(normKey(core))
                    ) continue
                    fresh += card; freshHere++
                }
                hasNext = cards.isNotEmpty() && hasNextPage(doc, sitePage)
                // v7 (panel: fewer requests): fetch-ahead only when
                // the page parsed cards but every one was a
                // duplicate. A row with fresh posters stops at one
                // request; sideways scroll loads the next page.
                if (!hasNext) break
                if (freshHere > 0 && page <= 1) break
                if (freshHere == 0 && cards.isEmpty()) break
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
            if (callIndex == 1) firstRowElapsedMs = System.currentTimeMillis() - t0
            // v7: no breaker, no solve mark. The consecutive count
            // is diagnostic only and resets on any success; every
            // row plain-fetches and can recover on scroll/reopen.
            if (stateWord == "content" || stateWord == "zero-cards") {
                homeConsecFail = 0
            } else {
                homeConsecFail++
            }
        }
        // v11 feed fallback: HTML routes failed — real titles
        // from the RSS feed beat a DIAG card. Sideways pages
        // keep paging the feed once in feed mode.
        if (fresh.isEmpty() && (page <= 1 || state.feedMode)) {
            val feedPage = if (page <= 1) 1 else state.feedPage
            val items = runCatching {
                sectionFeedItems(request.data, feedPage)
            }.getOrDefault(emptyList())
            if (items.isNotEmpty()) {
                state.feedMode = true
                state.feedPage = feedPage + 1
                val cards = feedCards(items).filter { card ->
                    val core = stripSeriesTitle(card.name)
                        .ifBlank { card.name }
                    state.seen.add(card.url) &&
                        (card.type == TvType.Movie ||
                            state.seenSeries.add(normKey(core)))
                }
                if (page <= 1) {
                    diagRecords[request.data] = DiagRecord(
                        request.name, 200, items.size, items.size,
                        cards.size, "content-feed", "feed", "",
                        "", System.currentTimeMillis() - t0
                    )
                    if (callIndex == 1) {
                        firstRowElapsedMs =
                            System.currentTimeMillis() - t0
                    }
                    homeConsecFail = 0
                }
                return newHomePageResponse(
                    request.name, cards, items.size >= 10
                )
            }
        }
        if (fresh.isEmpty() && page <= 1) {
            // v7: the DIAG card opens this section's own record.
            // v6 pointed it at /home/ — the landing fallback itself
            // — so tapping it showed "no title (landing fallback?)"
            // instead of the evidence.
            val sectionIndex = mainPage.filter { it.data != diagData }
                .indexOfFirst { it.data == request.data }
            val diag = diagCard(
                "تشخيص CimaNow v12 | ${request.name} | code=$lastCode | via=$lastVia | dev=${if (isTv) "TV" else "PH"}",
                sectionIndex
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
        val q = java.net.URLEncoder.encode(query.trim(), "UTF-8")
        val url = "$mainUrl/?s=$q" + if (page > 1) "&page=$page" else ""
        val fetch = fetchSite(
            url, allowSolve = !isTv, plainTimeoutSec = 6L,
            deadlineMs = System.currentTimeMillis() + 35_000L
        )
        if (fetch == null || fetch.code != 200 ||
            isChallengeText(fetch.text)
        ) {
            // v11 feed search fallback (news filtered in parser).
            val items = runCatching {
                feedItems("s=$q&paged=$page")
            }.getOrDefault(emptyList())
            if (items.isNotEmpty()) {
                return feedCards(items)
                    .toNewSearchResponseList(items.size >= 10)
            }
            return emptyList<SearchResponse>()
                .toNewSearchResponseList(false)
        }
        val doc = Jsoup.parse(fetch.text, url)
        val cards = parseCards(doc)
        if (cards.isEmpty()) {
            // v12: zero-card 200 (warning shape) -> feed search.
            renderOkUntilMs = 0L
            val items = runCatching {
                feedItems("s=$q&paged=$page")
            }.getOrDefault(emptyList())
            if (items.isNotEmpty()) {
                return feedCards(items)
                    .toNewSearchResponseList(items.size >= 10)
            }
        }
        val hasNext = cards.isNotEmpty() && hasNextPage(doc, page)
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
        Regex("""\sج(\d{1,2})(?:\s|$)""").find(" $title ")?.let {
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

    /** Episode ordinal words (longest first so عشر compounds win over
     *  their single-word prefixes). 751 census posts carry the
     *  ordinal only, with no digits anywhere. */
    private val episodeOrdinals = listOf(
        "الحادية والعشرون" to 21, "الثانية والعشرون" to 22,
        "الثالثة والعشرون" to 23, "الرابعة والعشرون" to 24,
        "الخامسة والعشرون" to 25, "السادسة والعشرون" to 26,
        "السابعة والعشرون" to 27, "الثامنة والعشرون" to 28,
        "التاسعة والعشرون" to 29, "الحادية عشر" to 11,
        "الثانية عشر" to 12, "الثالثة عشر" to 13, "الرابعة عشر" to 14,
        "الخامسة عشر" to 15, "السادسة عشر" to 16, "السابعة عشر" to 17,
        "الثامنة عشر" to 18, "التاسعة عشر" to 19, "العشرون" to 20,
        "الثلاثون" to 30, "الاولي" to 1, "الأولى" to 1, "الاولى" to 1,
        "الثانية" to 2, "الثالثة" to 3, "الرابعة" to 4, "الخامسة" to 5,
        "السادسة" to 6, "السابعة" to 7, "الثامنة" to 8, "التاسعة" to 9,
        "العاشرة" to 10
    )

    /** Episode number from every shape the site uses: spaceless
     *  الحلقةNN in card text (li episode is <em>الحلقة</em>NN),
     *  الحلقة-N slugs, compact جN-حN slugs (9,377 census posts), and
     *  ordinal-only titles/slugs. v2 required الحلقة + space or
     *  الحلقة-N and collected zero for compact-slug series. */
    private fun episodeNumOf(text: String, slug: String): Int? {
        Regex("""الحلقة\s*(\d{1,4})""").find(text)
            ?.let { return it.groupValues[1].toIntOrNull() }
        Regex("""الحلقة-(\d{1,4})""").find(slug)
            ?.let { return it.groupValues[1].toIntOrNull() }
        Regex("""-ح(\d{1,4})(?:-|$)""").find(slug)
            ?.let { return it.groupValues[1].toIntOrNull() }
        val flat = text + " " + slug.replace("-", " ")
        for ((word, num) in episodeOrdinals) {
            if (flat.contains("الحلقة $word")) return num
        }
        return null
    }

    private fun seasonFromSlug(slug: String): Int? =
        Regex("""-ج(\d{1,2})-ح\d+""").find(slug)?.groupValues?.get(1)?.toIntOrNull()

    private var cachedDetailUrl: String? = null
    private var cachedDetailText: String? = null

    private suspend fun diagLoadPage(url: String, title: String, plotText: String): LoadResponse =
        newMovieLoadResponse(title, url, TvType.Movie, url) {
            posterUrl = null; plot = plotText
        }

    override suspend fun load(url: String): LoadResponse {
        // Diagnostic-row cards: tap opens the full record as text.
        if (url.startsWith("https://127.0.0.1/cimanow-diag/")) {
            val index = url.removePrefix("https://127.0.0.1/cimanow-diag/")
                .toIntOrNull() ?: -1
            val contentSections = mainPage.filter { it.data != diagData }
            val plotText = if (index < 0) {
                val recorded = contentSections.count { diagRecords.containsKey(it.data) }
                "تشخيص CimaNow v12 | جلسة\nrecords=$recorded/${contentSections.size}\n" +
                    "dev=${if (isTv) "TV" else "PH"}\ncookie=${if (hasPersistedCookie()) "yes" else "no"}\n" +
                    "cooldown=${cooldownRemainingSec()}s\nsolves=${solveAttemptCount()}\n" +
                    "proxy=${proxyCount()} directBlocked=${directBlockedSec()}s\n" +
                    "mainUrl=$mainUrl"
            } else {
                val section = contentSections.getOrNull(index)
                val rec = section?.let { diagRecords[it.data] }
                if (section == null || rec == null) {
                    "pending | no fetch recorded | ${section?.name ?: "?"}"
                } else {
                    "تشخيص CimaNow v12 | ${rec.name}\ncode=${rec.code}\nbytes=${rec.bytes}\n" +
                        "parsed=${rec.parsed}\nfresh=${rec.fresh}\nstate=${rec.state}\n" +
                        "via=${rec.via}\ntitle=${rec.title}\nerror=${rec.error}\n" +
                        "elapsed=${rec.elapsedMs}ms\nurl=${section.data}"
                }
            }
            return diagLoadPage(url, "تشخيص CimaNow v12", plotText)
        }
        // v5: reopening a collected series is instant (30 min cache).
        seriesKeyByUrl[url]?.let { key ->
            seriesCache[key]?.let { cached ->
                if (System.currentTimeMillis() - cached.ts < SERIES_CACHE_TTL_MS) {
                    return newTvSeriesLoadResponse(
                        cached.displayTitle, url,
                        if (cached.anime) TvType.Anime else TvType.TvSeries,
                        cached.episodes
                    ) {
                        posterUrl = cached.poster
                        this.plot = "الحلقات المجمعة: ${cached.episodes.size} | المواسم: " +
                            cached.episodes.mapNotNull { it.season }.distinct()
                                .sorted().joinToString("، ") +
                            (cached.basePlot?.let { "\n$it" } ?: "")
                        this.year = cached.year
                        this.recommendations = cached.recommendations
                        trailers = cached.trailers
                    }
                }
            }
        }
        val fetch = fetchSite(
            url, allowSolve = true, plainTimeoutSec = 6L,
            deadlineMs = System.currentTimeMillis() + 40_000L
        )
        if (fetch == null || fetch.code != 200 || isChallengeText(fetch.text)) {
            // v11 feed load fallback: episodes from feed search
            // by series core (bounded), so a feed card still
            // opens its episode list when HTML is gated.
            val slugTitle = try {
                java.net.URLDecoder.decode(url, "UTF-8")
                    .substringAfterLast("cimanow.cc/")
                    .trim('/').replace("-", " ")
            } catch (_: Exception) { "" }
            val coreGuess = stripSeriesTitle(slugTitle)
                .replace(Regex("""\s*الحلقة.*$"""), "").trim()
            if (coreGuess.length >= 3 && !url.contains("فيلم")) {
                val q = java.net.URLEncoder.encode(coreGuess, "UTF-8")
                val episodes = mutableListOf<Episode>()
                val seenEp = HashSet<Pair<Int, Int>>()
                for (feedPage in 1..10) {
                    val items = runCatching {
                        feedItems("s=$q&paged=$feedPage")
                    }.getOrDefault(emptyList())
                    if (items.isEmpty()) break
                    for (item in items) {
                        val slug = try {
                            java.net.URLDecoder.decode(item.link, "UTF-8")
                        } catch (_: Exception) { item.link }
                        val epNum = episodeNumOf(item.title, slug)
                            ?: continue
                        if (!normKey(item.title)
                                .contains(normKey(coreGuess)) &&
                            !normKey(slug).contains(normKey(coreGuess))
                        ) continue
                        val season = seasonOfOrNull(item.title)
                            ?: seasonFromSlug(slug) ?: 1
                        if (!seenEp.add(season to epNum)) continue
                        episodes += newEpisode(item.link) {
                            this.season = season
                            this.episode = epNum
                            this.name = "الحلقة $epNum"
                        }
                    }
                    if (items.size < 10) break
                }
                if (episodes.isNotEmpty()) {
                    episodes.sortWith(
                        compareBy({ it.season ?: 1 }, { it.episode ?: 0 })
                    )
                    return newTvSeriesLoadResponse(
                        coreGuess, url, TvType.TvSeries, episodes
                    ) {
                        posterUrl = null
                        this.plot = "الحلقات المجمعة: ${episodes.size}" +
                            " (من خلاصة الموقع؛ التشغيل يحتاج فتح " +
                            "صفحة الحلقة)"
                    }
                }
            }
            return diagLoadPage(
                url, "تشخيص CimaNow v12 | تعذر فتح التفاصيل",
                "code=${fetch?.code ?: -1}\nvia=${fetch?.via ?: "null"}\n" +
                    "dev=${if (isTv) "TV" else "PH"}\nurl=$url\n" +
                    "جرّب ترس ⚙ الإضافة: مرّر تحقق الموقع مرة واحدة " +
                    "ثم أعد الفتح"
            )
        }
        val doc = Jsoup.parse(fetch.text, url)
        val rawTitle = doc.selectFirst("meta[property=\"og:title\"]")?.attr("content")?.trim()
            ?: doc.selectFirst("h1")?.text()?.trim()
            ?: doc.title()
        val title = cleanTitle(rawTitle)
        if (title.isBlank() || title.contains("Just a moment") ||
            title.contains("عندما يكون للمشاهدة")
        ) {
            return diagLoadPage(
                url, "تشخيص CimaNow v12 | تعذر فتح التفاصيل",
                "no title (landing fallback?)\ndev=${if (isTv) "TV" else "PH"}\nurl=$url"
            )
        }
        // v6: cache the detail text for loadLinks only once it is
        // proven a real detail page, never a landing fallback.
        cachedDetailUrl = url; cachedDetailText = fetch.text
        val poster = fixUrlNull(doc.selectFirst("meta[property=\"og:image\"]")?.attr("content"))
            ?: posterFrom(doc.selectFirst("article picture img"))
            ?: posterFrom(doc.selectFirst("article img"))
        val plot = doc.selectFirst("li[aria-label=story] p")?.text()?.trim()?.ifBlank { null }
            ?: doc.selectFirst("meta[name=\"description\"]")?.attr("content")?.trim()?.ifBlank { null }
            ?: doc.selectFirst("meta[property=\"og:description\"]")?.attr("content")?.trim()?.ifBlank { null }
        val year = doc.selectFirst("a[href*=release-year]")?.text()
            ?.let { Regex("""(19|20)\d{2}""").find(it)?.value?.toIntOrNull() }
            ?: Regex("""(19|20)\d{2}""").find(title)?.value?.toIntOrNull()
        val actors = doc.select("a[href*=\"/actor/\"]").map { it.text().trim() }
            .filter { it.isNotBlank() }.distinct()
        val category = doc.selectFirst("article li a[href*=category]")?.text().orEmpty()
        val isHub = url.contains("/selary/")
        val core = seriesCore(title) ?: title
        val coreKey = normKey(
            core.removePrefix("مسلسل").removePrefix("برنامج").removePrefix("انمي").trim()
        )

        class Collected(val season: Int, val ep: Int?, val variant: String, val title: String, val href: String)
        val collected = mutableListOf<Collected>()
        val seenHrefs = HashSet<String>()
        val seenTriples = HashSet<Triple<Int, Int, String>>()
        fun addCollected(season: Int, ep: Int?, variant: String, epTitle: String, href: String) {
            if (!seenHrefs.add(href)) return
            if (ep != null && !seenTriples.add(Triple(season, ep, variant))) return
            collected += Collected(season, ep, variant, epTitle, href)
        }

        /** Episode anchors on a hub/detail/search page, grouped by URL
         *  with the most informative variant winning (Brestj lesson: an
         *  info-less anchor must never poison the seen set). All
         *  anchors are scanned; an anchor counts when it carries an
         *  episode number AND (it sits in the episodes-list scope OR
         *  its text/slug matches this series core), so related-series
         *  cards never pollute the list and a scoped widget can never
         *  starve collection (the v2 scoped trap). */
        fun collectEpisodes(d: Document, hubSeason: Int?) {
            val scopedHrefs = d.select(
                "div.episodes-list a[href], ul.episodes a[href], div.season-episode a[href], " +
                    ".episode-item a[href], div.episode a[href]"
            ).map { fixUrl(it.attr("href")).trim() }.toHashSet()
            var trackedSeason: Int? = hubSeason
            val byUrl = LinkedHashMap<String, MutableList<Triple<Int?, Int?, String>>>()
            for (el in d.select("a[href]")) {
                val href = fixUrl(el.attr("href")).trim()
                if (href.isBlank() || href.contains("/selary/") ||
                    href.contains("/category/") || href.contains("freex2line") ||
                    href.contains("/actor/") || href.contains("/release-year/")
                ) continue
                val text = cleanTitle(
                    el.attr("title").ifBlank { el.text() }
                        .ifBlank { el.selectFirst("img")?.attr("alt").orEmpty() }
                )
                val slug = try {
                    java.net.URLDecoder.decode(href, "UTF-8")
                } catch (_: Exception) { href }
                val epNum = episodeNumOf(text, slug)
                if (epNum == null) {
                    // Season tab headings carry no episode number.
                    if (text.contains("الموسم")) seasonOfOrNull(text)?.let { trackedSeason = it }
                    continue
                }
                if (href !in scopedHrefs && coreKey.length >= 3 &&
                    !normKey(text).contains(coreKey) && !normKey(slug).contains(coreKey)
                ) continue
                val season = seasonOfOrNull(text) ?: seasonFromSlug(slug)
                    ?: trackedSeason ?: hubSeason ?: 1
                byUrl.getOrPut(href) { mutableListOf() } +=
                    Triple(epNum, season, text + " " + slug)
            }
            for ((href, variants) in byUrl) {
                val best = variants.maxByOrNull { it.third.length } ?: continue
                addCollected(best.second ?: 1, best.first, variantOf(best.third), best.third, href)
            }
        }

        val hubSeason = seasonOfOrNull(title)
        collectEpisodes(doc, hubSeason)
        val looksSeries = isHub || collected.isNotEmpty() ||
            category.contains("مسلسل") || category.contains("برامج") ||
            title.contains("الحلقة") || doc.text().contains("الحلقات")
        // Strong series shape: a hub, a series/program category, or an
        // episode title. Such a load must never fall back to a Movie
        // label even when collection finds nothing (v2 screenshot:
        // مسلسل الكبير اوى ج6 opened as فيلم).
        val seriesShaped = isHub || category.contains("مسلسل") ||
            category.contains("برامج") || title.contains("الحلقة")

        // Sibling merge via search: other season hubs (ج1/ج2) and
        // episode posts the hub strip may not list. The site pager
        // uses &page=N; &paged=N returns the landing fallback with
        // zero cards (proven live 2026-12-31), which silently ended
        // the v3 merge after page 1 (الكبير اوي: season 8 eps 13-30
        // only, other seasons missing). 18 cards/page, so bound 16
        // pages (288 cards) under a 75 s deadline; no zero-new early
        // stop (Brestj v17 lesson); landing fallback ends the merge.
        // Solve only on the first merge page: a solved clearance
        // persists as a cookie for the rest, and one failed solve
        // must not burn per page.
        // Expected episode counts the site itself names
        // («الموسم N (X حلقة)» hub/season tabs). When the collected
        // set reaches them, the merge exits early instead of paging
        // to the bound (Brestj lightness: hub-first, merge only to
        // complete what is missing).
        val expectedBySeason = HashMap<Int, Int>()
        fun scanExpected(d: Document) {
            for (m in Regex("""الموسم\s*(\d{1,2})\s*\(\s*(\d{1,3})\s*حلقة""")
                .findAll(d.text())) {
                val season = m.groupValues[1].toIntOrNull() ?: continue
                val count = m.groupValues[2].toIntOrNull() ?: continue
                if (count > (expectedBySeason[season] ?: 0)) {
                    expectedBySeason[season] = count
                }
            }
        }
        scanExpected(doc)
        // Site-named expected set reached (variant-blind; gates
        // the series cache in v6).
        fun expectedMet(): Boolean {
            if (expectedBySeason.isEmpty()) return false
            val have = HashMap<Int, HashSet<Int>>()
            for (c in collected) {
                if (c.ep != null) have.getOrPut(c.season) { HashSet() } += c.ep
            }
            return expectedBySeason.all { (season, count) ->
                (have[season]?.size ?: 0) >= count
            }
        }
        fun collectionComplete(): Boolean {
            // Variant uploads (مدبلج + مترجم) double the set beyond
            // the site count; never early-exit while variants exist.
            if (collected.any { it.variant.isNotBlank() }) return false
            return expectedMet()
        }

        // v6: true only when the merge walked every page it meant
        // to walk with no failed fetch left unrecovered. Gates the
        // series cache (investigation fix 5): a partial collection
        // must never be cached and re-served for 30 min.
        var mergeExhaustedClean = false
        if (looksSeries && !collectionComplete()) {
            var searchCore = core.removePrefix("مسلسل").removePrefix("برنامج")
                .removePrefix("انمي").trim()
                .replace(Regex("""\s+(مترجمة|مترجم|مدبلجة|مدبلج|VIP)\s*$""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\s+ج\d{1,2}\s*$"""), "")
                .replace(Regex("""\s+(19|20)\d{2}\s*$"""), "").trim()
            if (searchCore.length >= 3) {
                val siblingHubs = LinkedHashSet<String>()
                fun scanHubAnchors(d: Document) {
                    for (el in d.select("a[href*=\"/selary/\"]")) {
                        val href = fixUrl(el.attr("href")).trim()
                        if (href.isBlank() || href == url) continue
                        val slug = try {
                            java.net.URLDecoder.decode(href, "UTF-8")
                        } catch (_: Exception) { href }
                        if (coreKey.length >= 3 && normKey(slug).contains(coreKey)) {
                            siblingHubs += href
                        }
                    }
                }
                scanHubAnchors(doc)
                // Merge pages in parallel batches of 4 (panel cap).
                // Page 1 goes through fetchSite so one bounded solve
                // can seed the clearance cookie; the rest are plain
                // parallel fetches. &page=N is the site pager
                // (&paged=N is the landing fallback, v4 lesson). No
                // zero-new stop (Brestj v17 lesson).
                // v6 fix 1: the merge deadline starts AFTER page 1.
                // v5 set it before fetchSite(page 1), whose solve
                // may burn up to 70 s — a >=30 s solve ate the whole
                // merge budget and zeroed pages 2-6 (الكبير اوى from
                // Ramadan: season 8 eps 13-30 only).
                val encCore = java.net.URLEncoder.encode(searchCore, "UTF-8")
                fun searchPageUrl(page: Int) =
                    "$mainUrl/?s=$encCore" + if (page > 1) "&page=$page" else ""
                var totalPages = 1
                var pagerKnown = false
                var firstPageOk = false
                val first = fetchSite(
                    searchPageUrl(1), allowSolve = !isTv, plainTimeoutSec = 6L
                )
                if (first != null && first.code == 200 &&
                    !isChallengeText(first.text) &&
                    !first.text.contains("عندما يكون للمشاهدة")
                ) {
                    firstPageOk = true
                    val firstDoc = Jsoup.parse(first.text, searchPageUrl(1))
                    collectEpisodes(firstDoc, null)
                    scanHubAnchors(firstDoc)
                    scanExpected(firstDoc)
                    // v6 fix 4: pager max from DOM anchors (Jsoup
                    // entity-decodes hrefs); the raw-text regex
                    // missed WP-escaped &#038;page= links. Raw text
                    // (both spellings) stays as fallback.
                    val domPagerMax = firstDoc.select("a[href]").mapNotNull { el ->
                        Regex("""[?&]page=(\d+)""").find(el.attr("href"))
                            ?.groupValues?.get(1)?.toIntOrNull()
                    }.maxOrNull() ?: 1
                    val rawPagerMax = Regex("""(?:&|&#038;)page=(\d+)""")
                        .findAll(first.text)
                        .mapNotNull { it.groupValues[1].toIntOrNull() }
                        .maxOrNull() ?: 1
                    val pagerMax = maxOf(domPagerMax, rawPagerMax)
                    totalPages = minOf(maxOf(pagerMax, 1), 16)
                    pagerKnown = pagerMax > 1 || !hasNextPage(firstDoc, 1)
                    if (!pagerKnown && hasNextPage(firstDoc, 1)) totalPages = 16
                }
                val mergeDeadlineMs = System.currentTimeMillis() + 30_000
                var walkFailed = !firstPageOk
                var sawLastPage = false
                fun ingestSearchPage(page: Int, res: SiteFetch?): Boolean {
                    if (res == null || res.code != 200 ||
                        isChallengeText(res.text) ||
                        res.text.contains("عندما يكون للمشاهدة")
                    ) return false
                    val pageDoc = Jsoup.parse(res.text, searchPageUrl(page))
                    collectEpisodes(pageDoc, null)
                    scanHubAnchors(pageDoc)
                    scanExpected(pageDoc)
                    if (!hasNextPage(pageDoc, page)) sawLastPage = true
                    return true
                }
                var nextPage = 2
                while (nextPage <= totalPages && !collectionComplete() &&
                    System.currentTimeMillis() < mergeDeadlineMs
                ) {
                    val batchEnd = minOf(nextPage + 3, totalPages)
                    val batchPages = (nextPage..batchEnd).toList()
                    val results = parallelSiteFetch(
                        batchPages.map { searchPageUrl(it) },
                        6_000, mergeDeadlineMs
                    )
                    val failedPages = mutableListOf<Int>()
                    for ((idx, page) in batchPages.withIndex()) {
                        if (!ingestSearchPage(page, results.getOrNull(idx))) {
                            failedPages += page
                        }
                    }
                    // v6 fix 2: sequential retry of failed batch
                    // pages through fetchSite (one bounded solve;
                    // the 60 s cooldown prevents per-page solve
                    // burns). v5 dropped a challenged batch silently
                    // and broke the merge; v4's sequential walk had
                    // no such gate. Cost is failure-path only.
                    for (page in failedPages) {
                        if (collectionComplete()) break
                        if (System.currentTimeMillis() >= mergeDeadlineMs) {
                            walkFailed = true
                            break
                        }
                        val retry = fetchSite(
                            searchPageUrl(page), allowSolve = !isTv,
                            plainTimeoutSec = 6L
                        )
                        if (!ingestSearchPage(page, retry)) walkFailed = true
                    }
                    nextPage = batchEnd + 1
                    if (sawLastPage && !pagerKnown) break
                }
                if (!collectionComplete() && siblingHubs.isNotEmpty()) {
                    val hubUrls = siblingHubs.take(8)
                    val hubResults =
                        parallelSiteFetch(hubUrls, 6_000, mergeDeadlineMs)
                    val failedHubs = mutableListOf<String>()
                    fun ingestHub(hubUrl: String, res: SiteFetch?): Boolean {
                        if (res == null || res.code != 200 ||
                            isChallengeText(res.text) ||
                            res.text.contains("عندما يكون للمشاهدة")
                        ) return false
                        val hubDoc = Jsoup.parse(res.text, hubUrl)
                        val hubTitle = cleanTitle(
                            hubDoc.selectFirst("meta[property=\"og:title\"]")
                                ?.attr("content") ?: hubDoc.title()
                        )
                        collectEpisodes(hubDoc, seasonOfOrNull(hubTitle))
                        scanExpected(hubDoc)
                        return true
                    }
                    for ((idx, hubUrl) in hubUrls.withIndex()) {
                        if (!ingestHub(hubUrl, hubResults.getOrNull(idx))) {
                            failedHubs += hubUrl
                        }
                    }
                    for (hubUrl in failedHubs) {
                        if (collectionComplete()) break
                        if (System.currentTimeMillis() >= mergeDeadlineMs) {
                            walkFailed = true
                            break
                        }
                        val retry = fetchSite(
                            hubUrl, allowSolve = !isTv, plainTimeoutSec = 6L
                        )
                        if (!ingestHub(hubUrl, retry)) walkFailed = true
                    }
                }
                mergeExhaustedClean = !walkFailed &&
                    (collectionComplete() || nextPage > totalPages || sawLastPage)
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
            .filter {
                it.url != url &&
                    normKey(stripSeriesTitle(it.name)) != normKey(stripSeriesTitle(core))
            }
            .take(20)
        val displayTitle = if (episodes.isNotEmpty() || seriesShaped) core else title
        val siteTrailer = doc.selectFirst("iframe[src*=\"youtube.com/embed/\"]")?.attr("src")
        return if (episodes.isNotEmpty() && looksSeries) {
            val trailerList =
                trailerFor(displayTitle, isSeries = true, siteTrailer = siteTrailer)
            // v6 fix 5: cache only a complete or cleanly exhausted
            // collection. v5 cached any non-empty partial for
            // 30 min and re-served it on reopen (cache poisoning).
            if (coreKey.length >= 3 &&
                (expectedMet() ||
                    (mergeExhaustedClean && expectedBySeason.isEmpty()))
            ) {
                seriesCache[coreKey] = CachedSeries(
                    System.currentTimeMillis(), displayTitle, poster, plot,
                    year, isAnimeTitle(title), episodes, recommendations,
                    trailerList
                )
                seriesKeyByUrl[url] = coreKey
            }
            newTvSeriesLoadResponse(
                displayTitle, url,
                if (isAnimeTitle(title)) TvType.Anime else TvType.TvSeries,
                episodes
            ) {
                posterUrl = poster
                this.plot = "الحلقات المجمعة: ${episodes.size} | المواسم: " +
                    episodes.mapNotNull { it.season }.distinct().sorted()
                        .joinToString("، ") +
                    (plot?.let { "\n$it" } ?: "")
                this.year = year
                this.recommendations = recommendations
                trailers = trailerList
            }
        } else if (seriesShaped) {
            // Series/program hub whose episodes could not be collected
            // (challenge or markup variant): keep the correct type and
            // name the failure, never mislabel it a Movie.
            newTvSeriesLoadResponse(
                displayTitle, url,
                if (isAnimeTitle(title)) TvType.Anime else TvType.TvSeries,
                episodes
            ) {
                posterUrl = poster; this.year = year
                this.plot = "تشخيص CimaNow v12 | لم تُجمع الحلقات من صفحة المسلسل ولا البحث" +
                    (plot?.let { "\n$it" } ?: "")
                this.recommendations = recommendations
                trailers = trailerFor(displayTitle, isSeries = true, siteTrailer = siteTrailer)
            }
        } else {
            newMovieLoadResponse(
                title, url,
                if (isAnimeTitle(title)) TvType.Anime else TvType.Movie,
                url
            ) {
                posterUrl = poster; this.plot = plot; this.year = year
                this.recommendations = recommendations
                trailers = trailerFor(title, siteTrailer = siteTrailer)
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

    /** Trailer v4: Latin/English titles only, original language,
     *  exact "official trailer" preferred. The site's own YouTube
     *  embed is used only when the title itself is Latin. */
    private suspend fun trailerFor(
        title: String,
        isSeries: Boolean = false,
        siteTrailer: String? = null
    ): MutableList<TrailerData> {
        return try {
            val latins = latinTitleCandidates(title)
                .filter { cand -> cand.any { it in 'A'..'Z' || it in 'a'..'z' } }
            if (latins.isEmpty()) return mutableListOf()
            if (!siteTrailer.isNullOrBlank()) {
                val id = Regex("""youtube\.com/embed/([A-Za-z0-9_-]{11})""")
                    .find(siteTrailer)?.groupValues?.get(1)
                if (id != null) {
                    return mutableListOf(
                        TrailerData(
                            "https://www.youtube.com/watch?v=$id",
                            "https://www.youtube.com/",
                            false
                        )
                    )
                }
            }
            val year = Regex("""(19|20)\d\d""").find(title)?.value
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
            val html = app.get(url, headers = trailerHeaders, timeout = 5).text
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
    // Playback: freex shortlink -> watching page (token gate) ->
    // encrypted page decrypt -> server list -> core.php switch ->
    // iframe embeds -> dig-first / extractor / relay last.
    // ---------------------------------------------------------------

    private fun freexLink(html: String): String? {
        val m = Regex("""https?://rm\.freex2line\.online/loadon/\?link=[A-Za-z0-9+/=_\-]+""").find(html)
            ?: Regex("""rm\.freex2line\.online/loadon/\?link=[A-Za-z0-9+/=_\-]+""").find(html)
        return m?.value?.let { if (it.startsWith("http")) it else "https://$it" }
    }

    private fun decodeB64ToString(blob: String): String? {
        return try {
            val norm = blob.replace('-', '+').replace('_', '/')
            val padded = norm + "=".repeat((4 - norm.length % 4) % 4)
            String(
                android.util.Base64.decode(padded, android.util.Base64.DEFAULT),
                Charsets.UTF_8
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun watchingUrlFromFreex(freexUrl: String): String? {
        val blob = Regex("""[?&]link=([A-Za-z0-9+/=_-]+)""").find(freexUrl)
            ?.groupValues?.getOrNull(1) ?: return null
        val decoded = decodeB64ToString(blob)?.trim() ?: return null
        return decoded.takeIf { it.startsWith("http") && it.contains("/watching/") }
    }

    /** Legacy encrypted watch page: key = sum(_oArr) or _dk1-_dk2;
     *  payload var is '@'-joined base64 digit segments, int XOR key
     *  per UTF-8 byte. */
    private fun decryptLegacy(html: String): String? {
        val key = Regex("""var\s+_oArr\s*=\s*\[([\d,\s]+)\]""").find(html)
            ?.groupValues?.getOrNull(1)
            ?.split(",")?.mapNotNull { it.trim().toIntOrNull() }?.sum()
            ?: run {
                val dk1 = Regex("""var\s+_dk1\s*=\s*(\d+);""").find(html)
                    ?.groupValues?.getOrNull(1)?.toIntOrNull()
                val dk2 = Regex("""var\s+_dk2\s*=\s*(\d+);""").find(html)
                    ?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (dk1 != null && dk2 != null) dk1 - dk2 else return null
            }
        val varMatch = Regex("""var\s+(_[a-zA-Z0-9]{5})\s*=\s*(.*?);""", RegexOption.DOT_MATCHES_ALL)
            .findAll(html)
            .firstOrNull { "@" in it.groupValues[2] }
            ?: return null
        val stringContent = Regex("""'([^']*)'""").findAll(varMatch.groupValues[2])
            .joinToString("") { it.groupValues[1] }
        val bytes = mutableListOf<Byte>()
        val codePoints = mutableListOf<Int>()
        var sawLarge = false
        for (part in stringContent.split("@")) {
            if (part.isBlank()) continue
            val decoded = try {
                String(
                    android.util.Base64.decode(part, android.util.Base64.DEFAULT),
                    Charsets.ISO_8859_1
                )
            } catch (_: Exception) {
                continue
            }
            val digits = decoded.filter { it.isDigit() }
            if (digits.isEmpty()) continue
            val num = try { digits.toInt() } catch (_: Exception) { continue }
            val value = num xor key
            if (value in 0..255) {
                bytes.add(value.toByte()); codePoints.add(value)
            } else if (value > 0) {
                sawLarge = true; codePoints.add(value)
            }
        }
        if (bytes.isEmpty() && codePoints.isEmpty()) return null
        return if (!sawLarge) {
            String(bytes.toByteArray(), Charsets.UTF_8)
        } else {
            buildString {
                for (cp in codePoints) {
                    if (cp in 0..0x10FFFF) append(String(Character.toChars(cp)))
                }
            }
        }
    }

    /** AtobConfig encrypted watch page: _cfg = atob('...').split(',')
     *  [add, mod, sub, base, hex]; payload array joined, '*'-split
     *  base64 chunks, parseInt(part[1], base), (n - sub) XOR key. */
    private fun decryptAtobConfig(html: String): String? {
        val cfgB64 = Regex("""var\s+_cfg\s*=\s*atob\('([^']+)'\)\.split\(','\)""")
            .find(html)?.groupValues?.getOrNull(1) ?: return null
        val cfg = decodeB64ToString(cfgB64)?.split(",") ?: return null
        if (cfg.size < 5) return null
        val add = cfg[0].trim().toIntOrNull() ?: return null
        val mod = cfg[1].trim().toIntOrNull() ?: return null
        val sub = cfg[2].trim().toIntOrNull() ?: return null
        val base = cfg[3].trim().toIntOrNull() ?: return null
        val hex = cfg[4].trim().toIntOrNull(16) ?: return null
        if (base !in 2..36 || mod == 0) return null
        val key = add + (hex % mod)
        val arrName = Regex("""var\s+_pLoad\s*=\s*_([A-Za-z0-9_]+)\.join\(''\)""")
            .find(html)?.groupValues?.getOrNull(1) ?: return null
        val arrBody = Regex("""var\s+_$arrName\s*=\s*\[(.*?)\];""", RegexOption.DOT_MATCHES_ALL)
            .find(html)?.groupValues?.getOrNull(1) ?: return null
        val payload = Regex("""'([^']*)'""").findAll(arrBody)
            .joinToString("") { it.groupValues[1] }
        if (payload.isBlank()) return null
        val out = StringBuilder()
        for (chunk in payload.split("*")) {
            if (chunk.isBlank()) continue
            val decoded = decodeB64ToString(chunk) ?: continue
            val parts = decoded.split("-")
            if (parts.size < 2) continue
            val n = parts[1].trim().toIntOrNull(base) ?: continue
            val cp = (n - sub) xor key
            if (cp in 0..0x10FFFF) out.append(String(Character.toChars(cp)))
        }
        return out.toString().takeIf { it.isNotBlank() }
    }

    private fun decryptWatchPage(html: String): String? {
        if (html.contains("Just a moment") || html.contains("ستوب!") ||
            html.contains("المخرج عايز كدة") || html.length < 1000
        ) return null
        if (html.contains("ul") && html.contains("id=\"watch\"")) return html
        return decryptAtobConfig(html) ?: decryptLegacy(html)
    }

    private data class WatchServer(val index: String, val postId: String, val name: String)

    private fun watchServers(decryptedHtml: String): Pair<List<WatchServer>, String?> {
        return try {
            val doc = Jsoup.parse(decryptedHtml)
            val servers = doc.select("ul#watch li[data-index][data-id]").mapNotNull {
                val index = it.attr("data-index").trim()
                val id = it.attr("data-id").trim()
                val nm = it.text().trim()
                if (index.isBlank() || id.isBlank()) null else WatchServer(index, id, nm)
            }.distinctBy { it.index }
            val embed = doc.selectFirst("ul#watch li[aria-label=embed] iframe")
                ?.attr("src")?.trim()?.takeIf { it.isNotBlank() }
                ?.let { if (it.startsWith("//")) "https:$it" else it }
            servers to embed
        } catch (_: Exception) {
            emptyList<WatchServer>() to null
        }
    }

    private data class DigResult(
        val direct: List<Pair<String, String>>,
        val embeds: List<Pair<String, String>>
    )

    private val videoUrlRegex = Regex(
        """https?://[^\s"'<>\\)]+?\.(?:m3u8|mp4)(?:\?[^\s"'<>\\)]*)?""",
        RegexOption.IGNORE_CASE
    )

    private fun looksLikeNotice(url: String): Boolean {
        val u = url.lowercase(java.util.Locale.ROOT)
        return u.contains("/notice") || u.contains("announcement") ||
            u.contains("macdn.aoneroom.com")
    }

    private fun hostTag(url: String): String =
        url.removePrefix("https://").removePrefix("http://")
            .substringBefore("/").substringBefore("?").take(24)

    private fun isDirectVideo(url: String): Boolean =
        url.contains(".m3u8", true) || url.contains(".mp4", true)

    private fun unescapeJs(s: String): String {
        var out = s.replace("\\/", "/")
            .replace("&quot;", "\"").replace("&#34;", "\"")
            .replace("&#039;", "'").replace("&apos;", "'")
            .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        out = Regex("""\\u([0-9a-fA-F]{4})""").replace(out) {
            it.groupValues[1].toInt(16).toChar().toString()
        }
        out = Regex("""\\x([0-9a-fA-F]{2})""").replace(out) {
            it.groupValues[1].toInt(16).toChar().toString()
        }
        return out
    }

    /** Dean Edwards packer unpack: eval(function(p,a,c,k,e,d){...}). */
    private fun unpackPacked(html: String): List<String> {
        val out = mutableListOf<String>()
        val packRe = Regex(
            """eval\(function\(p,a,c,k,e,d\)\{.*?\}\('((?:[^'\\]|\\.)*)'\s*,\s*(\d+)\s*,\s*(\d+)\s*,\s*'((?:[^'\\]|\\.)*)'\.split\('\|'\)""",
            RegexOption.DOT_MATCHES_ALL
        )
        for (m in packRe.findAll(html)) {
            runCatching {
                val payload = m.groupValues[1].replace("\\'", "'").replace("\\\\", "\\")
                val radix = m.groupValues[2].toInt()
                val count = m.groupValues[3].toInt()
                val words = m.groupValues[4].split("|")
                fun encode(n: Int): String =
                    if (n < radix) (if (n < 10) ('0'.code + n).toChar()
                    else ('a'.code + n - 10).toChar()).toString()
                    else encode(n / radix) + encode(n % radix)
                var unpacked = payload
                for (i in count - 1 downTo 0) {
                    val word = words.getOrNull(i).orEmpty()
                    if (word.isEmpty()) continue
                    unpacked = unpacked.replace(
                        Regex("""\b${Regex.escape(encode(i))}\b"""), word
                    )
                }
                out += unpacked
            }
        }
        return out
    }

    /** Collect iframe embed URLs + JS redirects from a page. */
    private fun embedsOf(html: String, base: String): List<String> {
        val out = LinkedHashSet<String>()
        runCatching {
            val doc = Jsoup.parse(html, base)
            doc.select("iframe[src]").forEach {
                val src = it.attr("abs:src").trim()
                if (src.isNotBlank() && !src.contains("youtube.com") &&
                    !src.contains("google.") && !src.contains("facebook.com") &&
                    !src.contains("doubleclick") && !src.contains("googlesyndication")
                ) out += src
            }
        }
        Regex("""(?:location\.href|location\.replace|window\.location)\s*\(?\s*=?\s*["'](https?://[^"']+)["']""")
            .findAll(html).forEach { out += unescapeJs(it.groupValues[1]) }
        Regex("""(?:embed|iframe|player)[^"']*?["'](https?://[^"']{8,})["']""", RegexOption.IGNORE_CASE)
            .findAll(html).forEach {
                val u = unescapeJs(it.groupValues[1])
                if (!u.contains("youtube.com") && !u.contains("google.")) out += u
            }
        return out.toList()
    }

    /** upns resolve API: /api/public/resolve?file1=<id after #>.
     *  Blocking (executor thread), 6 s cap. */
    private fun upnsResolve(embedUrl: String): String? {
        val frag = embedUrl.substringAfter('#', "").trim()
        if (frag.isBlank()) return null
        val host = embedUrl.removePrefix("https://").removePrefix("http://")
            .substringBefore("/")
        val text = rawFetch(
            "https://$host/api/public/resolve?file1=$frag", 6_000, embedUrl
        )?.text ?: return null
        return Regex(""""url"\s*:\s*"([^"]+)"""").find(text)
            ?.groupValues?.get(1)
            ?.let { unescapeJs(it) }?.takeIf { isDirectVideo(it) }
    }

    private fun qualityOf(url: String, label: String): Int {
        val m = Regex("""(?<!\d)(2160|1440|1080|720|480|360)(?!\d)""")
            .find("$label $url")?.groupValues?.get(1)?.toIntOrNull()
        return m ?: Qualities.Unknown.value
    }

    /**
     * Dig one embed page for direct video URLs: upns resolve API,
     * plain text scan, packed-JS unpack, then one level of nested
     * iframes (bounded). Returns (label, url) directs + nested embeds
     * that still need loadExtractor.
     */
    private fun digEmbed(
        embedUrl: String,
        label: String,
        deadlineMs: Long,
        depth: Int = 0
    ): DigResult {
        val directs = mutableListOf<Pair<String, String>>()
        val embeds = mutableListOf<Pair<String, String>>()
        if (System.currentTimeMillis() > deadlineMs) return DigResult(directs, embeds)
        if (embedUrl.contains("upns.", true) || embedUrl.contains("upnshare", true)) {
            upnsResolve(embedUrl)?.let { directs += label to it }
            if (directs.isNotEmpty()) return DigResult(directs, embeds)
        }
        val html = rawFetch(embedUrl, 6_000, "$mainUrl/")?.text.orEmpty()
        if (html.isBlank()) {
            embeds += label to embedUrl
            return DigResult(directs, embeds)
        }
        val texts = mutableListOf(unescapeJs(html))
        texts += unpackPacked(html)
        texts += unpackPacked(texts[0])
        for (text in texts) {
            for (m in videoUrlRegex.findAll(text)) {
                val u = unescapeJs(m.value)
                if (!looksLikeNotice(u) && directs.none { it.second == u }) {
                    directs += label to u
                }
            }
            Regex("""(?:file|source|src|hls|stream)\s*[:=]\s*["']([^"']{10,})["']""", RegexOption.IGNORE_CASE)
                .findAll(text).forEach { m ->
                    val u = unescapeJs(m.groupValues[1])
                    if (u.startsWith("http") && isDirectVideo(u) &&
                        !looksLikeNotice(u) && directs.none { it.second == u }
                    ) directs += label to u
                }
        }
        if (directs.isEmpty()) {
            val nested = embedsOf(html, embedUrl)
                .filter { it != embedUrl && !it.contains("freex2line") }
                .take(4)
            if (depth == 0 && nested.isNotEmpty() &&
                System.currentTimeMillis() < deadlineMs
            ) {
                for (n in nested) {
                    val sub = digEmbed(n, label, deadlineMs, depth = 1)
                    directs += sub.direct
                    embeds += sub.embeds
                    if (directs.isNotEmpty()) break
                }
            }
            if (directs.isEmpty()) embeds += label to embedUrl
        }
        return DigResult(directs, embeds)
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val t0 = System.currentTimeMillis()
        val trail = StringBuilder()
        var srv = 0; var ext = 0; var dig = 0; var relay = 0; var skip = 0
        var stage = "detail?"
        val emitted = HashSet<String>()
        suspend fun emit(label: String, url: String, referer: String): Boolean {
            if (looksLikeNotice(url) || !emitted.add(url)) return false
            callback(
                newExtractorLink(
                    source = "CimaNow $label",
                    name = "CimaNow $label",
                    url = url,
                    type = if (url.contains(".m3u8", true)) ExtractorLinkType.M3U8
                    else ExtractorLinkType.VIDEO
                ) {
                    this.referer = referer
                    this.quality = qualityOf(url, label)
                    this.headers = mapOf("User-Agent" to browserUA)
                }
            )
            return true
        }

        val embedQueue = mutableListOf<Pair<String, String>>()
        try {
            val detailHtml = if (cachedDetailUrl == data) cachedDetailText
                else fetchSite(data, allowSolve = true, plainTimeoutSec = 6L)?.text
            if (detailHtml == null || isChallengeText(detailHtml)) {
                stage = "detail=cf"
            } else {
                val freex = freexLink(detailHtml)
                val watching = freex?.let { watchingUrlFromFreex(it) }
                if (watching == null) {
                    stage = "freex=" + if (freex == null) "none" else "decode-fail"
                    // Direct embeds on the detail page as last resort.
                    embedsOf(detailHtml, data).take(4).forEach {
                        embedQueue += hostTag(it) to it
                    }
                } else {
                    stage = "watch?"
                    var watchHtml: String? = null
                    // Direct watching fetch (works when the session
                    // already holds whatever the gate wants).
                    val direct = fetchSite(watching, allowSolve = true, plainTimeoutSec = 6L)
                    if (direct != null && direct.code == 200 &&
                        !isChallengeText(direct.text) &&
                        decryptWatchPage(direct.text) != null
                    ) {
                        watchHtml = direct.text
                        stage = "watch=direct"
                    } else if (freex != null && !isTv) {
                        // The freex gate page: try the recoverable
                        // solver once; on success the final URL may
                        // carry the token.
                        val viaFreex = runCatching {
                            val r = app.get(
                                freex, headers = siteHeaders(),
                                interceptor = currentKiller()
                            )
                            r.code to r.text to r.url
                        }.getOrNull()
                        val finalUrl = viaFreex?.second.orEmpty()
                        if (viaFreex != null && viaFreex.first.first == 200 &&
                            finalUrl.contains("/watching/") &&
                            decryptWatchPage(viaFreex.first.second) != null
                        ) {
                            watchHtml = viaFreex.first.second
                            stage = "watch=freex-solved"
                        } else {
                            stage = "watch=gate " + when {
                                viaFreex == null -> "freex=null"
                                finalUrl.contains("freex2line") -> "freex-stuck"
                                finalUrl.contains("/watching/") -> "watch-nocontent"
                                else -> "freex-" + hostTag(finalUrl)
                            }
                        }
                    } else {
                        stage = "watch=gate tv"
                    }
                    if (watchHtml != null) {
                        val decrypted = decryptWatchPage(watchHtml)
                        if (decrypted == null) {
                            stage = "dec=fail"
                        } else {
                            val (servers, defaultEmbed) = watchServers(decrypted)
                            stage = "servers=${servers.size}"
                            if (defaultEmbed != null) {
                                embedQueue += hostTag(defaultEmbed) to defaultEmbed
                            }
                            var switchOk = 0
                            // v5: switch calls in parallel (plain);
                            // one bounded solve only if every switch
                            // is challenged, then one parallel retry.
                            fun switchUrlOf(server: WatchServer) =
                                "$mainUrl/wp-content/themes/" +
                                    "Cima%20Now%20New/core.php?action=switch" +
                                    "&index=${server.index}&id=${server.postId}"
                            val switchDeadline =
                                System.currentTimeMillis() + 15_000
                            var switchResults = parallelSiteFetch(
                                servers.map { switchUrlOf(it) },
                                6_000, switchDeadline
                            )
                            if (servers.isNotEmpty() && !isTv &&
                                switchResults.all {
                                    it == null || it.code != 200 ||
                                        isChallengeText(it.text)
                                }
                            ) {
                                fetchSite(
                                    switchUrlOf(servers.first()),
                                    allowSolve = true, plainTimeoutSec = 6L
                                )
                                switchResults = parallelSiteFetch(
                                    servers.map { switchUrlOf(it) },
                                    6_000,
                                    System.currentTimeMillis() + 15_000
                                )
                            }
                            for ((i, server) in servers.withIndex()) {
                                val switchUrl = switchUrlOf(server)
                                val sw = switchResults.getOrNull(i)
                                val iframe = sw?.let {
                                    embedsOf(it.text, switchUrl).firstOrNull()
                                        ?: Regex("""src=["']([^"']+)["']""")
                                            .find(it.text)?.groupValues?.get(1)
                                            ?.let { u ->
                                                when {
                                                    u.startsWith("//") -> "https:$u"
                                                    u.startsWith("http") -> u
                                                    else -> null
                                                }
                                            }
                                }
                                if (iframe != null) {
                                    switchOk++
                                    val label = server.name.ifBlank { hostTag(iframe) }
                                    if (embedQueue.none { it.second == iframe }) {
                                        embedQueue += label to iframe
                                    }
                                } else {
                                    trail.append(" sw${server.index}:")
                                        .append(sw?.code ?: -1)
                                }
                            }
                            stage = "servers=${servers.size} sw=$switchOk/${servers.size}"
                        }
                    }
                }
            }

            // Dig every server embed first (proven classes first),
            // extractor fallback, relay only if nothing else worked.
            srv = embedQueue.size
            val rank = { u: String ->
                val l = u.lowercase(java.util.Locale.ROOT)
                when {
                    l.contains("upns") || l.contains("upnshare") -> 0
                    l.contains("uqload") -> 1
                    l.contains("filemoon") || l.contains("byse") ||
                        l.contains("bysetayico") -> 2
                    l.contains("ok.ru") -> 3
                    l.contains("vk") -> 4
                    else -> 5
                }
            }
            val ordered = embedQueue.sortedBy { rank(it.second) }
            val deadline = t0 + 25_000
            val fallbackEmbeds = mutableListOf<Pair<String, String>>()
            // v6 (panel consensus): dig servers in parallel (pool
            // capped at 4) and emit each server's links as soon as
            // its dig completes — progressive display, a slow
            // server never blocks the rest. Per-server dig budget
            // 8 s (Haiku: 5-8 s timeout per server). Ranked order
            // preferred among servers done in the same harvest
            // round; completed futures harvested first (fix 3).
            val digTargets = ordered.take(12)
            skip += ordered.size - digTargets.size
            val digFutures = digTargets.map { (label, embedUrl) ->
                fetchPool.submit(
                    java.util.concurrent.Callable {
                        digEmbed(
                            embedUrl, label,
                            minOf(deadline, System.currentTimeMillis() + 8_000)
                        )
                    }
                )
            }
            val pendingDig = digFutures.indices.toMutableSet()
            while (pendingDig.isNotEmpty() && dig < 10) {
                val done = pendingDig.filter { digFutures[it].isDone }
                    .sortedBy { rank(digTargets[it].second) }
                if (done.isEmpty()) {
                    if (System.currentTimeMillis() >= deadline) break
                    Thread.sleep(25)
                    continue
                }
                for (idx in done) {
                    pendingDig.remove(idx)
                    val (label, embedUrl) = digTargets[idx]
                    val result = runCatching { digFutures[idx].get() }.getOrNull()
                    var any = false
                    if (result != null) {
                        for ((l, u) in result.direct) {
                            if (emit(l, u, embedUrl)) { dig++; any = true }
                        }
                    }
                    trail.append(" ").append(hostTag(embedUrl)).append(":")
                        .append(if (any) "dig" else "nodig")
                    if (!any) {
                        fallbackEmbeds += result?.embeds ?: listOf(label to embedUrl)
                    }
                    if (dig >= 10) break
                }
            }
            for (idx in pendingDig) {
                runCatching { digFutures[idx].cancel(true) }
                skip++
                val (label, embedUrl) = digTargets[idx]
                trail.append(" ").append(hostTag(embedUrl)).append(":skip")
                // Deadline-skipped servers still get the extractor
                // stage; servers skipped only because enough links
                // already emitted do not.
                if (dig < 10) fallbackEmbeds += label to embedUrl
            }
            for ((label, embedUrl) in fallbackEmbeds.distinctBy { it.second }) {
                if (ext >= 10 || System.currentTimeMillis() > deadline + 10_000) {
                    skip++; continue
                }
                var got = false
                runCatching {
                    loadExtractor(embedUrl, "$mainUrl/", subtitleCallback) { link ->
                        if (!looksLikeNotice(link.url) && emitted.add(link.url)) {
                            got = true
                            callback(link)
                        }
                    }
                }
                if (got) ext++
                trail.append(" ").append(hostTag(embedUrl)).append(":")
                    .append(if (got) "ext" else "noext")
            }
            if (dig == 0 && ext == 0) {
                for ((label, embedUrl) in ordered.take(3)) {
                    runCatching {
                        val r = app.get(
                            "https://egydead-stremio.onrender.com/relay/resolve" +
                                "?url=" + java.net.URLEncoder.encode(embedUrl, "UTF-8") +
                                "&ref=" + java.net.URLEncoder.encode("$mainUrl/", "UTF-8"),
                            timeout = 12
                        )
                        if (r.code == 200) {
                            val m = videoUrlRegex.find(unescapeJs(r.text))
                            val u = m?.value
                            if (u != null && emit("$label relay", u, embedUrl)) {
                                relay++
                            }
                        }
                    }
                    if (relay > 0) break
                }
            }
        } catch (e: Throwable) {
            if (e.javaClass.name.endsWith("CancellationException")) throw e
            trail.append(" EX:").append(e.javaClass.simpleName)
        }
        val elapsed = (System.currentTimeMillis() - t0) / 1000
        emitDebug(callback, "srv=$srv ext=$ext dig=$dig relay=$relay skip=$skip " +
            "t=${elapsed}s $stage h=$trail")
        return dig > 0 || ext > 0 || relay > 0
    }

    private suspend fun emitDebug(
        callback: (ExtractorLink) -> Unit,
        info: String
    ) {
        callback(
            newExtractorLink(
                source = "DEBUG CimaNow v12 | $info",
                name = "DEBUG CimaNow v12 | $info",
                url = "https://127.0.0.1/cimanow-debug.m3u8",
                type = ExtractorLinkType.M3U8
            ) {
                this.referer = "$mainUrl/"
                this.quality = Qualities.Unknown.value
            }
        )
    }
}
