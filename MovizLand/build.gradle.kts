// MovizLand CloudStream plugin module.
// v6 (2026-12-29): site moved moviz.land -> movz.land; wp-json on the
// old domain is Cloudflare-challenged, so series grouping died and
// episodes never showed. mainUrl/categories now movz.land; series
// tags widened (anime tag forms) with normalized grouping + search
// merge; loadLinks digs every server first (proven host classes),
// loadExtractor fallback; DEBUG unroutable (was a playable test clip).
// v7 (2026-12-29): film playback still failed (Fight Against Evil 3,
// srv=4 ext=0 dig=0 up=3): 3 servers are playmogo (Cloudflare 403 to
// dig/extractor/relay) and the up=3 upbom mp4s 302 to dl365s nodes
// whose HTTPS empty-replies while HTTP serves 206. upbom directs now
// rewritten to http://<final-host> (h param is base64 of that host)
// with https fallback; DEBUG v7 carries per-host outcome trail.
// v8 (2026-12-29, Mohamed's order): ALL site sections in the home
// (138 rows from a live census: latest, Ramadan 2026->2021, menu
// archives, categories, genres), ALL pages in sideways scroll
// (per-section cursor + cross-page seen-set + fetch-ahead), ONE
// poster per series everywhere. Home returns the Brestj way with
// sequentialMainPage + per-section isolation (explicit
// HomePageList/isHorizontalImages removed). load() learned series
// hubs (/series/) and collections (/assemblies/).
version = 8

android {
    namespace = "com.movizland"
}

cloudstream {
    description = "MovizLand (موفيز لاند) - Arabic portal: foreign/Arabic movies, Arabic + foreign + Turkish (subbed/dubbed) series, anime"
    authors = listOf("Saher")

    /**
     * Status: 0 = Down, 1 = Ok, 2 = Slow, 3 = Beta-only
     */
    status = 1

    tvTypes = listOf("Movie", "TvSeries")
    language = "ar"
}
