// Brestj CloudStream plugin module.
// v18: site moved brstejj.hair -> brsteej.space and renamed detail
// URLs watch1.php?vid= -> /episode/<id>/, series2.php?id= ->
// /series/<id>/ (ids unchanged); selectors/mainUrl updated, old
// shapes tolerated and normalized — catalog shows again.
// v17: merge searchCore strips a trailing bare season number
// ("Top Chef 5" -> "Top Chef") and the merge no longer stops on a
// zero-new search page — sibling seasons (S4, VIP) merge in from
// the Top Chef 5 hub too (53 -> 71).
// v16: merge sibling series records (per-season / per-variant hubs)
// via site search in load(), variant-aware episode dedup — one card
// no longer shows only one record's episodes (اشرف تك, توب شيف).
// v15: complete episode lists (group split anchors by URL; the v13/v14
// href dedup poisoned by info-less play anchors showed exactly 2
// episodes per series); v14 diagnostic row removed.
version = 18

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
