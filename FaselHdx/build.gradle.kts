// FaselHdx CloudStream plugin module.
version = 7
// v7 is an INSTALL FIX, second attempt (2026-12-07). The v6
// hypothesis was WRONG: the four APIs v6 removed (WebViewResolver
// / M3u8Helper / requestCreator / getCookieHeaders) ALL EXIST in
// the host (verified against the real CloudStream 4.9.1 dex), so
// v6 showed the SAME warning triangle. Decisive evidence (his
// screenshot 2026-12-07 00:58): the host is CloudStream on his
// phone; the dialog is ErrorLoadingException "Unable to load
// plugin FaselHdx" from AndroidRepositoryManager.kt:235 — that
// file exists only from CloudStream 4.9.0, and line 235 is the
// throw right after PluginManager.loadPlugin(...) returns false
// (read from the real source, master + v4.9.0 + v4.9.1,
// byte-identical). loadPlugin returns false when the manifest is
// missing/unparseable, the plugin class fails to load or
// instantiate, or load() throws; the real cause is swallowed
// (only logged, never shown). A full dex audit of v6 against the
// real 4.9.1 dex finds ZERO missing references, so no single
// missing API explains it. v7 therefore shrinks the load chain
// to EXACTLY the APIs the addons that load on his device
// reference (HorrorMovies v54, MovieBoxIN v17, EgyDead v30,
// Brestj, CinaMana, FasselHD, Goojara — each verified by reading
// its shipped dex): setPosterHeaders (x3) REMOVED (posters load
// without custom headers; the v6 comment claimed this removal
// but three calls survived in v6 — v7 really removes them);
// SearchQuality + setQuality REMOVED (no card quality badge);
// Episode.getData() REMOVED from the episode dedup (now
// Pair(season, episode)); JSONObject.optString(String, String)
// -> optString(String) (the form every working addon uses);
// jsoup Elements.* convenience calls -> Element-level access
// (firstOrNull()?.attr/text, map-join for the synopsis,
// firstOrNull() == null for the empty check). Plugin.load()
// wraps provider construction + registration in runCatching
// (logged via android.util.Log) so a failure there can no
// longer kill the plugin load. NOT reintroduced: WebViewResolver
// / M3u8Helper / requestCreator / getCookieHeaders. Kept: .biz
// base URL + .downloadLinks POST fast path + Brestj merges +
// recoverable killer + session persistence + TV/phone split +
// Trailer v4 + the merged DEBUG line. If v7 still shows the
// triangle, the next step is his CloudStream version (update to
// 4.9.1) or the full "caused by" chain from the error dialog
// (logcat only).
// v6 is an INSTALL FIX (2026-12-07), hypothesis now known
// WRONG (see v7 note above): v5 would not install in
// Yumeiro (warning triangle at install — dex failed to load/verify).
// Dex comparison proved v5 was the first addon in this repo to
// reference WebViewResolver, M3u8Helper, CloudflareKiller
// .getCookieHeaders and nicehttp requestCreator — none of them is
// referenced by ANY addon that installs and works in this host.
// v6 removes every unproven reference (no WebViewResolver /
// M3u8Helper / requestCreator / getCookieHeaders / setDuration /
// setPosterHeaders); the iframe path now fetches the iframe page
// and emits direct .m3u8/.mp4 links as plain ExtractorLinks, plus
// loadExtractor on the iframe URL; poster headers are built by
// hand from the saved clearance. Duration dropped (optional).
// Also fixed: stage-3 loadExtractor forwarded no link (found=true
// only) — it now forwards each link to the real callback.
// v5 is a REBUILD on the WORKING Fassel addon (2026-12-06):
// alyabroudy1/Abu-Repo, provider FaselHD v12 (status 1). The data
// layer now targets faselhds.biz (alt: faselhd.club) with the
// studied repo's exact flow — plain app.get first, killer only on
// a "Just a moment..." challenge, same path on the alt domain;
// home = the .biz section paths; cards = div#postList columns
// (div.postDiv a / img data-src / img alt / .quality); load() =
// the .biz selectors (div.epAll, div.posterImg, div#singleList,
// div.singleDesc, div#seasonList ?p= seasons, sequential);
// loadLinks() = .downloadLinks POST first, then the
// iframe[name=player_iframe] WebViewResolver master.m3u8 path,
// then the Brestj generic 3-stage fallback. Kept from v3/v4:
// recoverable killer, saved-clearance session persistence,
// split TV/phone paths, visible load() failure pages, Trailer v4.
// The v4 diagnostic home row is removed (speed); only the
// failed-section DIAG card and one compact DEBUG line remain.

android {
    namespace = "com.faselhdx"
}

cloudstream {
    description = "FaselHdx - FaselHD movies, series and anime (faselhds.biz)"
    authors = listOf("Saher")

    /**
     * Status: 0 = Down, 1 = Ok, 2 = Slow, 3 = Beta-only
     */
    status = 1

    tvTypes = listOf("Movie", "TvSeries", "Anime")
    language = "ar"
}
