// MovizLand CloudStream plugin module.
// v6 (2026-12-29): site moved moviz.land -> movz.land; wp-json on the
// old domain is Cloudflare-challenged, so series grouping died and
// episodes never showed. mainUrl/categories now movz.land; series
// tags widened (anime tag forms) with normalized grouping + search
// merge; loadLinks digs every server first (proven host classes),
// loadExtractor fallback; DEBUG unroutable (was a playable test clip).
version = 6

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
