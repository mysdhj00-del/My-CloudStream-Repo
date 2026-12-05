package com.ytube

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
import java.security.MessageDigest

/**
 * YouTube provider — built on the public InnerTube API (WEB + MWEB
 * clients), all shapes verified live 2026-10-20:
 *
 *  - search (WEB): videos = videoRenderer; playlists and channels
 *    come back as classic renderers or the newer lockupViewModel
 *    (contentType tells them apart; contentId carries the id).
 *  - channel playlists: the channel's «قوائم التشغيل» tab params
 *    are a constant tab address; with the light MWEB client the tab
 *    returns compactPlaylistRenderer rows (~0.6 MB vs 7.5 MB WEB).
 *  - playlist / channel-uploads items: browse "VL"+id with MWEB,
 *    video lockups, paged by continuation tokens.
 *  - a channel opens as its uploads playlist (UU…) series.
 *  - playback + downloads: watch URLs go to the app's built-in
 *    YoutubeExtractor; the app's download action works on its links.
 *  - sign-in (optional, plugin settings): the user signs into their
 *    own Google account in a WebView (or pastes their cookies);
 *    authenticated InnerTube calls then carry Cookie + SAPISIDHASH
 *    and «قوائمي» lists the account's own playlists (FEplaylists).
 *    The password never touches this code.
 *  - v10 (2026-12-05): «سجل المشاهدة» section (FEhistory, signed-in
 *    only). Sign-in fix: the WebView auto-capture in onPageFinished
 *    can miss the SAPISID cookie, so the settings dialog now has a
 *    «تم تسجيل الدخول — احفظ الجلسة» button that reads the live
 *    cookie on demand. The sign-in card URL is a real YouTube URL
 *    now — the old "ytube://signin" made Yumeiro open
 *    "https://www.youtube.com/ytube://signin" ("unknown url").
 *    CI note: the first v10 run failed on a TRANSIENT JitPack 404
 *    for the recloudstream gradle plugin (POM resolves fine now);
 *    this commit re-triggers the build. Not a code failure.
 *  - v11 (2026-12-05): «قوائمي» now follows FEplaylists
 *    continuations (browsePlaylists) so ALL playlists show, and
 *    opening a playlist passes auth=true to the VL browse — the
 *    user's own (often private) playlists returned empty without
 *    Cookie + SAPISIDHASH, so tapping one did nothing. History
 *    (FEhistory) follows continuations too now.
 */
