// FaselHdx CloudStream plugin module.
version = 5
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
