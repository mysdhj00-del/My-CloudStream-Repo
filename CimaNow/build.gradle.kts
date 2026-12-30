// CimaNow CloudStream plugin module.
// v1 (2026-12-31): cimanow.cc (سيما ناو) with Brestj/MovizLand/HotCima/
// Elif spec: every presented section (latest, most-watched, Ramadan
// 2026-2017, series/film mains, programs, kids, plays, concerts,
// complete seasons, year shelves, release years 2026-2010), all pages
// sideways, one poster per series, complete episodes with sibling
// merge, full paged search, dig-first playback, unroutable DEBUG with
// stage trail, Trailer v4. Sandbox is Cloudflare-walled on HTML;
// structure from sitemap census + text crawler + studied reference
// code. Built after the third-party cimanow addon crashed on
// CloudStream 4.9.0+ (Episode constructor NoSuchMethodError); this
// build uses only helper constructors. Home never returns nothing:
// bounded fetches, one bounded solve per call, cooldown on any solver
// failure, DIAG card + diagnostic row.
version = 1

android {
    namespace = "com.cimanow"
}

cloudstream {
    description = "CimaNow (سيما ناو) - Arabic portal: series, movies, Ramadan, programs, anime"
    authors = listOf("Saher")
    status = 1
    tvTypes = listOf("Movie", "TvSeries", "Anime")
    language = "ar"
}