class YouTubeProvider : MainAPI() {
    override var mainUrl = "https://www.youtube.com"
    override var name = "YouTube"
    override val hasMainPage = true
    override var lang = "ar"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val apiKey = "AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW"
    private val webUA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
    private val mwebUA =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) " +
            "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1"

    /** The channel «قوائم التشغيل» tab address (channel-independent). */
    private val playlistsTabParams = "EglwbGF5bGlzdHPyBgoKCEIGCgIQaCIA"

    /** Spotlight music channels (verified ids): Rotana, Mazzika. */
    private val spotlightChannels = listOf(
        "UCNhqvQMXIgRfjAGmxQqdNRw",
        "UCxIoihijwX4BvHjPGjKrovg"
    )

    override val mainPage = mainPageOf(
        "mine" to "قوائمي",
        "hist" to "سجل المشاهدة",
        "spot" to "قوائم تشغيل القنوات",
        "pls" to "قوائم تشغيل أغاني",
        "trend" to "أغاني رائجة"
    )

    // ------------------------------------------------------------------
    // InnerTube transport (raw HTTP — no coroutines on plain threads)
    // ------------------------------------------------------------------

    private fun clientJson(mweb: Boolean): JSONObject = JSONObject()
        .put("clientName", if (mweb) "MWEB" else "WEB")
        .put("clientVersion", if (mweb) "2.20241001.01.00" else "2.20240111.09.00")
        .put("hl", "ar")
        .put("gl", "EG")

    private fun sapisidHash(): String? {
        val m = Regex("""(?:^|;\s*)(?:SAPISID|__Secure-3PAPISID)=([^;]+)""")
            .find(YtAuth.cookies) ?: return null
        val ts = System.currentTimeMillis() / 1000
        val data = "$ts ${m.groupValues[1]} https://www.youtube.com"
        val digest = MessageDigest.getInstance("SHA-1")
            .digest(data.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return "SAPISIDHASH ${ts}_$hex"
    }

    private fun itube(
        endpoint: String,
        payload: JSONObject,
        mweb: Boolean,
        auth: Boolean = false
    ): JSONObject? {
        var conn: java.net.HttpURLConnection? = null
        return try {
            payload.put(
                "context",
                JSONObject().put("client", clientJson(mweb))
            )
            conn = java.net.URL(
                "https://www.youtube.com/youtubei/v1/$endpoint?key=$apiKey"
            ).openConnection() as java.net.HttpURLConnection
            conn.requestMethod = "POST"
            conn.instanceFollowRedirects = true
            conn.connectTimeout = 20000
            conn.readTimeout = 40000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", if (mweb) mwebUA else webUA)
            conn.setRequestProperty("Accept-Language", "ar-EG,ar;q=0.9,en;q=0.8")
            conn.setRequestProperty("Origin", "https://www.youtube.com")
            if (auth && YtAuth.cookies.isNotBlank()) {
                conn.setRequestProperty("Cookie", YtAuth.cookies)
                sapisidHash()?.let { conn.setRequestProperty("Authorization", it) }
                conn.setRequestProperty("X-Origin", "https://www.youtube.com")
            }
            val body = payload.toString().toByteArray(Charsets.UTF_8)
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            if (code !in 200..299) {
                null
            } else {
                val raw = conn.inputStream
                val stream = if ((conn.contentEncoding ?: "").contains("gzip")) {
                    java.util.zip.GZIPInputStream(raw)
                } else {
                    raw
                }
                JSONObject(stream.bufferedReader(Charsets.UTF_8).readText())
            }
        } catch (e: Exception) {
            null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    // ------------------------------------------------------------------
    // JSON walking + collectors (classic renderers AND lockups)
    // ------------------------------------------------------------------

    private fun walk(o: Any?, visit: (JSONObject) -> Unit) {
        when (o) {
            is JSONObject -> {
                visit(o)
                val keys = o.keys()
                while (keys.hasNext()) {
                    walk(o.opt(keys.next()), visit)
                }
            }
            is JSONArray -> {
                for (i in 0 until o.length()) walk(o.opt(i), visit)
            }
        }
    }

    /** simpleText / runs / content text of a text object. */
    private fun textOf(o: JSONObject?): String {
        if (o == null) return ""
        val st = o.optString("simpleText")
        if (st.isNotBlank()) return st
        val runs = o.optJSONArray("runs")
        if (runs != null) {
            val sb = StringBuilder()
            for (i in 0 until runs.length()) {
                sb.append(runs.optJSONObject(i)?.optString("text") ?: "")
            }
            if (sb.isNotEmpty()) return sb.toString()
        }
        return o.optString("content")
    }

    private fun cleanThumb(url: String?): String? {
        if (url.isNullOrBlank()) return null
        var u = url
        if (u.startsWith("//")) u = "https:$u"
        // ytimg thumbnails work without their query string.
        if (u.contains("i.ytimg.com")) u = u.substringBefore("?")
        return u
    }

    private fun bestThumb(thumbnails: JSONArray?): String? {
        if (thumbnails == null || thumbnails.length() == 0) return null
        var best: String? = null
        var bestW = -1
        for (i in 0 until thumbnails.length()) {
            val t = thumbnails.optJSONObject(i) ?: continue
            val w = t.optInt("width")
            if (w >= bestW) {
                bestW = w
                best = t.optString("url")
            }
        }
        return cleanThumb(best)
    }

    private fun lockupThumb(lk: JSONObject): String? {
        val ci = lk.optJSONObject("contentImage") ?: return null
        // video/channel lockups: contentImage.thumbnailViewModel.image.sources
        val direct = ci.optJSONObject("thumbnailViewModel")
            ?.optJSONObject("image")?.optJSONArray("sources")
        if (direct != null) return bestThumb(direct)
        // playlist lockups: collectionThumbnailViewModel.primaryThumbnail…
        val coll = ci.optJSONObject("collectionThumbnailViewModel")
            ?.optJSONObject("primaryThumbnail")
            ?.optJSONObject("thumbnailViewModel")
            ?.optJSONObject("image")?.optJSONArray("sources")
        if (coll != null) return bestThumb(coll)
        return null
    }

    /** First badge text inside a lockup that looks like a duration/count. */
    private fun lockupBadge(lk: JSONObject, pattern: Regex): String? {
        var out: String? = null
        walk(lk) { o ->
            if (out == null && o.has("thumbnailBadgeViewModel")) {
                val t = o.optJSONObject("thumbnailBadgeViewModel")
                    ?.optString("text") ?: ""
                if (pattern.containsMatchIn(t)) out = t
            }
        }
        return out
    }

    private data class YtVideo(
        val id: String,
        val title: String,
        val thumb: String?,
        val duration: String?
    )

    private data class YtPlaylist(
        val id: String,
        val title: String,
        val thumb: String?,
        val count: String?
    )

    private data class YtChannel(
        val id: String,
        val title: String,
        val thumb: String?
    )

    private fun collectVideos(root: JSONObject?): List<YtVideo> {
        if (root == null) return emptyList()
        val out = LinkedHashMap<String, YtVideo>()
        walk(root) { o ->
            val vr = o.optJSONObject("videoRenderer")
            if (vr != null) {
                val id = vr.optString("videoId")
                if (id.isNotBlank() && !out.containsKey(id)) {
                    out[id] = YtVideo(
                        id,
                        textOf(vr.optJSONObject("title")),
                        bestThumb(vr.optJSONObject("thumbnail")?.optJSONArray("thumbnails")),
                        vr.optJSONObject("lengthText")?.let { textOf(it) }
                            .takeIf { it?.isNotBlank() == true }
                    )
                }
            }
            val lk = o.optJSONObject("lockupViewModel")
            if (lk != null && lk.optString("contentType") == "LOCKUP_CONTENT_TYPE_VIDEO") {
                val id = lk.optString("contentId")
                if (id.isNotBlank() && !out.containsKey(id)) {
                    val title = textOf(
                        lk.optJSONObject("metadata")
                            ?.optJSONObject("lockupMetadataViewModel")
                            ?.optJSONObject("title")
                    )
                    out[id] = YtVideo(
                        id,
                        title,
                        lockupThumb(lk),
                        lockupBadge(lk, Regex("""^\d+:\d+"""))
                    )
                }
            }
        }
        return out.values.toList()
    }

    private fun collectPlaylists(root: JSONObject?): List<YtPlaylist> {
        if (root == null) return emptyList()
        val out = LinkedHashMap<String, YtPlaylist>()
        fun add(p: YtPlaylist) {
            if (p.id.isNotBlank() && p.title.isNotBlank() && !out.containsKey(p.id)) {
                out[p.id] = p
            }
        }
        walk(root) { o ->
            val cp = o.optJSONObject("compactPlaylistRenderer")
            if (cp != null) {
                add(
                    YtPlaylist(
                        cp.optString("playlistId"),
                        textOf(cp.optJSONObject("title")),
                        bestThumb(cp.optJSONObject("thumbnail")?.optJSONArray("thumbnails")),
                        textOf(cp.optJSONObject("videoCountText")).ifBlank { null }
                    )
                )
            }
            val pr = o.optJSONObject("playlistRenderer")
            if (pr != null) {
                add(
                    YtPlaylist(
                        pr.optString("playlistId"),
                        textOf(pr.optJSONObject("title")),
                        bestThumb(pr.optJSONArray("thumbnails")?.optJSONObject(0)
                            ?.optJSONArray("thumbnails")),
                        pr.opt("videoCount")?.toString()
                    )
                )
            }
            val lk = o.optJSONObject("lockupViewModel")
            if (lk != null && lk.optString("contentType") == "LOCKUP_CONTENT_TYPE_PLAYLIST") {
                val title = textOf(
                    lk.optJSONObject("metadata")
                        ?.optJSONObject("lockupMetadataViewModel")
                        ?.optJSONObject("title")
                )
                add(
                    YtPlaylist(
                        lk.optString("contentId"),
                        title,
                        lockupThumb(lk),
                        lockupBadge(lk, Regex("""\d+"""))
                    )
                )
            }
        }
        return out.values.toList()
    }

    private fun collectChannels(root: JSONObject?): List<YtChannel> {
        if (root == null) return emptyList()
        val out = LinkedHashMap<String, YtChannel>()
        walk(root) { o ->
            val cr = o.optJSONObject("channelRenderer")
            if (cr != null) {
                val id = cr.optString("channelId")
                if (id.isNotBlank() && !out.containsKey(id)) {
                    out[id] = YtChannel(
                        id,
                        textOf(cr.optJSONObject("title")),
                        bestThumb(cr.optJSONObject("thumbnail")?.optJSONArray("thumbnails"))
                    )
                }
            }
            val lk = o.optJSONObject("lockupViewModel")
            if (lk != null && lk.optString("contentType") == "LOCKUP_CONTENT_TYPE_CHANNEL") {
                val id = lk.optString("contentId")
                if (id.isNotBlank() && !out.containsKey(id)) {
                    val title = textOf(
                        lk.optJSONObject("metadata")
                            ?.optJSONObject("lockupMetadataViewModel")
                            ?.optJSONObject("title")
                    )
                    out[id] = YtChannel(id, title, lockupThumb(lk))
                }
            }
        }
        return out.values.toList()
    }

    private fun continuationOf(root: JSONObject?): String? {
        if (root == null) return null
        var tok: String? = null
        walk(root) { o ->
            if (tok == null) {
                val classic = o.optJSONObject("continuationItemRenderer")
                    ?.optJSONObject("continuationEndpoint")
                    ?.optJSONObject("continuationCommand")
                    ?.optString("token")
                if (!classic.isNullOrBlank()) {
                    tok = classic
                    return@walk
                }
                // New format: continuationItemViewModel wraps the command.
                val vm = o.optJSONObject("continuationItemViewModel")
                val t = vm?.optJSONObject("continuationCommand")
                    ?.optJSONObject("innertubeCommand")
                    ?.optJSONObject("continuationCommand")
                    ?.optString("token")
                if (!t.isNullOrBlank()) tok = t
            }
        }
        return tok
    }

    // ------------------------------------------------------------------
    // Card builders
    // ------------------------------------------------------------------

    private fun watchUrl(id: String) = "https://www.youtube.com/watch?v=$id"
    private fun playlistUrl(id: String) = "https://www.youtube.com/playlist?list=$id"
    private fun channelUrl(id: String) = "https://www.youtube.com/channel/$id"

    private fun videoCard(v: YtVideo): SearchResponse =
        newMovieSearchResponse(v.title, watchUrl(v.id), TvType.Movie) {
            this.posterUrl = v.thumb
        }

    private fun playlistCard(p: YtPlaylist): SearchResponse {
        val label = if (!p.count.isNullOrBlank()) {
            "${p.title} (${p.count})"
        } else {
            p.title
        }
        return newTvSeriesSearchResponse(label, playlistUrl(p.id), TvType.TvSeries) {
            this.posterUrl = p.thumb
        }
    }

    private fun channelCard(c: YtChannel): SearchResponse =
        newTvSeriesSearchResponse(c.title, channelUrl(c.id), TvType.TvSeries) {
            this.posterUrl = c.thumb
        }

    private fun signinCard(): SearchResponse =
        // v10 — the old "ytube://signin" fake URL made Yumeiro
        // open "https://www.youtube.com/ytube://signin" as a web
        // page ("unknown url"). Use a REAL YouTube URL so the
        // host opens a real page; load() below still shows the
        // sign-in instructions for it.
        newMovieSearchResponse(
            "🔐 سجّل دخولك من إعدادات الإضافة",
            "https://www.youtube.com/feed/playlists",
            TvType.Movie
        ) {}

    // ------------------------------------------------------------------
    // Home sections
    // ------------------------------------------------------------------

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        if (page > 1) return newHomePageResponse(request.name, emptyList(), false)
        return when (request.data) {
            "mine" -> {
                if (!YtAuth.signedIn()) {
                    newHomePageResponse(request.name, listOf(signinCard()), false)
                } else {
                    // v11 — follow FEplaylists continuations so ALL
                    // of the account's playlists show, not just the
                    // first page.
                    val pls = browsePlaylists("FEplaylists", maxPages = 5, auth = true)
                    if (pls.isEmpty()) {
                        newHomePageResponse(request.name, listOf(signinCard()), false)
                    } else {
                        newHomePageResponse(request.name, pls.map { playlistCard(it) }, false)
                    }
                }
            }
            // v10 — watch history (FEhistory, signed-in only).
            // Same auth transport as FEplaylists; the response
            // carries videoRenderer rows, so collectVideos.
            // v11 — use browseVideos so history continuations are
            // followed too (was a single page like FEplaylists).
            "hist" -> {
                if (!YtAuth.signedIn()) {
                    newHomePageResponse(request.name, listOf(signinCard()), false)
                } else {
                    val (vids, _) = browseVideos("FEhistory", maxPages = 5, auth = true)
                    if (vids.isEmpty()) {
                        newHomePageResponse(request.name, listOf(signinCard()), false)
                    } else {
                        newHomePageResponse(
                            request.name, vids.map { videoCard(it) }, false
                        )
                    }
                }
            }
            "spot" -> {
                val all = ArrayList<YtPlaylist>()
                for (uc in spotlightChannels) {
                    val resp = itube(
                        "browse",
                        JSONObject()
                            .put("browseId", uc)
                            .put("params", playlistsTabParams),
                        mweb = true
                    )
                    all += collectPlaylists(resp)
                }
                val seen = HashSet<String>()
                val uniq = all.filter { seen.add(it.id) }.take(30)
                newHomePageResponse(request.name, uniq.map { playlistCard(it) }, false)
            }
            "pls" -> {
                val resp = itube(
                    "search",
                    JSONObject()
                        .put("query", "قوائم تشغيل اغاني")
                        .put("params", "EgIQAw=="),
                    mweb = false
                )
                newHomePageResponse(
                    request.name,
                    collectPlaylists(resp).map { playlistCard(it) },
                    false
                )
            }
            else -> { // trend
                val resp = itube(
                    "search",
                    JSONObject()
                        .put("query", "اغاني عربية")
                        .put("params", "EgIQAQ=="),
                    mweb = false
                )
                newHomePageResponse(
                    request.name,
                    collectVideos(resp).map { videoCard(it) },
                    false
                )
            }
        }
    }

    // ------------------------------------------------------------------
    // Search — videos + playlists + channels in one merged result.
    // ------------------------------------------------------------------

    override suspend fun search(query: String): List<SearchResponse> {
        val out = ArrayList<SearchResponse>()
        val vids = itube(
            "search",
            JSONObject().put("query", query).put("params", "EgIQAQ=="),
            mweb = false
        )
        out += collectVideos(vids).take(15).map { videoCard(it) }
        val pls = itube(
            "search",
            JSONObject().put("query", query).put("params", "EgIQAw=="),
            mweb = false
        )
        out += collectPlaylists(pls).take(15).map { playlistCard(it) }
        val chs = itube(
            "search",
            JSONObject().put("query", query).put("params", "EgIQAg=="),
            mweb = false
        )
        out += collectChannels(chs).take(10).map { channelCard(it) }
        return out
    }

    // ------------------------------------------------------------------
    // Browse paging (playlist items / channel uploads)
    // ------------------------------------------------------------------

    /** Videos of a browse target, following continuations. */
    private fun browseVideos(
        browseId: String,
        maxPages: Int,
        auth: Boolean = false
    ): Pair<List<YtVideo>, JSONObject?> {
        val all = LinkedHashMap<String, YtVideo>()
        var firstResp: JSONObject? = null
        var token: String? = null
        var page = 0
        while (page < maxPages) {
            val payload = JSONObject()
            if (token == null) {
                payload.put("browseId", browseId)
            } else {
                payload.put("continuation", token)
            }
            val resp = itube("browse", payload, mweb = true, auth = auth) ?: break
            if (firstResp == null) firstResp = resp
            for (v in collectVideos(resp)) {
                if (!all.containsKey(v.id)) all[v.id] = v
            }
            token = continuationOf(resp)
            if (token == null) break
            page++
        }
        return all.values.toList() to firstResp
    }

    /** v11 — playlists of a browse target, following continuations
     * (same loop as browseVideos). FEplaylists was fetched as a
     * single page, so users with more playlists than the first
     * page never saw the rest. */
    private fun browsePlaylists(
        browseId: String,
        maxPages: Int,
        auth: Boolean = false
    ): List<YtPlaylist> {
        val all = LinkedHashMap<String, YtPlaylist>()
        var token: String? = null
        var page = 0
        while (page < maxPages) {
            val payload = JSONObject()
            if (token == null) {
                payload.put("browseId", browseId)
            } else {
                payload.put("continuation", token)
            }
            val resp = itube("browse", payload, mweb = true, auth = auth) ?: break
            for (p in collectPlaylists(resp)) {
                if (!all.containsKey(p.id)) all[p.id] = p
            }
            token = continuationOf(resp)
            if (token == null) break
            page++
        }
        return all.values.toList()
    }

    /** header.pageHeaderRenderer.pageTitle / hero image of a browse response. */
    private fun browseTitle(root: JSONObject?): String? {
        if (root == null) return null
        return root.optJSONObject("header")
            ?.optJSONObject("pageHeaderRenderer")
            ?.optString("pageTitle")
            ?.ifBlank { null }
    }

    private fun browseHero(root: JSONObject?): String? {
        if (root == null) return null
        var out: String? = null
        walk(root) { o ->
            if (out == null && o.has("heroImage")) {
                // hero image view models carry image.sources arrays
                val hero = o.optJSONObject("heroImage")
                if (hero != null) {
                    walk(hero) { inner ->
                        if (out == null && inner.has("sources")) {
                            out = bestThumb(inner.optJSONArray("sources"))
                        }
                    }
                }
            }
        }
        return out
    }

    private fun episodesOf(videos: List<YtVideo>): List<Episode> =
        videos.mapIndexed { i, v ->
            newEpisode(watchUrl(v.id)) {
                this.name = v.title
                this.episode = i + 1
                this.season = 1
                this.posterUrl = v.thumb
            }
        }

    // ------------------------------------------------------------------
    // Load dispatch
    // ------------------------------------------------------------------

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
    // The ytube://signin card is SKIPPED (not a title); the single
    // video, playlist and channel responses are wired — a full
    // movie uploaded to YouTube gets its official trailer.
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
        return when {
            url.startsWith("ytube://signin") ||
                url.contains("/feed/playlists") -> newMovieLoadResponse(
                "تسجيل الدخول إلى يوتيوب",
                url,
                TvType.Movie,
                url
            ) {
                this.plot = "افتح إعدادات إضافة YouTube (من قائمة الإضافات) " +
                    "واضغط «فتح تسجيل الدخول» — سجّل بحسابك الأصلي بنفسك، " +
                    "وبعدها قسم «قوائمي» هيعرض قوائم تشغيل حسابك. " +
                    "كلمة السر لا تصل للإضافة أبدًا؛ يُحفظ فقط كوكيز الجلسة على جهازك."
            }

            url.contains("watch?v=") -> {
                val id = Regex("""[?&]v=([A-Za-z0-9_-]{11})""").find(url)
                    ?.groupValues?.get(1) ?: throw ErrorLoadingException("bad video url")
                val resp = itube(
                    "player",
                    JSONObject().put("videoId", id),
                    mweb = false
                )
                val vd = resp?.optJSONObject("videoDetails")
                val title = vd?.optString("title")?.ifBlank { null }
                    ?: "فيديو يوتيوب"
                val thumb = bestThumb(
                    vd?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
                )
                newMovieLoadResponse(title, url, TvType.Movie, url) {
                    this.posterUrl = thumb
                    this.backgroundPosterUrl = thumb
                    this.plot = vd?.optString("shortDescription")
                        ?.take(600)?.ifBlank { null }
                    this.trailers = trailerFor(title, isSeries = false, acceptPv = false)
                }
            }

            url.contains("list=") -> {
                val plId = Regex("""list=([A-Za-z0-9_-]+)""").find(url)
                    ?.groupValues?.get(1) ?: throw ErrorLoadingException("bad playlist url")
                // v11 — pass auth=true: the user's own playlists are
                // often private, and the VL browse without Cookie +
                // SAPISIDHASH returns empty ("playlist empty").
                val (videos, firstResp) = browseVideos("VL$plId", maxPages = 10, auth = true)
                if (videos.isEmpty()) throw ErrorLoadingException("playlist empty")
                val title = browseTitle(firstResp) ?: "قائمة تشغيل"
                val hero = browseHero(firstResp) ?: videos.firstOrNull()?.thumb
                newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodesOf(videos)) {
                    this.posterUrl = hero
                    this.backgroundPosterUrl = hero
                    this.trailers = trailerFor(title, isSeries = true, acceptPv = false)
                }
            }

            url.contains("/channel/") -> {
                val uc = Regex("""/channel/([A-Za-z0-9_-]+)""").find(url)
                    ?.groupValues?.get(1) ?: throw ErrorLoadingException("bad channel url")
                val uploadsId = "UU" + uc.drop(2)
                val (videos, firstResp) = browseVideos("VL$uploadsId", maxPages = 4)
                if (videos.isEmpty()) throw ErrorLoadingException("channel empty")
                val title = browseTitle(firstResp) ?: "قناة يوتيوب"
                val hero = browseHero(firstResp) ?: videos.firstOrNull()?.thumb
                newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodesOf(videos)) {
                    this.posterUrl = hero
                    this.backgroundPosterUrl = hero
                    this.trailers = trailerFor(title, isSeries = true, acceptPv = false)
                }
            }

            else -> throw ErrorLoadingException("unknown url")
        }
    }

    // ------------------------------------------------------------------
    // Playback — the app's built-in YouTube extractor does streams
    // and its links are what the app's download action saves.
    // ------------------------------------------------------------------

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

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val id = Regex("""[?&]v=([A-Za-z0-9_-]{11})""").find(data)
            ?.groupValues?.get(1)
            ?: Regex("""youtu\.be/([A-Za-z0-9_-]{11})""").find(data)
                ?.groupValues?.get(1)
        if (id == null) {
            emitDebug(listOf("YouTube", "no-id"), callback)
            return true
        }
        val raw = ArrayList<ExtractorLink>()
        runCatching {
            loadExtractor(watchUrl(id), data, subtitleCallback) { link ->
                raw += link
            }
        }
        if (raw.isEmpty()) {
            emitDebug(listOf("YouTube", "ext=0", "id=$id"), callback)
            return true
        }
        // Originals first (playback), then clearly labeled DIRECT
        // DOWNLOAD copies of the same direct files — the app's
        // download button next to each saves the file itself.
        for (link in raw) callback(link)
        for (link in raw) {
            val isAudio = link.url.contains("mime=audio") ||
                link.name.contains("audio", ignoreCase = true)
            val label = when {
                isAudio -> "⬇ تحميل الأغنية — صوت فقط"
                link.quality in 100..4320 -> "⬇ تحميل مباشر — ${link.quality}p"
                else -> "⬇ تحميل مباشر"
            }
            runCatching {
                callback(
                    newExtractorLink(name, label, link.url, link.type) {
                        this.referer = link.referer
                        this.quality = link.quality
                        this.headers = link.headers
                    }
                )
            }
        }
        return true
    }
}
