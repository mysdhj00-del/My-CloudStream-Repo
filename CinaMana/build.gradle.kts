// CinaMana CloudStream plugin module.
version = 8

android {
    namespace = "com.cinamana"
}

cloudstream {
    description = "CinaMana - أفلام ومسلسلات وأنمي من موقع سينمانا"
    authors = listOf("Saher")

    /**
     * Status: 0 = Down, 1 = Ok, 2 = Slow, 3 = Beta-only
     */
    status = 1

    tvTypes = listOf("Movie", "TvSeries", "Anime")
    language = "ar"
}
