// Elif CloudStream plugin module.
// v1 (2026-12-30): w.elif.news with Brestj/MovizLand/HotCima spec:
// all distinct top sections, all pages sideways, one poster per
// series, complete episodes, full paged search, dig-first playback,
// unroutable DEBUG with per-host trail, Trailer v4. Sandbox is
// Cloudflare-walled; shipped Abodabodd Elif v2 artifact supplied
// the verified selectors and xtgo/data-embed playback chain.
version = 1

android {
    namespace = "com.elif"
}

cloudstream {
    description = "Elif (اليف فيديو) - Arabic portal: Turkish/Arabic/foreign/Indian/anime series, movies, Arabic movies, TV programs"
    authors = listOf("Saher")
    status = 1
    tvTypes = listOf("Movie", "TvSeries", "Anime")
    language = "ar"
}

// CI retrigger after transient JitPack resolution failure (run 52658959171).
// JitPack metadata verified live again; retrigger.
