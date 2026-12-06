// FaselHdx CloudStream plugin module.
version = 3
// CI note: two v3 runs died on a transient JitPack 404 for the gradle
// plugin POM (resolved live from here); this touch re-triggers the
// build with a fresh Gradle cache so the miss is not reused.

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
