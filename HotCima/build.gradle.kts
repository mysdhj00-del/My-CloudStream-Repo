// HotCima CloudStream plugin module.
// v1 (2026-12-29, Mohamed's order): new addon for hotcima.com with
// Brestj's full specifications — every feature, strength, speed,
// search; past mistakes not repeated. Live census: custom PHP site,
// no Cloudflare wall; 88 home sections (menu archives, every
// presented movie/series category incl. Ramadan, movie years
// 2028->2000), ALL pages in sideways scroll (cursor + cross-page
// seen-set; past-end pages clamp to the last page), ONE poster per
// series, complete episodes (grouped by URL, season headings
// tracked), full paged search, dig-first 3-stage loadLinks
// (7 host classes dig-proven live, byte-checked), unroutable DEBUG
// with per-host trail, Trailer v4.
version = 1

android {
    namespace = "com.hotcima"
}

cloudstream {
    description = "HotCima (هوت سيما) - Arabic portal: Arabic/foreign/Indian/Turkish/anime movies, series, film collections, live TV"
    authors = listOf("Saher")

    /**
     * Status: 0 = Down, 1 = Ok, 2 = Slow, 3 = Beta-only
     */
    status = 1

    tvTypes = listOf("Movie", "TvSeries", "Anime", "Live")
    language = "ar"
}
