// FaselHdx CloudStream plugin module.
version = 4
// v4 is DIAGNOSTIC (panel consensus, 2026-12-06): split TV/phone
// paths, Step 0 home diagnostic row, visible load() failure pages,
// saved-clearance session persistence. No fix guess is encoded.

android {
    namespace = "com.faselhdx"
}

cloudstream {
    description = "FaselHdx - FaselHD movies, series and anime (faselhd.cc)"
    authors = listOf("Saher")

    /**
     * Status: 0 = Down, 1 = Ok, 2 = Slow, 3 = Beta-only
     */
    status = 1

    tvTypes = listOf("Movie", "TvSeries", "Anime")
    language = "ar"
}
