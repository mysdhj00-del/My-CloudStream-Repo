// Brestj CloudStream plugin module.
// v16: merge sibling series records (per-season / per-variant hubs)
// via site search in load(), variant-aware episode dedup — one card
// no longer shows only one record's episodes (اشرف تك, توب شيف).
// v15: complete episode lists (group split anchors by URL; the v13/v14
// href dedup poisoned by info-less play anchors showed exactly 2
// episodes per series); v14 diagnostic row removed.
version = 16

android {
    namespace = "com.brestj"
}

cloudstream {
    description = "Brestj - Arabic dubbed/subtitled movies, series and anime"
    authors = listOf("Saher")

    /**
     * Status: 0 = Down, 1 = Ok, 2 = Slow, 3 = Beta-only
     */
    status = 1

    tvTypes = listOf("Movie", "TvSeries", "Anime")
    language = "ar"
}
