package com.fasselhd

import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream3.ActorData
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
import com.lagradost.cloudstream3.mainPageOf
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
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * FasselHD (fasselhd.com) provider for CloudStream 3.
 *
 * The website's own data panel (flech.tn) is dead — the front-end renders
 * empty pages for everyone. The operator's official Android app, however,
 * reads a remote config (watchit.tn/api_urls.json) that points to a LIVE
 * backup of the same panel API; that base was verified live on 2026-10-18
 * (catalog totals ~29.8k movies / ~10.6k series, updated the same day):
 *
 *   base    = https://kahitdgku.com/faselhd15/public/api
 *   lists   = networks/media/show/{slug-or-network-id}/1?page=N (Laravel)
 *   home    = media/homecontent/1   (named sections in one call)
 *   search  = search/{query}/1      -> {"search":[...]}
 *   movie   = media/detail/{id}/1   -> detail incl. videos[] (server list)
 *   series  = series/show/{id}/1    -> detail incl. seasons[{id,...}]
 *             series/season/{seasonId}/1 -> {"episodes":[...]}
 *             series/episodeshow/{episodeId}/1 -> episodes[0].videos[]
 *
 * Each video row is {server, link, tmp_link, header (referer), useragent,
 * hls, embed, lang, hd}. Server/link classes seen live: StreamWish
 * (extractor-known), vidtube.one + updown.icu embeds (walled against
 * datacenter IPs; the phone is the intended client, so the dig runs
 * phone-side with the row's own UA/referer), fasel-hd.com WordPress pages
 * ("VIP Fast", tmp_link on faselhd.center), vidsrc.sh embeds, and API-style
 * endpoints (admin.dramaramadan.net, eisk.badmoussi.com) whose JSON/text
 * bodies are scanned for media/embed URLs. Fallback for unresolved embeds
 * is the relay's generic /relay/resolve (same chain as Brestj v5).
 *
 * Resilience (copied from the official app's own design): if the primary
 * API base stops answering, the provider re-reads the operator's remote
 * config once and adopts the base published there.
 *
 * Internal data URLs: "movie:{id}", "serie:{id}", "anime:{id}" for load();
 * "episode:{episodeId}" as episode data for loadLinks().
 */
class FasselHDProvider : MainAPI() {
    override var mainUrl = "https://fasselhd.com"
    override var name = "FasselHD"
    override var lang = "ar"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Anime)
    override val hasMainPage = true
    override val hasQuickSearch = false
    // v14: load the 29 home sections ONE at a time, not all in
    // parallel. The TV exit at addon open (HorrorMovies v48/v49
    // lesson) is the home-load burst; FasselHD has 29 sections,
    // the biggest parallel burst in the repo. The return already
    // matches Brestj (single-list newHomePageResponse), so this
    // is the only home-load change needed.
    override var sequentialMainPage = true

    private val primaryApi = "https://kahitdgku.com/faselhd15/public/api"
    private val configUrl = "https://watchit.tn/api_urls.json"
    private val relayBase = "https://egydead-stremio.onrender.com"

    @Volatile private var liveBase: String? = null
    @Volatile private var configBase: String? = null
    @Volatile private var configTried = false
    // v17: circuit breaker — when the API is down/slow, the first
    // failed fetch trips this for 60 s so the other 28 sections
    // return empty instantly instead of each waiting out its own
    // timeouts. Without it, 29 sections x 8 s x 3 bases is minutes
    // of loading, which is the "takes a lot of time to load" he
    // reported and the ANR that Android kills as an exit.
    @Volatile private var apiDownUntilMs: Long = 0

    private val browserUA =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    private val browserHeaders = mapOf(
        "User-Agent" to browserUA,
        "Accept" to "application/json, text/plain, */*",
        "Accept-Language" to "ar-EG,ar;q=0.9,en-US;q=0.8,en;q=0.7"
    )

    // v7: full section list — every network the site itself
    // lists in its Movies / Series / Dubbed dropdowns, each
    // verified live against the API (total > 0). Two site
    // entries are genuinely empty on this API host and are
    // left out: 7885 (انمي مدبلج) and 8008 (مسلسلات شورت).
    // Movie and dubbed networks need the "{id}-vide-vide-
    // vide-{kind}" slug form (plain numeric id returns 0);
    // series networks answer to the plain numeric id.
    override val mainPage = mainPageOf(
        "home" to "المميزة والرائجة",
        // --- أفلام ---
        "net:vide-vide-created-vide-movie" to "أفلام",
        "net:7093-vide-vide-vide-movie" to "أفلام أجنبية",
        "net:7462-vide-vide-vide-movie" to "أفلام عربية",
        "net:7094-vide-vide-vide-movie" to "أفلام أنمي",
        "net:7095-vide-vide-vide-movie" to "أفلام آسيوية",
        "net:7096-vide-vide-vide-movie" to "أفلام هندية",
        "net:7097-vide-vide-vide-movie" to "أفلام تركية",
        "net:7098-vide-vide-vide-movie" to "أفلام وثائقية",
        // --- مسلسلات ---
        "net:vide-vide-created-vide-serie" to "مسلسلات",
        "net:7865" to "مسلسلات أجنبية",
        "net:7007" to "مسلسلات عربية",
        "net:7866" to "مسلسلات آسيوية مترجمة",
        "net:7867" to "مسلسلات تركية مترجمة",
        "net:7868" to "مسلسلات هندية مترجمة",
        "net:213" to "مسلسلات نتفلكس",
        "net:6394" to "مسلسلات رمضان 2023",
        "net:7270" to "مسلسلات رمضان 2024",
        "net:8006" to "مسلسلات رمضان 2025",
        "net:8618" to "مسلسلات رمضان 2026",
        // --- مدبلج ---
        "net:vide-vide-vide-vide-modablej" to "مدبلج",
        "net:7870-vide-vide-vide-modablej" to "مسلسلات تركية مدبلجة",
        "net:7875-vide-vide-vide-modablej" to "مسلسلات هندية مدبلجة",
        "net:7884-vide-vide-vide-modablej" to "كرتون مدبلج",
        // --- أنمي ---
        "neta:7869" to "أنمي"
    )

    // ---------- small JSON helpers (the API mixes nulls, "None" strings,
    // and numbers-as-strings, so everything is read tolerantly) ----------

    private fun s(o: JSONObject?, key: String): String {
        if (o == null) return ""
        val v = o.opt(key) ?: return ""
        if (v == JSONObject.NULL) return ""
        val t = v.toString().trim()
        return if (t.equals("null", true) || t.equals("none", true)) "" else t
    }

    private fun arr(o: JSONObject?, key: String): JSONArray? {
        if (o == null) return null
        val v = o.opt(key)
        return v as? JSONArray
    }

    private fun yearOf(date: String): Int? =
        Regex("""(19|20)\d{2}""").find(date)?.value?.toIntOrNull()

    // ---------- API transport with base failover ----------

    /** GETs a path on the live API base; returns the body or null. */
    private suspend fun apiGet(path: String): String? {
        val bases = ArrayList<String>()
        liveBase?.let { bases += it }
        if (primaryApi !in bases) bases += primaryApi
        if (!configTried) {
            configTried = true
            // v16: the config fetch is fail-fast too (was unbounded
            // app.get — a hung watchit.tn stalls the first section).
            configBase = runCatching {
                val cfg = httpGetText(configUrl, 8000) ?: ""
                JSONObject(cfg).optString("backupApiUrlNoureddine").trim().trimEnd('/')
            }.getOrNull()?.ifBlank { null }
        }
        configBase?.let { if (it !in bases) bases += it }
        // v16: fail-fast per base (was unbounded app.get — a hung
        // kahitdgku stalls EVERY section, and 29 sections × an
        // unbounded fetch is an ANR that Android kills as an exit).
        for (base in bases) {
            val text = httpGetText("$base/$path", 8000)
            if (text != null &&
                (text.startsWith("{") || text.startsWith("["))
            ) {
                liveBase = base
                apiDownUntilMs = 0
                return text
            }
        }
        // v17: all bases failed — trip the breaker for 60 s so the
        // other sections return empty instantly instead of each
        // waiting out their own timeouts.
        apiDownUntilMs = System.currentTimeMillis() + 60_000
        return null
    }

    private suspend fun apiJson(path: String): JSONObject? {
        val text = apiGet(path) ?: return null
        return runCatching { JSONObject(text) }.getOrNull()
    }

    /**
     * v8: single status probe, used ONLY on the load-failure
     * path to tell a server-broken record apart from a network
     * failure. CORRECTION (v9, 2026-11-14): most HTTP 500s seen
     * on detail calls were NOT broken records — they were
     * cross-table misrouting (the panel has three tables
     * sharing one id space; series/show 500s, or returns the
     * wrong title, for an animes-table id). v9 routes each
     * record to its own table first (animes/show) and falls
     * back to the other table, so this probe now fires only
     * for records that fail on BOTH tables.
     */
    private suspend fun apiStatus(path: String): Int? {
        val base = liveBase ?: primaryApi
        return runCatching {
            app.get("$base/$path", headers = browserHeaders).code
        }.getOrNull()
    }

    private suspend fun brokenDetailMessage(path: String, kind: String): String {
        return if (apiStatus(path) == 500)
            "تفاصيل هذا $kind معطّلة من خادم الموقع (خطأ 500) — الحلقات غير متاحة"
        else
            "No detail"
    }

    // ---------- cards ----------

    private fun rowToCard(row: JSONObject, forceAnime: Boolean = false): SearchResponse? {
        val id = s(row, "id")
        if (id.isBlank()) return null
        val title = s(row, "title").ifBlank { s(row, "name") }
        if (title.isBlank()) return null
        val poster = s(row, "poster_path").ifBlank { null }
        val type = s(row, "type").lowercase()
        // v9: the panel has THREE tables sharing one id space
        // (movies / series / animes) — the SAME numeric id can be
        // a movie, a serie AND an anime at once (e.g. 3142 is
        // ناروتو شيبودن in animes, 2717 is قصص بادانامو in
        // animes but "Tomorrow With You" in series, 5000 is the
        // serie "Outlast"). The listing row's type IS the table:
        // type "anime" (or is_anime=1) = animes table, served by
        // animes/show — NOT series/show, which 500s or returns
        // the WRONG title for those ids. That misrouting was the
        // whole "كرتون مدبلج" failure and the 3142 "No detail".
        val isAnimeTable = type == "anime" || s(row, "is_anime") == "1"
        val isAnime = forceAnime || s(row, "is_anime") == "1"
        val year = yearOf(s(row, "release_date").ifBlank { s(row, "first_air_date") })
        return when {
            type == "movie" ->
                newMovieSearchResponse(title, "movie:$id", TvType.Movie) {
                    this.posterUrl = poster
                    this.year = year
                }
            isAnimeTable ->
                newAnimeSearchResponse(title, "animes:$id", TvType.Anime) {
                    this.posterUrl = poster
                    this.year = year
                }
            isAnime ->
                newAnimeSearchResponse(title, "anime:$id", TvType.Anime) {
                    this.posterUrl = poster
                    this.year = year
                }
            else ->
                newTvSeriesSearchResponse(title, "serie:$id", TvType.TvSeries) {
                    this.posterUrl = poster
                    this.year = year
                }
        }
    }

    private fun rowsToCards(rows: JSONArray?, forceAnime: Boolean = false): List<SearchResponse> {
        if (rows == null) return emptyList()
        val out = ArrayList<SearchResponse>()
        val seen = HashSet<String>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val card = runCatching { rowToCard(row, forceAnime) }.getOrNull() ?: continue
            if (seen.add(card.url)) out += card
        }
        return out
    }

    // ---------- MainAPI ----------

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        // v17: circuit breaker — if the API just failed, return
        // empty instantly instead of waiting out another fetch.
        // (Replaces the first v17 draft, which returned empty
        // always: that was a diagnostic only, not a fix.)
        if (System.currentTimeMillis() < apiDownUntilMs) {
            return newHomePageResponse(request.name, emptyList(), false)
        }
        val data = request.data
        if (data == "home") {
            if (page > 1) return newHomePageResponse(request.name, emptyList(), false)
            val root = apiJson("media/homecontent/1")
                ?: return newHomePageResponse(request.name, emptyList(), false)
            val merged = ArrayList<SearchResponse>()
            val seen = HashSet<String>()
            for (key in listOf(
                "trending", "featured", "latest", "top10", "popular",
                "popularSeries", "recommended", "recents", "anime"
            )) {
                val cards = rowsToCards(arr(root, key), forceAnime = key == "anime")
                for (c in cards) if (seen.add(c.url)) merged += c
            }
            // v15: cap the merged home row at 30 cards. The 9 keys
            // together are ~100+ cards in ONE row — the largest
            // single row in the repo (Brestj/Horror/Wecima2 rows
            // are ~20-30). v14 (sequential) did NOT fix the exit,
            // so the burst was not the cause; the row itself is.
            // The full catalogs still live in the 28 network
            // sections below, so nothing is lost.
            val capped = if (merged.size > 30) merged.take(30) else merged
            return newHomePageResponse(request.name, capped, false)
        }
        val isAnimeNet = data.startsWith("neta:")
        val net = data.removePrefix("neta:").removePrefix("net:")
        val root = apiJson("networks/media/show/$net/1?page=$page")
            ?: return newHomePageResponse(request.name, emptyList(), false)
        val items = rowsToCards(arr(root, "data"), forceAnime = isAnimeNet)
        val hasNext = s(root, "current_page").toIntOrNull() != null &&
            s(root, "current_page").toInt() < (s(root, "last_page").toIntOrNull() ?: 1)
        return newHomePageResponse(request.name, items, hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val enc = java.net.URLEncoder.encode(query, "UTF-8")
        val root = apiJson("search/$enc/1") ?: return emptyList()
        return rowsToCards(arr(root, "search"))
    }

    /**
     * Extracts the (kind, id) token from a data string. CloudStream resolves
     * card URLs against mainUrl before load() (a card stored as "movie:56442"
     * arrives as "https://fasselhd.com/movie:56442"), so the token is matched
     * anywhere in the string rather than parsed positionally.
     */
    private fun parseToken(data: String): Pair<String, String>? {
        // "animeepisode" must precede "anime"/"animes": it starts
        // with "anime", and the regex tries alternatives in order.
        val m = Regex("""(movie|serie|animeepisode|anime|animes|episode):(\d+)""").find(data) ?: return null
        return m.groupValues[1] to m.groupValues[2]
    }

    // v2 fix (2026-11-14, user-tested): the v1 pick rule only
    // accepted titles containing "trailer"/"PV", so Arabic results
    // fell through to a blind first-result fallback and returned
    // full episodes. v2 sanitizes the title to a trailer NAME,
    // searches Latin first then Arabic, and only accepts a result
    // whose normalized title contains the name AND a trailer word.
    // No match = no trailer (better than a wrong one).
    // Digits-only guard: a Latin candidate is valid only if it
    // contains at least one [A-Za-z] letter — an Arabic-only title
    // leaves only digits behind ("2 - 1"), which is not a title.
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
        val (kind, id) = parseToken(url) ?: throw ErrorLoadingException("Unknown kind")
        return when (kind) {
            "movie" -> loadMovie(id, url)
            "serie", "anime" -> loadSeries(id, url, kind == "anime", false)
            "animes" -> loadSeries(id, url, true, true)
            else -> throw ErrorLoadingException("Unknown kind")
        }
    }

    private fun actorsOf(root: JSONObject): List<ActorData>? {
        val cast = arr(root, "casterslist") ?: return null
        val out = ArrayList<ActorData>()
        for (i in 0 until minOf(cast.length(), 20)) {
            val c = cast.optJSONObject(i) ?: continue
            val n = s(c, "name")
            if (n.isNotBlank()) {
                out += ActorData(Actor(n, s(c, "profile_path").ifBlank { null }))
            }
        }
        return out.ifEmpty { null }
    }

    private fun tagsOf(root: JSONObject): List<String>? {
        val g = arr(root, "genres") ?: return null
        val out = ArrayList<String>()
        for (i in 0 until g.length()) {
            val name = s(g.optJSONObject(i), "name")
            if (name.isNotBlank()) out += name
        }
        return out.ifEmpty { null }
    }

    private suspend fun loadMovie(id: String, url: String): LoadResponse {
        val detailPath = "media/detail/$id/1"
        val root = apiJson(detailPath)
            ?: throw ErrorLoadingException(brokenDetailMessage(detailPath, "الفيلم"))
        val title = s(root, "title").ifBlank { s(root, "original_name") }
        if (title.isBlank()) throw ErrorLoadingException("No title")
        val year = yearOf(s(root, "release_date"))
        return newMovieLoadResponse(title, url, TvType.Movie, subData("movie:$id", titleWithYear(title, year), null, null)) {
            this.posterUrl = s(root, "poster_path").ifBlank { null }
            this.backgroundPosterUrl = s(root, "backdrop_path").ifBlank { null }
            this.plot = s(root, "overview").ifBlank { null }
            this.year = year
            this.tags = tagsOf(root)
            this.actors = actorsOf(root)
            this.trailers = trailerFor(title, isSeries = false, acceptPv = false)
        }
    }

    private suspend fun loadSeries(id: String, url: String, anime: Boolean, animeTable: Boolean): LoadResponse {
        // v9: try the record's own table first, then the other
        // one — a row mislabelled in some listing still lands
        // on the right detail instead of a 500 / wrong title.
        val primaryShow = if (animeTable) "animes/show/$id/1" else "series/show/$id/1"
        val fallbackShow = if (animeTable) "series/show/$id/1" else "animes/show/$id/1"
        var tableIsAnime = animeTable
        var root = apiJson(primaryShow)
        if (root == null) {
            root = apiJson(fallbackShow)
            if (root != null) tableIsAnime = !animeTable
        }
        val finalRoot = root
            ?: throw ErrorLoadingException(
                brokenDetailMessage(primaryShow, if (animeTable) "الأنمي" else "المسلسل")
            )
        val rootObj = finalRoot
        val title = s(rootObj, "name").ifBlank { s(rootObj, "original_name") }
        if (title.isBlank()) throw ErrorLoadingException("No title")
        val year = yearOf(s(rootObj, "first_air_date"))
        val seriesTitle = titleWithYear(title, year)
        val seasons = arr(rootObj, "seasons")
        val seasonList = ArrayList<JSONObject>()
        if (seasons != null) {
            for (i in 0 until seasons.length()) {
                seasons.optJSONObject(i)?.let { seasonList += it }
            }
        }
        seasonList.sortBy { s(it, "season_number").toIntOrNull() ?: 0 }
        val seasonPrefix = if (tableIsAnime) "animes/season/" else "series/season/"
        val epToken = if (tableIsAnime) "animeepisode" else "episode"
        val episodes = ArrayList<Episode>()
        for (season in seasonList) {
            val seasonId = s(season, "id")
            val seasonNum = s(season, "season_number").toIntOrNull() ?: 1
            if (seasonId.isBlank()) continue
            val epRoot = apiJson("$seasonPrefix$seasonId/1") ?: continue
            val epRows = arr(epRoot, "episodes") ?: continue
            for (i in 0 until epRows.length()) {
                val ep = epRows.optJSONObject(i) ?: continue
                val epId = s(ep, "id")
                if (epId.isBlank()) continue
                val epNum = s(ep, "episode_number").toIntOrNull()
                episodes += newEpisode(subData("$epToken:$epId", seriesTitle, seasonNum, epNum)) {
                    this.name = s(ep, "name").ifBlank { epNum?.let { n -> "الحلقة $n" } }
                    this.season = seasonNum
                    this.episode = epNum
                    this.posterUrl = s(ep, "still_path").ifBlank { null }
                }
            }
        }
        episodes.sortWith(compareBy({ it.season ?: 1 }, { it.episode ?: 0 }))
        return newTvSeriesLoadResponse(
            title, url,
            if (anime || tableIsAnime) TvType.Anime else TvType.TvSeries,
            episodes
        ) {
            this.posterUrl = s(rootObj, "poster_path").ifBlank { null }
            this.backgroundPosterUrl = s(rootObj, "backdrop_path").ifBlank { null }
            this.plot = s(rootObj, "overview").ifBlank { null }
            this.year = year
            this.tags = tagsOf(rootObj)
            this.actors = actorsOf(rootObj)
            this.trailers = trailerFor(title, isSeries = true, acceptPv = anime || tableIsAnime)
        }
    }

    // ---------- playback ----------

    private data class ServerRow(
        val server: String,
        val link: String,
        val tmpLink: String?,
        val referer: String?,
        val extraHeaders: Map<String, String>,
        val userAgent: String?
    )

    /**
     * The API's video "header" field is polymorphic (measured 2026-10-18):
     * a plain URL means Referer ("https://faselhd.center/"), while other
     * rows carry a pipe-separated header blob meant for the player
     * ("Accept-Encoding:identity|connection:keep-alive" on the seriesmp4
     * rows). Parse each shape into its proper place.
     */
    private fun parseHeaderField(raw: String): Pair<String?, Map<String, String>> {
        val t = raw.trim()
        if (t.isBlank()) return null to emptyMap()
        if (t.startsWith("http")) return t to emptyMap()
        val extra = LinkedHashMap<String, String>()
        if (t.contains(":")) {
            for (part in t.split("|")) {
                val kv = part.split(":", limit = 2)
                if (kv.size == 2) {
                    val k = kv[0].trim()
                    val v = kv[1].trim()
                    if (k.isNotBlank() && v.isNotBlank() &&
                        k.all { it.isLetterOrDigit() || it == '-' }
                    ) extra[k] = v
                }
            }
        }
        return null to extra
    }

    /** Pulls the videos[] server list for a movie id or an episode id. */
    private suspend fun fetchServers(data: String): List<ServerRow> {
        val (kind, id) = parseToken(data) ?: return emptyList()
        // v9: episode videos live in the SAME table as the
        // episode — series/episodeshow answers {"episodes":[]}
        // for an anime episode id, and vice versa. Try the
        // episode's own table first, then the other one.
        suspend fun videosFrom(path: String): JSONArray? {
            val root = apiJson(path) ?: return null
            val eps = arr(root, "episodes")
            val first = if (eps != null && eps.length() > 0) eps.optJSONObject(0) else null
            return arr(first, "videos")
        }
        val videos: JSONArray? = when (kind) {
            "movie" -> arr(apiJson("media/detail/$id/1"), "videos")
            "episode" -> {
                val v = videosFrom("series/episodeshow/$id/1")
                if (v != null && v.length() > 0) v else videosFrom("animes/episodeshow/$id/1")
            }
            "animeepisode" -> {
                val v = videosFrom("animes/episodeshow/$id/1")
                if (v != null && v.length() > 0) v else videosFrom("series/episodeshow/$id/1")
            }
            else -> null
        }
        if (videos == null) return emptyList()
        val out = ArrayList<ServerRow>()
        for (i in 0 until videos.length()) {
            val v = videos.optJSONObject(i) ?: continue
            val link = s(v, "link")
            if (link.isBlank()) continue
            val (ref, extra) = parseHeaderField(s(v, "header"))
            out += ServerRow(
                server = s(v, "server").ifBlank { "Server" },
                link = link,
                tmpLink = s(v, "tmp_link").ifBlank { null },
                referer = ref,
                extraHeaders = extra,
                userAgent = s(v, "useragent").ifBlank { null }
            )
        }
        return out
    }

    private val extractorHosts = listOf(
        "streamwish", "wishcdn", "doodstream", "dood", "voe.", "mixdrop",
        "uqload", "vidhide", "earnvids", "filemoon", "streamtape", "vidmoly",
        "streamhg", "hgcloud", "byse", "mp4upload", "vidoza",
        "vidtube", "firestream"
    )

    private fun isExtractorKnown(url: String): Boolean =
        extractorHosts.any { url.contains(it) }

    private fun isDirectMedia(url: String): Boolean {
        val clean = url.substringBefore("?").lowercase()
        return clean.endsWith(".m3u8") || clean.endsWith(".mp4")
    }

    /** Unescapes \/ sequences repeatedly (API list bodies double-escape). */
    private fun unescapeSlashes(text: String): String {
        var t = text
        var guard = 0
        while (t.contains("\\/") && guard < 5) {
            t = t.replace("\\/", "/")
            guard++
        }
        return t
    }

    /**
     * Scans a page/JSON text for a direct media URL (JW file:, an ArtPlayer
     * videoUrl, or a bare .m3u8/.mp4). Mirrors the relay's resolver scan.
     */
    private fun extractDirect(text: String): String? = extractAllDirects(text).firstOrNull()

    /** All direct media URLs in the text, in order, deduped (cap 4). */
    private fun extractAllDirects(text: String): List<String> {
        val clean = unescapeSlashes(text)
        val out = LinkedHashSet<String>()
        // Swept URLs can carry a trailing backslash where the source text
        // escaped the closing quote (stringified JSON inside JSON).
        fun add(u: String) {
            val t = u.trimEnd('\\')
            if (t.isNotBlank()) out += t
        }
        Regex("""file\s*:\s*["'](https?://[^"']+)["']""").findAll(clean).forEach {
            add(it.groupValues[1])
        }
        Regex("""videoUrl\s*=\s*"(https?://[^"]+)"""").findAll(clean).forEach {
            add(it.groupValues[1])
        }
        Regex("""https?://[^\s"'<>]+\.m3u8[^\s"'<>]*""").findAll(clean).forEach { add(it.value) }
        Regex("""https?://[^\s"'<>]+\.mp4[^\s"'<>]*""").findAll(clean).forEach { add(it.value) }
        return out.take(4)
    }

    // Dean Edwards packer unpacker (same proven port as Brestj/MyCima):
    // several embed hosts hide the JW config in a packed block.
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

    private fun pageHeaders(ua: String?, referer: String?): Map<String, String> {
        val h = LinkedHashMap<String, String>()
        h["User-Agent"] = ua?.ifBlank { null } ?: browserUA
        h["Accept"] = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
        h["Accept-Language"] = "ar-EG,ar;q=0.9,en-US;q=0.8,en;q=0.7"
        if (!referer.isNullOrBlank()) h["Referer"] = referer
        return h
    }

    /**
     * Streaming probe of a candidate direct URL: opens the connection,
     * reads AT MOST 512 bytes, disconnects. Returns 1 when the response
     * looks like media, 0 when it is provably not (HTTP error, an HTML
     * body, or a playlist URL whose body is not a playlist), -1 when the
     * probe itself could not decide. This exists because the operator's
     * "direct .mp4" rows can be HTML WRAPPER pages (seriesmp4 CDN: the
     * .mp4 URL serves a page hiding the real file in an iframe) — feeding
     * one to the player raw is exactly ExoPlayer's
     * ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED (measured on-device
     * 2026-10-18, The Odyssey).
     */
    private fun probeMedia(
        url: String,
        referer: String?,
        ua: String?,
        extra: Map<String, String> = emptyMap(),
        timeoutMs: Int = 6000
    ): Int {
        return try {
            val conn = (java.net.URL(url).openConnection() as? java.net.HttpURLConnection)
                ?: return -1
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.setRequestProperty("Range", "bytes=0-511")
            conn.setRequestProperty("User-Agent", ua?.ifBlank { null } ?: browserUA)
            if (!referer.isNullOrBlank() && asciiSafe(referer)) {
                conn.setRequestProperty("Referer", referer)
            }
            for ((k, v) in extra) {
                if (asciiSafe(k) && asciiSafe(v)) conn.setRequestProperty(k, v)
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.disconnect()
                return 0
            }
            val ctype = (conn.contentType ?: "").lowercase()
            val buf = ByteArray(512)
            var n = 0
            val ins = conn.inputStream
            while (n < 512) {
                val r = ins.read(buf, n, 512 - n)
                if (r <= 0) break
                n += r
            }
            conn.disconnect()
            val head = String(buf, 0, n, Charsets.UTF_8).trimStart()
            when {
                url.contains(".m3u8") -> if (head.startsWith("#EXTM3U")) 1 else 0
                ctype.contains("text/html") || head.startsWith("<") -> 0
                else -> 1
            }
        } catch (e: Exception) {
            -1
        }
    }

    /**
     * Phone-side dig: fetch an embed/API page with the row's own identity
     * and collect every direct it yields — a media-bearing iframe src (the
     * seriesmp4 wrapper hides a Yandex-Disk downloader URL in a hidden
     * iframe; it is the real file), all raw-text matches, all unpacked
     * packed-JS matches, and — when nothing was found — one iframe/embed
     * chase (vidsrc / WordPress player pages / the embed siblings inside
     * API server lists such as badmoussi's, whose "data" items point at
     * 3iskk.xyz embed pages next to a direct master.m3u8).
     */
    private suspend fun digAllForDirects(
        url: String,
        referer: String?,
        ua: String?,
        depth: Int = 0
    ): List<String> {
        val rawText = runCatching {
            app.get(url, headers = pageHeaders(ua, referer)).text
        }.getOrNull() ?: return emptyList()
        val text = rawText.replace("&amp;", "&")
        val out = LinkedHashSet<String>()
        val iframeSrc = Regex("""<iframe[^>]+src\s*=\s*["'](https?://[^"']+)["']""")
            .find(text)?.groupValues?.get(1)
        if (iframeSrc != null &&
            (iframeSrc.contains(".mp4") || iframeSrc.contains(".m3u8") ||
                iframeSrc.contains("downloader.") || iframeSrc.contains("storage."))
        ) {
            out += iframeSrc
        }
        out += extractAllDirects(text)
        for (plain in unpackPackedJs(text)) {
            out += extractAllDirects(plain)
        }
        if (out.isEmpty() && depth < 1) {
            val chase = iframeSrc
                ?: Regex("""https?://[^\s"'<>]+(?:/embed|/e/|/watch)[^\s"'<>]*""")
                    .find(unescapeSlashes(text))?.value
            if (chase != null && chase != url && !chase.contains("google") &&
                !chase.contains("facebook") && !chase.contains("doubleclick")
            ) {
                out += digAllForDirects(chase, url, ua, depth + 1)
            }
        }
        return out.take(4)
    }

    private fun asciiSafe(v: String): Boolean = v.all { it.code < 128 }

    private fun hostOf(url: String): String =
        runCatching { java.net.URL(url).host ?: url }.getOrDefault(url)

    private suspend fun emitDirect(
        label: String,
        direct: String,
        referer: String,
        ua: String?,
        callback: (ExtractorLink) -> Unit,
        extra: Map<String, String> = emptyMap()
    ) {
        val headers = LinkedHashMap<String, String>()
        if (referer.isNotBlank() && asciiSafe(referer)) headers["Referer"] = referer
        headers["User-Agent"] = ua?.ifBlank { null } ?: browserUA
        for ((k, v) in extra) {
            if (asciiSafe(k) && asciiSafe(v)) headers[k] = v
        }
        callback(
            newExtractorLink(
                name, label, direct,
                if (direct.contains(".m3u8")) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            ) {
                this.referer = referer
                this.quality = Qualities.Unknown.value
                this.headers = headers
            }
        )
    }

    /** Stage 3: the relay fetches the embed and scans it from its side. */
    private suspend fun resolveViaRelay(
        embed: String,
        referer: String?,
        label: String,
        ua: String?,
        callback: (ExtractorLink) -> Unit,
        extra: Map<String, String> = emptyMap()
    ): Int {
        val relayUrl = "$relayBase/relay/resolve?url=" +
            java.net.URLEncoder.encode(embed, "UTF-8") +
            "&ref=" + java.net.URLEncoder.encode(referer ?: mainUrl, "UTF-8")
        var text: String? = null
        for (attempt in 1..2) {
            text = runCatching { app.get(relayUrl).text }.getOrNull()
            if (text != null) break
            Thread.sleep(1500)
        }
        val body = text ?: return 0
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return 0
        if (!json.optBoolean("ok")) return 0
        val resArr = json.optJSONArray("direct") ?: return 0
        var emitted = 0
        for (i in 0 until resArr.length()) {
            val item = resArr.optJSONObject(i) ?: continue
            val link = item.optString("url")
            if (link.isNotBlank() &&
                probeMedia(link, embed, ua, extra) != 0
            ) {
                emitDirect(label, link, embed, ua, callback, extra)
                emitted++
            }
        }
        return emitted
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        // v6: subtitle gear (ported from Wecima2 v12) — the
        // title/season/episode ride in the data string after
        // "|||"; strip them before any fetch. Runs first so the
        // phase time budgets below (measured from `started`)
        // keep their full window.
        val (realData, subTitle, subSeason, subEp) = parseSubData(data)
        var subDiag = "sub:-"
        if (FasselHDSubs.autoEnglish && subTitle.isNotBlank()) {
            subDiag = if (emitEnglishSub(subTitle, subSeason, subEp, realData, subtitleCallback)) "sub:en" else "sub:no-match"
        } else if (!FasselHDSubs.autoEnglish) {
            subDiag = "sub:off"
        }
        val diag = mutableListOf<String>()
        diag += subDiag
        val started = System.currentTimeMillis()
        val servers = runCatching { fetchServers(realData) }.getOrDefault(emptyList())
        diag += "srv=${servers.size}"
        if (servers.isEmpty()) {
            emitDebug(diag, callback)
            return true
        }

        var emitted = 0
        val counting: (ExtractorLink) -> Unit = { link -> emitted++; callback(link) }
        val handled = HashSet<String>()
        val digQueue = ArrayList<ServerRow>()

        // Phase A: direct-media rows are PROBED before anyone trusts them —
        // an .mp4 URL that answers with an HTML wrapper page is not a
        // direct at all; it goes to the dig queue like any embed. Probes
        // run IN PARALLEL, one representative per host (quality siblings
        // on one host share the verdict), under a hard 5 s wall: four
        // sequential probes with 6 s timeouts starved every later phase
        // on-device (measured 2026-10-18, The Odyssey: fake=4 dig=0
        // relay=0 — the phases never got a turn).
        var fake = 0
        val directRows = servers.filter { isDirectMedia(it.link) }
        val verdictByHost = HashMap<String, Int>()
        if (directRows.isNotEmpty()) {
            val reps = LinkedHashMap<String, ServerRow>()
            for (row in directRows) reps.putIfAbsent(hostOf(row.link), row)
            val pool = Executors.newFixedThreadPool(minOf(4, reps.size))
            try {
                val futures = reps.mapValues { (_, rep) ->
                    pool.submit(Callable {
                        probeMedia(rep.link, rep.referer, rep.userAgent, rep.extraHeaders, 4000)
                    })
                }
                val deadline = System.currentTimeMillis() + 5000
                for ((host, future) in futures) {
                    val remain = deadline - System.currentTimeMillis()
                    verdictByHost[host] = if (remain <= 0) -1 else try {
                        future.get(remain, TimeUnit.MILLISECONDS)
                    } catch (e: Exception) {
                        -1
                    }
                }
            } finally {
                pool.shutdownNow()
            }
        }
        for (row in directRows) {
            val verdict = verdictByHost[hostOf(row.link)] ?: -1
            if (verdict == 0) {
                fake++
                digQueue += row
            } else {
                emitDirect(
                    row.server, row.link, row.referer ?: mainUrl,
                    row.userAgent, counting, row.extraHeaders
                )
                handled += row.link
            }
        }
        diag += "fake=$fake"
        // Extractor-known rows are tried AFTER the dig phase (below) so a
        // slow extractor can never starve the digs again; failures there
        // still fall through to the relay.
        val extractorRows = ArrayList<ServerRow>()
        for (row in servers) {
            if (row.link in handled || row in digQueue) continue
            if (isExtractorKnown(row.link)) extractorRows += row else digQueue += row
        }

        // Phase B: phone-side dig of the rest (the embed hosts wall off
        // datacenter IPs by design; the phone is their intended client).
        // Brestj-class discipline: stop once enough playable links exist or
        // the time budget is spent; also try each row's tmp_link variant.
        // Every dug candidate is probed before it is emitted, and a row
        // may yield several directs (API server lists carry siblings).
        val dugOk = HashSet<String>()
        var digs = 0
        for (row in digQueue) {
            if (emitted >= 6) break
            if (System.currentTimeMillis() - started > 14_000) break
            if (digs >= 6) break
            digs++
            var rowEmitted = false
            val targets = listOfNotNull(row.link, row.tmpLink)
            for ((ti, target) in targets.withIndex()) {
                if (rowEmitted && ti > 0) break
                val candidates = digAllForDirects(target, row.referer, row.userAgent)
                for (cand in candidates) {
                    if (emitted >= 6) break
                    if (probeMedia(cand, target, row.userAgent, row.extraHeaders, 4000) == 0) continue
                    emitDirect(row.server, cand, target, row.userAgent, counting, row.extraHeaders)
                    rowEmitted = true
                }
            }
            if (rowEmitted) dugOk += row.link
        }
        diag += "dig=$digs"

        // Phase A2: the app's extractors for extractor-known hosts.
        val relayQueue = ArrayList<ServerRow>()
        for (row in extractorRows) {
            if (emitted >= 6) break
            if (System.currentTimeMillis() - started > 16_000) {
                relayQueue += row
                continue
            }
            val ok = runCatching {
                loadExtractor(row.link, row.referer ?: mainUrl, subtitleCallback, counting)
            }.getOrDefault(false)
            if (ok) handled += row.link else relayQueue += row
        }
        diag += "ext=$emitted"

        // Phase C: relay dig for whatever is still unresolved (the relay's
        // egress passes some gates the phone may not, and vice versa).
        var relayed = 0
        for (row in digQueue + relayQueue) {
            if (relayed >= 3) break
            if (row.link in dugOk || row.link in handled) continue
            if (System.currentTimeMillis() - started > 24_000) break
            relayed += resolveViaRelay(
                row.link, row.referer, row.server, row.userAgent, counting, row.extraHeaders
            )
        }
        diag += "relay=$relayed"
        diag += "t=${(System.currentTimeMillis() - started) / 1000}s"

        if (emitted == 0) {
            emitDebug(diag, callback)
            return true
        }
        return true
    }

    /** Emits the collected stage markers as one playable debug source. */
    private suspend fun emitDebug(diag: List<String>, callback: (ExtractorLink) -> Unit) {
        runCatching {
            callback(
                newExtractorLink(
                    name,
                    "DEBUG " + diag.joinToString(" | "),
                    "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8",
                    ExtractorLinkType.M3U8
                ) {
                    this.quality = Qualities.Unknown.value
                }
            )
        }
    }

    // ---------- auto English subtitles (v6, Wecima2 v12 port) ----------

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
     * never blocked.
     */
    private fun httpGetText(url: String, timeoutMs: Int): String? {
        return runCatching {
            val conn = java.net.URL(url).openConnection()
                as java.net.HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.setRequestProperty("User-Agent", browserUA)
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

    /** FasselHD data tokens ("movie:123", "episode:456") carry
     * no slug, so there is no second candidate source here —
     * the API title carries it. */
    private fun slugCandidates(url: String): List<String> = emptyList()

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

    /** Appends the year to the packed title so the gear can
     * match the IMDb year (the candidates strip it again). */
    private fun titleWithYear(title: String, year: Int?): String =
        if (year != null) "$title $year" else title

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
