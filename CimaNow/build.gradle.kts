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
// v2 (2026-12-31): black screen on device; Elif per-section bounds
// copied onto 141 sequential sections without rescaling. First-paint
// budget: home page-1 plain-only 6 s, one deferred solve from the
// third row per 10 min, per-section elapsed budget, circuit breaker
// after 5 consecutive network failures (instant DIAG rows).
// v3 (2026-12-31): episodes/seasons not grouped under one poster for
// any content type (series/programs/shows; films stay films). Card
// titles are bare names (episode in spaceless الحلقةNN li, season in
// tabs) so v2 title-marker grouping returned null and search repeated
// posters; episode extraction missed compact جN-حN slugs (9,377 posts)
// so hub load() collected zero and fell back to Movie (الكبير اوى ج6
// opened as فيلم). v3 collapses series-shaped cards by stripped-title
// key everywhere (hub URL preferred), extraction accepts spaceless /
// compact / ordinal shapes, sibling hubs from raw anchors, series
// load never mislabels as Movie.
// v4 (2026-12-31): episode collection incomplete on device (الكبير
// اوي showed season 8 eps 14-30 only, other seasons missing). The
// site search pager uses &page=N; the merge requested &paged=N,
// which returns the landing fallback with zero cards, so collection
// silently ended after search page 1 (18 cards). v4 uses &page=N in
// merge + search, bound 16 pages under a 75 s deadline, solve only
// on merge page 1, landing fallback ends merge, plot names collected
// episode count + seasons.
// v5 (2026-12-31): complete but slow; rebuild to Brestj lightness:
// hub-first collection with expected-count early exit, parallel
// search-merge/sibling-hub/switch/dig fetches (bounded executor +
// raw HttpURLConnection), merge deadline 30 s, session caches
// (page text 5 min, collected series 30 min), home fetch-ahead
// capped, trailer fetch capped. Completeness/grouping unchanged.
// v6 (2026-12-31): panel consensus + investigation mechanism. v5 still
// slow; الكبير اوى from Ramadan showed one season eps 13-30. Proven
// gates zeroing search pages 2-6: merge deadline set before page 1
// (solve burn ate it), challenged parallel batch dropped silently,
// in-order future await discarding completed batch-mates, pager regex
// vs WP &#038;page= escaping, partial/landing cache poisoning. Fixes:
// deadline after page 1, sequential retry of failed batch pages,
// harvest completed futures first, pager from DOM anchors, cache only
// complete/cleanly-exhausted, never cache landing/errors. Panel:
// parallelism cap 4, progressive loadLinks emission, 8 s per-server
// dig budget, canonical hierarchical category URLs (27 categories,
// sitemap census) skipping one redirect per home row. Sections stay 141.
// v7 (2026-12-31): home loads one section, rest all DIAG. Landing
// fallback 200 accepted as success (zero cards, never solved), one
// deferred solve per 10 min poisoned later rows, circuit breaker
// condemned remaining rows, marker-less 403 never solve-eligible,
// section DIAG cards pointed at /home/. v7: landing = challenge
// everywhere, 403/503/429 solve-eligible, recovery solve from row 2
// bounded by 60 s failure cooldown only, solved-mode clearance
// reuse + plain cookie jar, breaker removed (every row can recover,
// reset on success, no negative caching), fetch-ahead only on
// all-duplicate pages, DIAG cards open their own record.
// v8 (2026-12-31): v7 verdict «نفس الوضع» on device; Mohamed ordered
// the home lightened to أحدث الإضافات, الأكثر مشاهدة, الأفلام الأجنبية,
// الأفلام العربية, التركية المدبلجة عربي (year shelves 2021-2017 as
// presented; no single category in census), أقسام رمضان 2026-2017,
// diagnostic row last — 19 content rows. Stronger per-row recovery:
// solve from row 1 on phone, killer-first once plain is proven
// landing/challenged in the session, 45 s solve cap, 60 s failure
// cooldown, longer per-row budget.
// v9 (2026-12-31): v8 still challenged on device (section + detail
// code=403 via=challenged-cool, Just a moment...): the background
// solve itself fails for this site. Mirrors all 301 to cimanow.cc
// (same CF zone); Render relay egress also 403. Routes layered:
// (1) manual-pass harvest via settings gear (foreground WebView,
// user passes once, cf_clearance + exact UA saved, via=manual);
// (2) Wecima2-aligned automatic (persistent killer never reset,
// interceptor-first, host-default timeout, simple desktop headers
// + Referer, homepage warm-up, via=killer); (3) plain fallback.
// v10 (2026-12-31): Mohamed ordered study of the Arabic-repo
// addon; problem persisted on v9. Shipped-artifact study:
// mehdigm-stream CimaNow v12 status 1 (pushed same day) has NO
// CloudflareKiller in dex — direct native-WebView-UA fetch +
// WebKit CookieManager sync + Referer /home/, and on 403 a
// probed sticky SOCKS5 proxy pool. Our defects: desktop UA vs
// native solver UA (clearance UA-bound), CookieManager never
// read, Referer /, no alternate exit, killer-first + warm-up
// extra challenged hits, hierarchical category URLs. v10
// merges the proven route (TLS verification ON, no site
// cookies via proxy — studied addon disables TLS, not merged),
// flat categories, manual harvest kept first.
// v11 (2026-12-31): v10 still failing; full-latitude order.
// Defects: no fetch deadline (worst row past host patience),
// HttpURLConnection vs studied OkHttp transport, narrow pool,
// direct-block stranding, UA fallback cache, gear harvest
// refusing non-cf_clearance passes, background solve proven
// failing. Live routes: HTML/wp-json/mirrors/relay/reader/
// archive walled or stale; RSS /feed/?category_name= passes
// for every section. v11: OkHttp transport, hard deadlines,
// SOCKS5+HTTP port-ranked pool, visible WebView render +
// JS-fetch session, feed catalog fallback, gear one-tap fix.
// v12 (2026-12-31): v11 partial on device (one poster row,
// grey feed rows, overlay bleed). Solve/render every home row,
// anti-VPN warning marker, zero-card retry, alpha-0 render
// container, keyless IMDb posters for feed cards.
// v13 (2026-12-31): panel consensus — home feed-first +
// local cache, killer/SOCKS5/permanent overlay deleted,
// visible WebView session only on title tap.
// v14 (2026-12-31): Mohamed chose fixing ours. Audit defects
// fixed: dead killer/proxy code actually deleted, visible
// full-screen harvest (v13 alpha-0 could never be passed),
// session-first direct, home real-poster upgrade with session,
// fresh feed cache first, PNG title card, site-scoped cookies.
version = 14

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
