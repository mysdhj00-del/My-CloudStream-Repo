package com.movizland

import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TrailerData
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.json.JSONArray
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

/**
 * MovizLand (موفيز لاند) — big Arabic WordPress portal.
 *
 * v6 (2026-12-29): the site moved moviz.land -> movz.land. HTML pages
 * still arrive through the 301, but wp-json on the OLD domain answers
 * a Cloudflare «Just a moment...» 403, so load() grouping died and
 * every series opened as a movie with zero episodes (Mohamed's
 * report: «انمي أفاتار أسطورة كورا» with no episode list). mainUrl and
 * the category URLs now point at movz.land, where wp-json answers 200.
 * Series tags also widened: anime tags are «انمي X مدبلج» /
 * «مشاهدة انمي X مدبلج», not «تحميل مسلسل X» — candidates are matched
 * by normalized tag core (مشاهده/مشاهدة, انمى/انمي, ى/ة/أ variants
 * folded) and the max-count tag wins; a wp-json search merge adds
 * sibling seasons/records; dedup is (season, episode, dub/sub).
 *
 * Playback v6: v5 relied on loadExtractor for 12 of 14 server hosts
 * and dug only 1vid/vidspeed.org; on-device ext=0/dig=0 and the
 * playable Mux DEBUG clip auto-played. Live census: dig (fetch embed,
 * entity-unescape, plain + packed-JS direct extraction) yields real
 * m3u8/mp4 for 1vid, vidspeeds, vidoba, anafast, mp4plus, uqload,
 * vidmoly, mixdrop and ok.ru. v6 digs EVERY server first (dig-proven
 * hosts ranked first), loadExtractor only as fallback, with an
 * emission target + deadline. DEBUG is unroutable (127.0.0.1),
 * labelled v6, always emitted last.
 *
 * v7 (2026-12-29): Korra episodes confirmed on-device, but film
 * playback still failed («Fight Against Evil 3»: srv=4 ext=0 dig=0
 * up=3, player auto-advanced to the unroutable DEBUG). Traced live:
 * the 4 servers are 1 upbom + 3 playmogo; playmogo answers a
 * Cloudflare 403 challenge to dig, loadExtractor AND the relay, so
 * dig/ext=0 is the wall, not a parser miss. The up=3 links are
 * upbom's direct mp4s on cdn198.upbom.cam, which 302 to
 * https://sNNNdN.dl365s.com — and some dl365s nodes (s204d1, s202d1,
 * s303d1 for this film) empty-reply every HTTPS request (6/6 curl
 * exit 52) while plain HTTP on the same nodes serves 206 + ftyp
 * (6/6); other nodes (s302d6) serve both. The newest films are
 * upbom-ONLY (srv=1), so this broke the whole class. The embed's
 * ?h= parameter is base64 of the final dl365s host, so v7 rewrites
 * each upbom mp4 to http://<final-host>/download/... (CloudStream
 * allows cleartext) and appends the https form after, per quality.
 * DEBUG v7 also carries a per-host outcome trail (h=upbom:ok6,
 * playmogo:cf403/ext0x3) so the next screenshot names each stage.
 *
 * v8 (2026-12-29, Mohamed's order: «اجعل كل أقسام الموقع تظهر
 * المسلسلات وأفلام ويظهر كل الصفحات في تمرير الجانبي مثل مسلسلات
 * رمضان 2021 الي 2026 ولا أريد تكرار البوستر يكفي بوستر واحد يظهر
 * تحته كل الحلقات»): home rebuilt from a live census — 138 sections
 * (latest films/series, Ramadan 2026→2021 + مسلسلات رمضان + برامج
 * رمضان, menu archives aflam/mosalsalat/collections trees, every
 * category with count >= 10 that is not a spelling-duplicate or a
 * genre twin, 49 real genres from /browse/). Every section is an
 * archive with full sideways pagination: per-section cursor +
 * cross-page seen-set (one poster per series across ALL pages,
 * grouped by normalized series name), fetch-ahead until 10 fresh
 * cards (max 4 site pages/call) so an already-seen episode page
 * never returns an empty row while site pages remain, hasNext from
 * the pagination next-page link only. Home returns the Brestj way
 * (newHomePageResponse per section; the explicit
 * explicit horizontal-list shape is gone) with
 * sequentialMainPage and per-section failure isolation.
 * load() learned the two new card targets: /series/{slug}/ hubs
 * (mosalsalat cards; hub page lists only a couple of episodes, so
 * load delegates to a matching episode post) and
 * /assemblies/{slug}/ collections (paginated episode/film posts).
 * Playback, grouping, Trailer v4 untouched; DEBUG label v8.
 *
 * Traced live 2026-10-23, re-traced 2026-12-29:
 * - Content = WP posts, ONE per movie / per episode. Titles:
 *   «مشاهده فيلم X» / «مشاهده مسلسل X الحلقة N» (multi-season:
 *   «… الموسم الثاني الحلقة N»). wp-json is OPEN on movz.land
 *   (posts/tags/categories) but posts have NO featured image —
 *   posters live in the theme's card data-image and og:image.
 * - Listings: hubs /movies/ and /series/ carry named sections of
 *   .movie-slide cards; category archives /category/{slug}/page/{n}/
 *   carry .archive-card; site search /?s= carries .search-card.
 *   All card types expose data-title / data-url / data-image.
 * - Playback: watch page {post}/watch/ lists .server-card buttons
 *   (data-src embeds). Census 2026-12-29: hgcloud.to, ok.ru,
 *   vidmoly.org, bysesukior.com, voe.sx, mp4plus.org, anafast.org,
 *   vidoba.org, uqload.vc/.net, vk.ru/vkvideo.ru, vidspeeds.org,
 *   mixdrop.top, playmogo.com, 1vid.xyz, mp4upload.com; exclusive
 *   titles may carry ONE upbom.cam card («سيرفر موفيز لاند») whose
 *   embed page lists DIRECT mp4s (360/720/1080).
 */
class MovizLandProvider : MainAPI() {
    override var mainUrl = "https://movz.land"
    override var name = "موفيز لاند"
    override var lang = "ar"
    override val hasMainPage = true
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)
    // 138 home sections: load rows one at a time so a parallel
    // burst cannot hang or exit the home (HorrorMovies lesson).
    override var sequentialMainPage = true

    private val browserUA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
    private val uaHeaders = mapOf("User-Agent" to browserUA)

    // 138 sections from the 2026-12-29 live census (probe_v8.md):
    // latest, Ramadan 2026->2021, menu archives, categories, genres.
    // Every entry is an archive path paginated sideways to its end.
    override val mainPage = mainPageOf(
        "arc:aflam/" to "أحدث الأفلام",
        "arc:mosalsalat/" to "أحدث المسلسلات",
        "arc:category/series/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%b1%d9%85%d8%b6%d8%a7%d9%86-2026/" to "مسلسلات رمضان 2026",
        "arc:category/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%b1%d9%85%d8%b6%d8%a7%d9%86-2025/" to "مسلسلات رمضان 2025",
        "arc:category/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%b1%d9%85%d8%b6%d8%a7%d9%86-2024/" to "مسلسلات رمضان 2024",
        "arc:category/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%b1%d9%85%d8%b6%d8%a7%d9%86-2023/" to "مسلسلات رمضان 2023",
        "arc:category/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%b1%d9%85%d8%b6%d8%a7%d9%86-2022/" to "مسلسلات رمضان 2022",
        "arc:category/series/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%b1%d9%85%d8%b6%d8%a7%d9%86-2021/" to "مسلسلات رمضان 2021",
        "arc:category/series/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%b1%d9%85%d8%b6%d8%a7%d9%86/" to "مسلسلات رمضان",
        "arc:category/%d8%a8%d8%b1%d8%a7%d9%85%d8%ac-%d8%b1%d9%85%d8%b6%d8%a7%d9%86-2023/" to "برامج رمضان 2023",
        "arc:category/%d8%a8%d8%b1%d8%a7%d9%85%d8%ac-%d8%b1%d9%85%d8%b6%d8%a7%d9%86-2022/" to "برامج رمضان 2022",
        "arc:category/%d8%a8%d8%b1%d8%a7%d9%85%d8%ac-%d8%b1%d9%85%d8%b6%d8%a7%d9%86-2021/" to "برامج رمضان 2021",
        "arc:aflam/arabic/" to "افلام عربي",
        "arc:aflam/foreign/" to "افلام اجنبي",
        "arc:aflam/turkish/" to "افلام تركي",
        "arc:aflam/indian/" to "افلام هندي",
        "arc:aflam/asian/" to "افلام اسيوي",
        "arc:aflam/anime/" to "افلام انمي مترجمة",
        "arc:aflam/translated/" to "افلام مترجمة",
        "arc:aflam/dubbed/" to "افلام مدبلجة",
        "arc:mosalsalat/arabic/" to "مسلسلات عربي",
        "arc:mosalsalat/turkish/" to "مسلسلات تركي",
        "arc:mosalsalat/foreign/" to "مسلسلات اجنبي",
        "arc:mosalsalat/indian/" to "مسلسلات هندي",
        "arc:mosalsalat/asian/" to "مسلسلات اسيوي",
        "arc:mosalsalat/anime/" to "انمي مترجم",
        "arc:mosalsalat/translated/" to "مسلسلات مترجمة",
        "arc:mosalsalat/dubbed/" to "مسلسلات مدبلجة",
        "arc:collections/" to "سلاسل الأفلام",
        "arc:collections/foreign/" to "سلاسل افلام اجنبية",
        "arc:collections/arabic/" to "سلاسل افلام عربية",
        "arc:collections/anime/" to "سلاسل افلام انمي",
        "arc:collections/turkish/" to "سلاسل افلام تركية",
        "arc:collections/indian/" to "سلاسل افلام هندية",
        "arc:collections/asian/" to "سلاسل افلام اسيوية",
        "arc:category/series/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%b9%d8%b1%d8%a8%d9%8a%d8%a9/" to "مسلسلات عربية",
        "arc:category/movies/%d8%a3%d9%81%d9%84%d8%a7%d9%85-%d8%a3%d8%ac%d9%86%d8%a8%d9%8a-%d9%85%d8%aa%d8%b1%d8%ac%d9%85%d9%87/" to "افلام اجنبية",
        "arc:category/series/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%a7%d9%87%d9%88%d8%a7%d9%83/" to "مسلسلات اهواك",
        "arc:category/series/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%a7%d8%ac%d9%86%d8%a8%d9%8a%d8%a9/" to "مسلسلات اجنبية",
        "arc:category/series/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%aa%d8%b1%d9%83%d9%8a%d8%a9-%d9%85%d8%aa%d8%b1%d8%ac%d9%85%d8%a9/" to "مسلسلات تركية مترجمة",
        "arc:category/kids/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d9%83%d8%b1%d8%aa%d9%88%d9%86/" to "مسلسلات كرتون",
        "arc:category/series/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%aa%d8%b1%d9%83%d9%8a%d8%a9-%d9%85%d8%af%d8%a8%d9%84%d8%ac%d8%a9/" to "مسلسلات تركية مدبلجة",
        "arc:category/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d9%85%d8%b5%d8%b1%d9%8a%d8%a9/" to "مسلسلات مصرية",
        "arc:category/kids/%d8%a7%d9%84%d9%85%d8%ad%d9%82%d9%82-%d9%83%d9%88%d9%86%d8%a7%d9%86-%d9%85%d8%aa%d8%b1%d8%ac%d9%85/" to "المحقق كونان مترجم",
        "arc:category/kids/%d9%88%d9%86-%d8%a8%d9%8a%d8%b3-%d9%85%d8%aa%d8%b1%d8%ac%d9%85/" to "ون بيس مترجم",
        "arc:category/movies/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d9%87%d9%86%d8%af%d9%8a%d8%a9/" to "افلام هندية",
        "arc:category/kids/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d9%83%d8%b1%d8%aa%d9%88%d9%86/" to "افلام كرتون",
        "arc:category/series/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%a7%d8%b3%d9%8a%d9%88%d9%8a%d8%a9/" to "مسلسلات اسيوية",
        "arc:category/series/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d9%82%d8%b5%d9%8a%d8%b1%d8%a9/" to "مسلسلات قصيرة",
        "arc:category/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%a7%d9%86%d9%85%d9%8a/" to "مسلسلات انمي",
        "arc:category/series/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%aa%d8%b1%d9%83%d9%8a%d8%a9/" to "مسلسلات تركية",
        "arc:category/movies/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%a7%d8%ac%d9%86%d8%a8%d9%8a%d8%a9-2025/" to "افلام اجنبية 2025",
        "arc:category/movies/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%a7%d8%ac%d9%86%d8%a8%d9%8a%d8%a9-2026/" to "افلام اجنبية 2026",
        "arc:category/%d9%86%d8%a7%d8%b1%d9%88%d8%aa%d9%88-%d8%b4%d9%8a%d8%a8%d9%88%d8%af%d9%86-%d9%85%d8%aa%d8%b1%d8%ac%d9%85/" to "ناروتو شيبودن مترجم",
        "arc:category/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d9%87%d9%86%d8%af%d9%8a%d8%a9/" to "مسلسلات هندية",
        "arc:category/%d8%a8%d8%b1%d8%a7%d9%85%d8%ac-%d8%aa%d9%84%d9%81%d8%b2%d9%8a%d9%88%d9%86%d9%8a%d8%a9-tv-shows/" to "برامج تلفزيونية - TV Shows",
        "arc:category/%d9%85%d8%b3%d8%b1%d8%ad%d9%8a%d8%a7%d8%aa/" to "مسرحيات",
        "arc:category/series/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d9%87%d9%86%d8%af%d9%8a%d8%a9-%d9%85%d8%af%d8%a8%d9%84%d8%ac%d8%a9/" to "مسلسلات هندية مدبلجة",
        "arc:category/movies/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%a7%d9%88%d9%86-%d9%84%d8%a7%d9%8a%d9%86-2021/" to "افلام اون لاين 2021",
        "arc:category/%d9%85%d9%86-%d8%a7%d9%84%d9%86%d8%b8%d8%b1%d8%a9-%d8%a7%d9%84%d8%ab%d8%a7%d9%86%d9%8a%d8%a9-%d9%85%d8%af%d8%a8%d9%84%d8%ac/" to "من النظرة الثانية مدبلج",
        "arc:category/movies/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%a7%d8%ac%d9%86%d8%a8%d9%8a%d8%a9-2022/" to "افلام اجنبية 2022",
        "arc:category/%d8%a3%d9%81%d9%84%d8%a7%d9%85-%d8%a3%d9%81%d9%84%d8%a7%d9%85-%d9%85%d8%aa%d8%b1%d8%ac%d9%85%d9%87-2027/" to "أفلام مترجمه 2027",
        "arc:category/%d9%85%d8%b3%d9%84%d8%b3%d9%84-the-walking-dead-%d8%ac%d9%85%d9%8a%d8%b9-%d8%a7%d9%84%d9%85%d9%88%d8%a7%d8%b3%d9%85/" to "مسلسل The Walking Dead جميع المواسم",
        "arc:category/%d9%85%d8%b3%d9%84%d8%b3%d9%84-the-vampire-diaries-%d8%ac%d9%85%d9%8a%d8%b9-%d8%a7%d9%84%d9%85%d9%88%d8%a7%d8%b3%d9%85/" to "مسلسل The Vampire Diaries جميع المواسم",
        "arc:category/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%b9%d8%b1%d8%a8%d9%8a%d8%a9-2023/" to "مسلسلات عربية 2023",
        "arc:category/hunter-x-hunter-%d9%85%d8%aa%d8%b1%d8%ac%d9%85/" to "Hunter X Hunter مترجم",
        "arc:category/movies/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d9%85%d8%af%d8%a8%d9%84%d8%ac%d8%a9-%d9%83%d8%a7%d9%85%d9%84%d9%87/" to "افلام اجنبى مدبلجة",
        "arc:category/%d8%a7%d9%81%d9%84%d8%a7%d9%85/" to "افلام",
        "arc:category/movies/%d8%a3%d9%81%d9%84%d8%a7%d9%85-%d8%b5%d9%8a%d9%86%d9%8a/" to "أفلام صيني",
        "arc:category/%d9%85%d8%b3%d9%84%d8%b3%d9%84-the-100-%d8%ac%d9%85%d9%8a%d8%b9-%d8%a7%d9%84%d9%85%d9%88%d8%a7%d8%b3%d9%85/" to "مسلسل The 100 جميع المواسم",
        "arc:category/%d9%85%d8%b3%d9%84%d8%b3%d9%84-vikings-%d8%ac%d9%85%d9%8a%d8%b9-%d8%a7%d9%84%d9%85%d9%88%d8%a7%d8%b3%d9%85/" to "مسلسل Vikings جميع المواسم",
        "arc:category/movies/%d8%a3%d9%81%d9%84%d8%a7%d9%85-%d9%83%d9%88%d8%b1%d9%8a/" to "أفلام كوري",
        "arc:category/kids/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%a7%d9%86%d9%85%d9%8a/" to "افلام انمي",
        "arc:category/%d9%82%d8%a7%d8%aa%d9%84-%d8%a7%d9%84%d8%b4%d9%8a%d8%a7%d8%b7%d9%8a%d9%86-%d9%85%d8%aa%d8%b1%d8%ac%d9%85/" to "قاتل الشياطين مترجم",
        "arc:category/%d9%85%d8%b3%d9%84%d8%b3%d9%84-superman-and-lois-%d8%ac%d9%85%d9%8a%d8%b9-%d8%a7%d9%84%d9%85%d9%88%d8%a7%d8%b3%d9%85/" to "مسلسل Superman and Lois جميع المواسم",
        "arc:category/boruto-naruto-next-generations-%d9%85%d8%aa%d8%b1%d8%ac%d9%85/" to "Boruto Naruto Next Generations مترجم",
        "arc:category/movies/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%b9%d8%b1%d8%a8%d9%8a%d8%a9-2022/" to "افلام عربية 2022",
        "arc:category/movies/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%aa%d8%b1%d9%83%d9%8a%d8%a9/" to "افلام تركية",
        "arc:category/%d9%85%d8%b3%d9%84%d8%b3%d9%84-spartacus-%d8%ac%d9%85%d9%8a%d8%b9-%d8%a7%d9%84%d9%85%d9%88%d8%a7%d8%b3%d9%85/" to "مسلسل Spartacus جميع المواسم",
        "arc:category/movies/%d8%a3%d9%81%d9%84%d8%a7%d9%85-%d9%8a%d8%a7%d8%a8%d8%a7%d9%86%d9%8a/" to "أفلام ياباني",
        "arc:category/series/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d8%b5%d9%8a%d9%86%d9%8a/" to "مسلسلات صيني",
        "arc:category/movies/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%a7%d8%ac%d9%86%d8%a8%d9%8a%d8%a9-2023/" to "افلام اجنبية 2023",
        "arc:category/%d8%a7%d9%81%d9%84%d8%a7%d9%85-%d8%b9%d8%b1%d8%a8%d9%8a%d8%a9-2025/" to "افلام عربية 2025",
        "arc:category/%d9%85%d8%b3%d9%84%d8%b3%d9%84-tulsa-king-%d8%ac%d9%85%d9%8a%d8%b9-%d8%a7%d9%84%d9%85%d9%88%d8%a7%d8%b3%d9%85/" to "مسلسل Tulsa King جميع المواسم",
        "arc:category/series/%d9%85%d8%b3%d9%84%d8%b3%d9%84%d8%a7%d8%aa-%d9%83%d9%88%d8%b1%d9%8a/" to "مسلسلات كوري",
        "arc:category/%d9%85%d8%b3%d9%84%d8%b3%d9%84-silo-%d8%ac%d9%85%d9%8a%d8%b9-%d8%a7%d9%84%d9%85%d9%88%d8%a7%d8%b3%d9%85/" to "مسلسل Silo جميع المواسم",
        "arc:category/dragon-ball-%d9%85%d8%aa%d8%b1%d8%ac%d9%85/" to "Dragon Ball مترجم",
        "arc:category/kids/%d8%a7%d9%84%d8%a3%d9%88%d9%86%d8%a7/" to "الأونا",
        "arc:genre/%D8%AF%D8%B1%D8%A7%D9%85%D8%A7/" to "دراما",
        "arc:genre/%D8%A7%D9%83%D8%B4%D9%86/" to "اكشن",
        "arc:genre/%D9%83%D9%88%D9%85%D9%8A%D8%AF%D9%8A/" to "كوميدي",
        "arc:genre/%D8%AC%D8%B1%D9%8A%D9%85%D8%A9/" to "جريمة",
        "arc:genre/%D8%A7%D8%AB%D8%A7%D8%B1%D8%A9/" to "اثارة",
        "arc:genre/%D8%B1%D9%88%D9%85%D8%A7%D9%86%D8%B3%D9%8A/" to "رومانسي",
        "arc:genre/%D8%BA%D9%85%D9%88%D8%B6/" to "غموض",
        "arc:genre/%D8%B1%D8%B9%D8%A8/" to "رعب",
        "arc:genre/%D9%85%D8%BA%D8%A7%D9%85%D8%B1%D8%A9/" to "مغامرة",
        "arc:genre/%D8%B9%D8%A7%D8%A6%D9%84%D9%8A/" to "عائلي",
        "arc:genre/%D9%81%D8%A7%D9%86%D8%AA%D8%A7%D8%B2%D9%8A%D8%A7/" to "فانتازيا",
        "arc:genre/%D8%AA%D8%A7%D8%B1%D9%8A%D8%AE%D9%8A/" to "تاريخي",
        "arc:genre/%D8%A7%D9%86%D9%8A%D9%85%D9%8A%D8%B4%D9%86/" to "انيميشن",
        "arc:genre/%D9%88%D8%AB%D8%A7%D8%A6%D9%82%D9%8A/" to "وثائقي",
        "arc:genre/%D8%AD%D8%B1%D8%A8%D9%8A/" to "حربي",
        "arc:genre/%D8%AE%D9%8A%D8%A7%D9%84/" to "خيال",
        "arc:genre/%D8%AE%D9%8A%D8%A7%D9%84-%D8%B9%D9%84%D9%85%D9%8A/" to "خيال علمي",
        "arc:genre/%D9%85%D8%AF%D8%A8%D9%84%D8%AC/" to "مدبلج",
        "arc:genre/netflix/" to "NETFLIX",
        "arc:genre/%D8%B3%D9%8A%D8%B1%D8%A9-%D8%B0%D8%A7%D8%AA%D9%8A%D8%A9/" to "سيرة ذاتية",
        "arc:genre/%D8%B4%D9%88%D9%86%D9%8A%D9%86/" to "شونين",
        "arc:genre/%D8%B1%D9%85%D8%B6%D8%A7%D9%86/" to "رمضان",
        "arc:genre/%D8%B3%D9%8A%D9%86%D9%8A%D9%86/" to "سينين",
        "arc:genre/%D9%85%D9%88%D8%B3%D9%8A%D9%82%D9%8A/" to "موسيقي",
        "arc:genre/%D8%B1%D9%8A%D8%A7%D8%B6%D9%8A/" to "رياضي",
        "arc:genre/%D8%AE%D8%A7%D8%B1%D9%82-%D9%84%D9%84%D8%B7%D8%A8%D9%8A%D8%B9%D8%A9/" to "خارق للطبيعة",
        "arc:genre/%D8%B3%D8%A7%D9%85%D9%88%D8%B1%D8%A7%D9%8A/" to "ساموراي",
        "arc:genre/%D9%82%D8%B5%D9%8A%D8%B1/" to "قصير",
        "arc:genre/%D9%81%D9%86%D9%88%D9%86-%D9%82%D8%AA%D8%A7%D9%84%D9%8A%D8%A9/" to "فنون قتالية",
        "arc:genre/%D8%A7%D9%84%D8%B3%D9%81%D8%B1-%D8%B9%D8%A8%D8%B1-%D8%A7%D9%84%D8%B2%D9%85%D9%86/" to "السفر عبر الزمن",
        "arc:genre/%D8%AA%D8%B4%D9%88%D9%8A%D9%82/" to "تشويق",
        "arc:genre/%D8%BA%D8%B1%D8%A8%D9%8A/" to "غربي",
        "arc:genre/%D9%85%D8%B3%D8%A7%D8%A8%D9%82%D8%A7%D8%AA/" to "مسابقات",
        "arc:genre/%D8%AA%D8%B1%D9%81%D9%8A%D9%87%D9%8A/" to "ترفيهي",
        "arc:genre/stand-up/" to "Stand Up",
        "arc:genre/%D9%81%D9%8A%D9%84%D9%85-%D8%AA%D9%84%D9%81%D8%B2%D9%8A%D9%88%D9%86%D9%8A/" to "فيلم تلفزيوني",
        "arc:genre/%D8%A7%D8%B7%D9%81%D8%A7%D9%84/" to "اطفال",
        "arc:genre/%D9%81%D9%86%D9%8A/" to "فني",
        "arc:genre/%D8%A5%D8%B3%D9%8A%D9%83%D8%A7%D9%8A/" to "إسيكاي",
        "arc:genre/%D8%AF%D9%85%D9%88%D9%8A/" to "دموي",
        "arc:genre/%D8%B4%D8%B1%D9%8A%D8%AD%D8%A9-%D9%85%D9%86-%D8%A7%D9%84%D8%AD%D9%8A%D8%A7%D8%A9/" to "شريحة من الحياة",
        "arc:genre/%D9%85%D8%AF%D8%B1%D8%B3%D9%8A/" to "مدرسي",
        "arc:genre/%D8%B9%D8%B3%D9%83%D8%B1%D9%8A/" to "عسكري",
        "arc:genre/%D8%A3%D9%81%D9%84%D8%A7%D9%85-2026/" to "أفلام 2026",
        "arc:genre/%D9%86%D9%81%D8%B3%D9%8A/" to "نفسي",
        "arc:genre/%D8%B3%D8%A7%D8%AE%D8%B1/" to "ساخر",
        "arc:genre/%D9%85%D9%8A%D9%83%D8%A7/" to "ميكا",
        "arc:genre/%D8%AE%D9%8A%D8%A7%D9%84-%D8%B9%D9%84%D9%85%D9%8A-%D9%88%D9%81%D8%A7%D9%86%D8%AA%D8%A7%D8%B2%D9%8A%D8%A7/" to "خيال علمي وفانتازيا",
        "arc:genre/%D9%83%D8%B1%D8%AA%D9%88%D9%86/" to "كرتون",
        "arc:genre/%D8%A7%D9%86%D9%85%D9%8A/" to "انمي"
    )

    // ---------------------------------------------------------------
    // Title parsing
    // ---------------------------------------------------------------
    private data class EpInfo(val series: String, val season: Int, val episode: Int)

    private val seasonWords = mapOf(
        "الأول" to 1, "الاول" to 1, "الثاني" to 2, "الثالث" to 3,
        "الرابع" to 4, "الخامس" to 5, "السادس" to 6, "السابع" to 7,
        "الثامن" to 8, "التاسع" to 9, "العاشر" to 10,
        "الحادي عشر" to 11, "الثاني عشر" to 12
    )

    private fun cleanHtml(s: String): String =
        runCatching { Jsoup.parse(s).text() }.getOrDefault(s).trim()

    /** Strip «مشاهدة»/«مشاهده» (both spellings occur on the site). */
    private fun stripWatchPrefix(t: String): String {
        var s = t.trim()
        for (p in listOf("مشاهدة", "مشاهده")) {
            if (s.startsWith(p)) {
                s = s.removePrefix(p).trim()
                break
            }
        }
        return s
    }

    /** «مشاهده مسلسل X الموسم الثاني الحلقة 5 …» → (X, 2, 5).
     *  Anime form «مشاهده انمى X الحلقة 5 مدبلجة» → («انمي X», 1, 5):
     *  the انمي prefix stays in the display name, انمى folds to انمي. */
    private fun parseEpTitle(raw: String): EpInfo? {
        var t = stripWatchPrefix(cleanHtml(raw))
        if (t.startsWith("مسلسل")) t = t.removePrefix("مسلسل").trim()
        val epM = Regex("""الحلقة\s+(\d+)""").find(t) ?: return null
        val ep = epM.groupValues[1].toIntOrNull() ?: return null
        var season = 1
        val sM = Regex("""الموسم\s+(\d+|الحادي عشر|الثاني عشر|[^\s]+)""").find(t)
        if (sM != null) {
            val sv = sM.groupValues[1]
            season = sv.toIntOrNull() ?: seasonWords[sv] ?: 1
        }
        var series = t.substring(0, epM.range.first).trim()
        val sIdx = series.indexOf("الموسم")
        if (sIdx >= 0) series = series.substring(0, sIdx).trim()
        series = series.replace("انمى", "انمي")
            .replace(Regex("""\s+(مدبلجة|مدبلج|مترجمة|مترجم|كامل|HD)\s*$"""), "")
            .trim()
        return if (series.isBlank()) null else EpInfo(series, season, ep)
    }

    /** Dub/sub variant of a post title: "dub", "sub" or "". */
    private fun variantOf(title: String): String = when {
        title.contains("مدبلج") -> "dub"
        title.contains("مترجم") -> "sub"
        else -> ""
    }

    /** Grouping key: folds spelling variants (ى/ي, ة/ه, أإآ/ا) and
     *  drops watch/download/series/anime/variant filler words plus
     *  any «الموسم X» tail, so «تحميل مسلسل Dig الموسم الاول مترجم»,
     *  «انمي أفاتار أسطورة كورا مدبلج» and the parsed series name all
     *  reduce to the same key. */
    private fun normKey(s: String): String {
        var t = cleanHtml(s).lowercase(java.util.Locale.ROOT)
        t = t.replace('ى', 'ي').replace('ة', 'ه')
            .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')
            .replace("ـ", "")
        t = t.replace(Regex("""الموسم\s+\S+(\s+عشر)?"""), " ")
        t = t.replace(Regex("""[^\p{L}\p{N}]+"""), " ")
        val drop = setOf(
            "مشاهده", "تحميل", "مسلسل", "انمي", "فيلم",
            "مدبلج", "مدبلجه", "مترجم", "مترجمه", "كامل", "hd",
            "اون", "لاين", "يوتيوب", "الحلقه", "الجديده", "حلقه", "اليوم"
        )
        return t.split(" ")
            .filter { it.isNotBlank() && it !in drop }
            .joinToString(" ")
    }

    private fun cardDisplayName(rawTitle: String): Pair<String, Boolean> {
        val t = cleanHtml(rawTitle)
        val isSeries = t.contains("مسلسل") ||
            Regex("""الحلقة\s+\d+""").containsMatchIn(t)
        if (isSeries) {
            val info = parseEpTitle(t)
            if (info != null) return info.series to true
            return stripWatchPrefix(t) to true
        }
        return stripWatchPrefix(t)
            .removePrefix("فيلم").trim() to false
    }

    private fun toCard(rawTitle: String, url: String, poster: String?): SearchResponse? {
        if (url.isBlank()) return null
        // Series hub (/series/{slug}/) and collection
        // (/assemblies/{slug}/) cards open an episode list.
        val path = url.substringAfter(mainUrl, url)
        if (path.startsWith("/series/") || path.startsWith("/assemblies/")) {
            val display = cleanHtml(rawTitle).trim()
            if (display.isBlank()) return null
            return newTvSeriesSearchResponse(display, url) {
                this.posterUrl = poster
            }
        }
        val (display, isSeries) = cardDisplayName(rawTitle)
        if (display.isBlank()) return null
        return if (isSeries) {
            newTvSeriesSearchResponse(display, url) {
                this.posterUrl = poster
            }
        } else {
            newMovieSearchResponse(display, url) {
                this.posterUrl = poster
            }
        }
    }

    private fun dataCard(el: Element): SearchResponse? {
        val url = el.attr("data-url")
        val title = el.attr("data-title")
        val poster = el.attr("data-image").ifBlank { null }
        return toCard(title, url, poster)
    }

    /** One poster per series: episode posts collapse to one card,
     *  keyed by the normalized series name (spelling variants and
     *  dub/sub uploads of one show share the key). */
    private fun cardKey(card: SearchResponse): String =
        normKey(card.name) + "|" + card.type

    private fun dedupCards(cards: List<SearchResponse>): List<SearchResponse> {
        val seen = HashSet<String>()
        return cards.filter { seen.add(cardKey(it)) }
    }

    // ---------------------------------------------------------------
    // Home / listings
    // ---------------------------------------------------------------
    // Per-section sideways-scroll state: the next site page to fetch
    // and every card key already shown, so a poster never repeats
    // across pages and the scroll reaches the archive's real end.
    // Fetch-ahead: one call keeps fetching site pages until it holds
    // 10 fresh cards (max 4 site pages), because an episode-heavy
    // page can be all already-seen series. hasNext comes only from
    // the pagination next-page link.
    private class SectionState {
        var nextSitePage = 1
        val seen = HashSet<String>()
    }

    private val sectionStates = HashMap<String, SectionState>()

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        val data = request.data
        if (!data.startsWith("arc:")) {
            return newHomePageResponse(request.name, emptyList(), false)
        }
        val base = "$mainUrl/" + data.removePrefix("arc:")
        val state = synchronized(sectionStates) {
            if (page <= 1) {
                SectionState().also { sectionStates[data] = it }
            } else {
                sectionStates.getOrPut(data) {
                    SectionState().apply { nextSitePage = page }
                }
            }
        }
        val fresh = mutableListOf<SearchResponse>()
        var hasNext = false
        var fetches = 0
        try {
            while (fresh.size < 10 && fetches < 4) {
                val sitePage = state.nextSitePage
                val url = if (sitePage <= 1) base
                else base + "page/$sitePage/"
                val doc = app.get(url, headers = uaHeaders).document
                fetches++
                state.nextSitePage = sitePage + 1
                val cards = doc.select(".archive-card")
                    .mapNotNull { dataCard(it) }
                for (card in cards) {
                    if (state.seen.add(cardKey(card))) fresh += card
                }
                hasNext = cards.isNotEmpty() &&
                    doc.select("a[href*=/page/${sitePage + 1}/]")
                        .isNotEmpty()
                if (!hasNext) break
            }
        } catch (_: Exception) {
            // One dead/slow section must not take the home down.
            if (fresh.isEmpty()) {
                return newHomePageResponse(request.name, emptyList(), false)
            }
            hasNext = false
        }
        return newHomePageResponse(request.name, fresh, hasNext)
    }

    // ---------------------------------------------------------------
    // Search
    // ---------------------------------------------------------------
    override suspend fun search(query: String): List<SearchResponse> {
        val q = java.net.URLEncoder.encode(query, "UTF-8")
        val out = mutableListOf<SearchResponse>()
        runCatching {
            val doc = app.get("$mainUrl/?s=$q", headers = uaHeaders).document
            for (card in doc.select(".search-card")) {
                val a = card.selectFirst("a[href]") ?: continue
                val url = a.attr("href")
                val img = card.selectFirst("img")
                val poster = img?.attr("src")?.ifBlank { null }
                val title = card.selectFirst(".search-card-title")?.text()?.trim()
                    ?: img?.attr("alt")?.trim()
                    ?: a.attr("aria-label").trim()
                if (title.isNullOrBlank()) continue
                toCard(title, url, poster)?.let { out += it }
            }
        }
        if (out.isEmpty()) {
            // Fallback: wp-json search (titles/links only, no posters).
            runCatching {
                val text = app.get(
                    "$mainUrl/wp-json/wp/v2/posts?search=$q&per_page=30" +
                        "&_fields=title,link",
                    headers = uaHeaders
                ).text
                val arr = JSONArray(text)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val title = o.optJSONObject("title")?.optString("rendered").orEmpty()
                    val link = o.optString("link")
                    toCard(title, link, null)?.let { out += it }
                }
            }
        }
        return dedupCards(out)
    }
    private suspend fun wpJson(path: String): String? = runCatching {
        app.get("$mainUrl/wp-json/wp/v2/$path", headers = uaHeaders).text
    }.getOrNull()

    // Trailer (v2, 2026-11-14, user-tested): a trailer button on
    // every detail page, from a free YouTube search. Desktop UA is
    // REQUIRED — the mobile search page returns no parseable
    // results. The setter wants a MutableList. v2 sanitizes the
    // title to a trailer NAME, searches Latin first then Arabic,
    // and only accepts a result whose normalized title contains
    // the name AND a trailer word. No match = no trailer (better
    // than a wrong one). Digits-only guard: a Latin candidate is
    // valid only if it contains at least one [A-Za-z] letter — an
    // Arabic-only title leaves only digits behind ("2 - 1").
    private val trailerHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36",
        "Accept-Language" to "en-US,en;q=0.9"
    )

    private fun latinTitleCandidates(title: String): List<String> {
        var t = title.replace(Regex("""[\u0600-\u06FF]+"""), " ")
        t = t.replace(Regex("""(?i)\b(mtarjm|mudblj|online|web-dl|bluray|hd|hdts|hdcam|webdl)\b"""), " ")
        t = t.replace(Regex("""[^A-Za-z0-9 :'\-!.,]+"""), " ")
        t = t.replace(Regex("""\s+"""), " ").trim()
        t = t.replace(Regex("""\s+(19|20)\d\d\s*$"""), "").trim()
        if (t.isBlank()) return emptyList()
        val out = mutableListOf(t)
        Regex("""\s+\d{1,2}$""").find(t)?.let {
            val stripped = t.substring(0, it.range.first).trim()
            if (stripped.isNotBlank()) out += stripped
        }
        return out
    }


    // v4 (2026-11-15, user order): trailers in the ORIGINAL language
    // only — dubbed/localized variants (French/Polish/Russian/...) are
    // skipped. v3 rules still hold: an Arabic-only title gets the poster
    // only — no YouTube query at all; Latin candidates only, valid only
    // if they contain at least one [A-Za-z] letter. The pick prefers the
    // exact "official trailer" first, then any trailer/teaser/PV — and
    // rejects titles carrying dub markers or non-Latin script (Cyrillic/
    // Arabic/CJK), which are dubs or localized re-uploads, never the
    // original. No match = no trailer button.

    private suspend fun trailerFor(
        title: String,
        isSeries: Boolean = false,
        acceptPv: Boolean = false
    ): MutableList<TrailerData> {
        return try {
            val year = Regex("""(19|20)\d\d""").find(title)?.value
            val latins = latinTitleCandidates(title)
                .filter { cand -> cand.any { it in 'A'..'Z' || it in 'a'..'z' } }
            if (latins.isEmpty()) return mutableListOf()
            val queries = ArrayList<String>()
            for (cand in latins) {
                queries += if (isSeries) "$cand official trailer"
                else listOfNotNull(cand, year, "official trailer").joinToString(" ")
            }
            for (q in queries) {
                val id = youtubeTrailerId(q, latins, acceptPv) ?: continue
                return mutableListOf(
                    TrailerData(
                        "https://www.youtube.com/watch?v=$id",
                        "https://www.youtube.com/",
                        false
                    )
                )
            }
            mutableListOf()
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    // v4 (2026-11-15): the pick skips dubbed/localized results
    // entirely (see isDubbedTitle / hasNonLatinScript below) and
    // prefers the exact "official trailer" in a first pass.
    private suspend fun youtubeTrailerId(
        query: String,
        names: List<String>,
        acceptPv: Boolean = false
    ): String? {
        return try {
            val url = "https://www.youtube.com/results?search_query=" +
                java.net.URLEncoder.encode(query, "UTF-8")
            val html = app.get(url, headers = trailerHeaders).text
            if (html.isBlank()) return null
            val idRe = Regex(""""videoId":"([A-Za-z0-9_-]{11})"""")
            val runsRe =
                Regex(""""title":\{"runs":\[\{"text":"([^"]{3,120})"""")
            val simpleRe =
                Regex(""""title":\{"simpleText":"([^"]{3,120})"""")
            val lcNames = names.map { it.lowercase(java.util.Locale.ROOT) }
                .filter { it.length >= 3 }
            if (lcNames.isEmpty()) return null
            // Dub / localized markers: a result title carrying one of
            // these is a dubbed or localized re-upload, never the
            // original-language trailer. "dub" is a WHOLE WORD only
            // (word-boundary regex) and "dubbed" is listed separately,
            // so words like "club" or "Dubai" can never match.
            // "doblado"/"doppiato" = dubbed in Spanish/Italian;
            // "vostfr" = French-subtitled version; "oficial"/
            // "legendado" = Portuguese localized title.
            val dubbedMarks = listOf(
                "dubbed", "dubs", "doublé", "doublage", "dublado",
                "dublagem", "dublat", "doblado", "doppiato", "zwiastun",
                "bande-annonce", "bande annonce", "trailer officiel",
                "officiel", "oficial", "polski", "français", "francais",
                "russian", "русский", "трейлер", "дубляж", "озвучка",
                "hindi", "tamil", "telugu", "español", "italiano",
                "deutsch", "português", "türkçe", "legendado", "vostfr",
                "in french", "in polish", "in russian"
            )
            val dubWordRe = Regex("""\bdub\b""")
            val isDubbedTitle = { t: String ->
                val lt = t.lowercase(java.util.Locale.ROOT)
                dubWordRe.containsMatchIn(lt) ||
                    dubbedMarks.any { lt.contains(it) }
            }
            // Non-Latin script in the title = a dub or a localized
            // re-title, never the original (original-language titles
            // for our Latin-named films are Latin-script).
            val hasNonLatinScript = { t: String ->
                t.any { c ->
                    (c in '\u0400'..'\u052F') || (c in '\u0600'..'\u06FF') ||
                    (c in '\u4E00'..'\u9FFF') || (c in '\u3040'..'\u30FF') ||
                    (c in '\u0590'..'\u05FF')
                }
            }
            val seen = HashSet<String>()
            val cands = ArrayList<Pair<String, String>>()
            for (m in idRe.findAll(html)) {
                val id = m.groupValues[1]
                if (!seen.add(id)) continue
                val end = minOf(html.length, m.range.last + 1200)
                val window = html.substring(m.range.last, end)
                val t = runsRe.find(window)?.groupValues?.get(1)
                    ?: simpleRe.find(window)?.groupValues?.get(1)
                    ?: continue
                val lt = t.lowercase(java.util.Locale.ROOT)
                if (lcNames.none { lt.contains(it) }) continue
                if (isDubbedTitle(t)) continue
                if (hasNonLatinScript(t)) continue
                cands += id to t
            }
            // Pass 1: the exact "official trailer" first.
            for ((id, t) in cands) {
                if (t.lowercase(java.util.Locale.ROOT)
                    .contains("official trailer")) return id
            }
            // Pass 2: any trailer / teaser / PV.
            for ((id, t) in cands) {
                val lt = t.lowercase(java.util.Locale.ROOT)
                if (lt.contains("trailer") || lt.contains("teaser") ||
                    (acceptPv && t.contains("PV"))) return id
            }
            null
        } catch (_: Exception) {
            null
        }
    }


    // ---------------------------------------------------------------
    // Load (movie / series page)
    // ---------------------------------------------------------------
    /** Series hub card (/series/{slug}/, mosalsalat sections): the
     *  hub page itself lists only a couple of episode posts among
     *  sidebar cards, so delegate to a matching episode post — the
     *  proven tag-core + search-merge grouping builds the full list. */
    private suspend fun loadSeriesHub(url: String): LoadResponse {
        var name = "MovizLand"
        var poster: String? = null
        var plot: String? = null
        var episodeUrl: String? = null
        runCatching {
            val doc = app.get(url, headers = uaHeaders).document
            poster = doc.selectFirst("meta[property=og:image]")
                ?.attr("content")?.ifBlank { null }
            plot = doc.selectFirst("meta[property=og:description]")
                ?.attr("content")?.ifBlank { null }
            val ogTitle = doc.selectFirst("meta[property=og:title]")
                ?.attr("content")?.let { cleanHtml(it) }.orEmpty()
            if (ogTitle.isNotBlank()) {
                // «مسلسل اشرف تيك مترجم كامل جميع الحلقات | موفيز لاند»
                name = stripWatchPrefix(
                    ogTitle.substringBefore("|")
                        .replace(
                            Regex(
                                """\s+(مترجم|مدبلج|كامل|كاملة|جميع الحلقات|HD)+\s*$"""
                            ), ""
                        ).trim()
                )
            }
            val key = normKey(name)
            if (key.isNotBlank()) {
                for (el in doc.select(".archive-card")) {
                    val cardUrl = el.attr("data-url")
                    val cardTitle = el.attr("data-title")
                    if (cardUrl.isBlank() || cardTitle.isBlank()) continue
                    val inf = parseEpTitle(cardTitle) ?: continue
                    val epKey = normKey(inf.series)
                    if (epKey == key ||
                        (key.length >= 3 && epKey.contains(key)) ||
                        (epKey.length >= 3 && key.contains(epKey))
                    ) {
                        episodeUrl = cardUrl
                        break
                    }
                }
            }
        }
        episodeUrl?.let { return load(it) }
        // Fallback: wp-json search for an episode post of this series.
        val key = normKey(name)
        if (key.isNotBlank()) {
            val searchName = name.removePrefix("مسلسل").trim()
                .ifBlank { name }
            val q = java.net.URLEncoder.encode(searchName, "UTF-8")
            val text = wpJson(
                "posts?search=$q&per_page=30&_fields=link,title"
            )
            runCatching {
                val arr = JSONArray(text ?: "[]")
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val title = o.optJSONObject("title")
                        ?.optString("rendered").orEmpty()
                    val inf = parseEpTitle(title) ?: continue
                    val epKey = normKey(inf.series)
                    if (epKey == key ||
                        (key.length >= 3 && epKey.contains(key)) ||
                        (epKey.length >= 3 && key.contains(epKey))
                    ) {
                        return load(o.optString("link"))
                    }
                }
            }
        }
        return newTvSeriesLoadResponse(
            name, url, TvType.TvSeries, emptyList()
        ) {
            this.posterUrl = poster
            this.backgroundPosterUrl = poster
            this.plot = plot
        }
    }

    /** Collection card (/assemblies/{slug}/, سلاسل الأفلام): the
     *  assembly paginates its episode/film posts (Bleach: 14 pages).
     *  Collect them all (cap 25 pages) as one episode list, sorted
     *  by (season, episode) when titles parse, else page order. */
    private suspend fun loadAssembly(url: String): LoadResponse {
        val base = url.trimEnd('/') + "/"
        var name = "MovizLand"
        var poster: String? = null
        var plot: String? = null
        data class AsmPost(
            val link: String,
            val title: String,
            val season: Int,
            val episode: Int,
            val variant: String,
            val idx: Int
        )
        val posts = mutableListOf<AsmPost>()
        val seenLinks = HashSet<String>()
        var idx = 0
        for (p in 1..25) {
            val pageUrl = if (p <= 1) base else base + "page/$p/"
            val doc = runCatching {
                app.get(pageUrl, headers = uaHeaders).document
            }.getOrNull() ?: break
            if (p == 1) {
                poster = doc.selectFirst("meta[property=og:image]")
                    ?.attr("content")?.ifBlank { null }
                plot = doc.selectFirst("meta[property=og:description]")
                    ?.attr("content")?.ifBlank { null }
                val ogTitle = doc.selectFirst("meta[property=og:title]")
                    ?.attr("content")?.let { cleanHtml(it) }.orEmpty()
                if (ogTitle.isNotBlank()) {
                    // «سلسلة افلام بليتش Bleach كاملة مترجمة | موفيز لاند»
                    name = ogTitle.substringBefore("|")
                        .replace(Regex("""\s*الحلقة\s*$"""), "")
                        .replace(
                            Regex(
                                """\s+(كاملة|كامل|مترجمة|مترجم|مدبلجة|مدبلج|HD)+\s*$"""
                            ), ""
                        ).trim().ifBlank { ogTitle }
                }
            }
            var cardsHere = 0
            for (el in doc.select(".archive-card")) {
                val cardUrl = el.attr("data-url")
                val cardTitle = el.attr("data-title")
                if (cardUrl.isBlank() || cardTitle.isBlank()) continue
                if (!seenLinks.add(cardUrl)) continue
                cardsHere++
                val inf = parseEpTitle(cardTitle)
                posts += AsmPost(
                    cardUrl, cleanHtml(cardTitle),
                    inf?.season ?: 0, inf?.episode ?: 0,
                    variantOf(cardTitle), idx++
                )
            }
            val hasNext = cardsHere > 0 &&
                doc.select("a[href*=/page/${p + 1}/]").isNotEmpty()
            if (!hasNext) break
        }
        val parsed = posts.filter { it.episode > 0 }
        val episodes = if (parsed.size >= posts.size / 2 && parsed.isNotEmpty()) {
            val seenEp = HashSet<Triple<Int, Int, String>>()
            val unique = parsed.filter {
                seenEp.add(Triple(it.season, it.episode, it.variant))
            }.sortedWith(
                compareBy({ it.season }, { it.episode }, { it.idx })
            )
            val multiSeason = unique.map { it.season }.distinct().size > 1
            val variantCounts = unique
                .groupingBy { it.season to it.episode }.eachCount()
            unique.map { ep ->
                newEpisode(ep.link) {
                    val baseName = if (multiSeason) {
                        "الموسم ${ep.season} — الحلقة ${ep.episode}"
                    } else {
                        "الحلقة ${ep.episode}"
                    }
                    this.name = if (
                        (variantCounts[ep.season to ep.episode] ?: 0) > 1
                    ) {
                        when (ep.variant) {
                            "dub" -> "$baseName (مدبلجة)"
                            "sub" -> "$baseName (مترجمة)"
                            else -> baseName
                        }
                    } else baseName
                    this.season = ep.season
                    this.episode = ep.episode
                }
            }
        } else {
            posts.mapIndexed { i, post ->
                newEpisode(post.link) {
                    this.name = cardDisplayName(post.title).first
                        .ifBlank { post.title }
                    this.season = 1
                    this.episode = i + 1
                }
            }
        }
        return newTvSeriesLoadResponse(
            name, url, TvType.TvSeries, episodes
        ) {
            this.posterUrl = poster
            this.backgroundPosterUrl = poster
            this.plot = plot
            this.trailers = trailerFor(
                name, isSeries = true, acceptPv = false
            )
        }
    }

    override suspend fun load(url: String): LoadResponse {
        val path = url.substringAfter(mainUrl, url)
        if (path.startsWith("/series/")) return loadSeriesHub(url)
        if (path.startsWith("/assemblies/")) return loadAssembly(url)
        val slug = url.trimEnd('/').substringAfterLast('/')
        var poster: String? = null
        var plot: String? = null
        var pageTitle: String? = null
        runCatching {
            val doc = app.get(url, headers = uaHeaders).document
            poster = doc.selectFirst("meta[property=og:image]")
                ?.attr("content")?.ifBlank { null }
            plot = doc.selectFirst("meta[property=og:description]")
                ?.attr("content")?.ifBlank { null }
            pageTitle = doc.selectFirst("meta[property=og:title]")
                ?.attr("content")
        }

        val postText = wpJson("posts?slug=$slug&_fields=id,title,tags,excerpt")
        val post = postText?.let {
            runCatching { JSONArray(it).optJSONObject(0) }.getOrNull()
        }
        val rawTitle = post?.optJSONObject("title")
            ?.optString("rendered")?.takeIf { it.isNotBlank() }
            ?: pageTitle ?: "MovizLand"
        if (plot.isNullOrBlank()) {
            plot = post?.optJSONObject("excerpt")
                ?.optString("rendered")?.let { cleanHtml(it) }
                ?.ifBlank { null }
        }

        val info = parseEpTitle(rawTitle)
        if (info != null) {
            val key = normKey(info.series)
            // Series tag: normalized tag core must match the series
            // key («تحميل مسلسل X الموسم الاول مترجم», «انمي X مدبلج»,
            // «مشاهدة انمي X مدبلج» all reduce to the series key).
            // The max-count matching tag wins; exact core beats a
            // containing core.
            var bestTagId = 0
            var bestCount = -1
            var bestExact = false
            val tagIds = mutableListOf<Int>()
            post?.optJSONArray("tags")?.let { arr ->
                for (i in 0 until arr.length()) tagIds += arr.optInt(i)
            }
            if (tagIds.isNotEmpty() && key.isNotBlank()) {
                val tagsText = wpJson(
                    "tags?include=${tagIds.joinToString(",")}" +
                        "&per_page=100&_fields=id,name,count"
                )
                runCatching {
                    val arr = JSONArray(tagsText ?: "[]")
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val core = normKey(o.optString("name"))
                        if (core.isBlank()) continue
                        val exact = core == key
                        val contains = key.length >= 3 &&
                            (core.contains(key) || key.contains(core))
                        if (!exact && !contains) continue
                        val count = o.optInt("count")
                        val better = when {
                            exact && !bestExact -> true
                            exact == bestExact && count > bestCount -> true
                            else -> false
                        }
                        if (better) {
                            bestTagId = o.optInt("id")
                            bestCount = count
                            bestExact = exact
                        }
                    }
                }
            }

            // Collect episode posts: series tag first, then a
            // wp-json search merge for sibling seasons/records the
            // tag does not cover (per-season tags, variant records).
            data class EpPost(
                val link: String,
                val season: Int,
                val episode: Int,
                val variant: String
            )
            val byLink = LinkedHashMap<String, EpPost>()
            fun addPosts(text: String?) {
                val arr = text?.let {
                    runCatching { JSONArray(it) }.getOrNull()
                } ?: return
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val link = o.optString("link")
                    val title = o.optJSONObject("title")
                        ?.optString("rendered").orEmpty()
                    if (link.isBlank() || byLink.containsKey(link)) continue
                    val inf = parseEpTitle(title) ?: continue
                    if (normKey(inf.series) != key) continue
                    byLink[link] = EpPost(
                        link, inf.season, inf.episode, variantOf(title)
                    )
                }
            }
            if (bestTagId > 0) {
                for (p in 1..12) {
                    val text = wpJson(
                        "posts?tags=$bestTagId&per_page=100&page=$p" +
                            "&_fields=link,title"
                    ) ?: break
                    val arr = runCatching { JSONArray(text) }.getOrNull()
                    if (arr == null || arr.length() == 0) break
                    addPosts(text)
                    if (arr.length() < 100) break
                }
            }
            val searchName = info.series
                .removePrefix("انمي").trim()
                .removePrefix("مسلسل").trim()
                .ifBlank { info.series }
            val q = java.net.URLEncoder.encode(searchName, "UTF-8")
            for (p in 1..3) {
                val text = wpJson(
                    "posts?search=$q&per_page=100&page=$p&_fields=link,title"
                ) ?: break
                val arr = runCatching { JSONArray(text) }.getOrNull()
                if (arr == null || arr.length() == 0) break
                addPosts(text)
                if (arr.length() < 100) break
            }

            if (byLink.isNotEmpty() && (bestTagId > 0 || byLink.size >= 2)) {
                // Dedup duplicate uploads; dubbed + subtitled
                // variants of one episode both survive.
                val seenEp = HashSet<Triple<Int, Int, String>>()
                val unique = byLink.values.filter {
                    seenEp.add(Triple(it.season, it.episode, it.variant))
                }
                val sorted = unique.sortedWith(
                    compareBy({ it.season }, { it.episode }, { it.variant })
                )
                val multiSeason = sorted.map { it.season }.distinct().size > 1
                val variantCounts = sorted
                    .groupingBy { it.season to it.episode }.eachCount()
                val episodes = sorted.map { ep ->
                    newEpisode(ep.link) {
                        val base = if (multiSeason) {
                            "الموسم ${ep.season} — الحلقة ${ep.episode}"
                        } else {
                            "الحلقة ${ep.episode}"
                        }
                        this.name = if (
                            (variantCounts[ep.season to ep.episode] ?: 0) > 1
                        ) {
                            when (ep.variant) {
                                "dub" -> "$base (مدبلجة)"
                                "sub" -> "$base (مترجمة)"
                                else -> base
                            }
                        } else base
                        this.season = ep.season
                        this.episode = ep.episode
                    }
                }
                return newTvSeriesLoadResponse(
                    info.series, url, TvType.TvSeries, episodes
                ) {
                    this.posterUrl = poster
                    this.backgroundPosterUrl = poster
                    this.plot = plot
                    this.trailers = trailerFor(
                        info.series, isSeries = true, acceptPv = false
                    )
                }
            }
        }

        val (display, _) = cardDisplayName(rawTitle)
        return newMovieLoadResponse(display, url, TvType.Movie, url) {
            this.posterUrl = poster
            this.backgroundPosterUrl = poster
            this.plot = plot
            this.trailers = trailerFor(display, isSeries = false, acceptPv = false)
        }
    }

    // ---------------------------------------------------------------
    // Playback
    // ---------------------------------------------------------------
    // Host classes where phone-side dig is proven live (2026-12-29
    // census): ranked first. Every server is dug first; loadExtractor
    // is the fallback for JS-shell / obfuscated hosts (voe, hgcloud,
    // bysesukior, playmogo, vk).
    private val digFirstHosts = listOf(
        "1vid", "vidspeed", "vidoba", "anafast", "mp4plus",
        "uqload", "vidmoly", "mixdrop", "ok.ru", "mp4upload"
    )

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val t0 = System.currentTimeMillis()
        val watchUrl = data.trimEnd('/') + "/watch/"
        val doc = runCatching {
            app.get(watchUrl, headers = uaHeaders).document
        }.getOrNull()
        if (doc == null) {
            emitDebug(
                listOf("Moviz v8", "watch-fail"), callback
            )
            return true
        }
        val embeds = LinkedHashMap<String, String>()
        for (card in doc.select(".server-card")) {
            val src = card.attr("data-src")
            if (src.startsWith("http") && !embeds.containsKey(src)) {
                embeds[src] = card.attr("aria-label")
                    .removePrefix("تشغيل").trim()
                    .ifBlank { hostOf(src) }
            }
        }
        if (embeds.isEmpty()) {
            // Markup insurance: iframes / data-embed-url shapes.
            for (el in doc.select("iframe[src], [data-embed-url]")) {
                val src = el.attr("src").ifBlank { el.attr("data-embed-url") }
                if (src.startsWith("http") && !embeds.containsKey(src)) {
                    embeds[src] = hostOf(src)
                }
            }
        }
        val ranked = embeds.entries.sortedBy { (src, _) ->
            val host = hostOf(src)
            val idx = digFirstHosts.indexOfFirst { host.contains(it) }
            if (idx >= 0) idx else digFirstHosts.size
        }
        var emitted = 0
        var extCount = 0
        var digCount = 0
        var upCount = 0
        var skipped = 0
        // Per-host outcome trail for the DEBUG line, aggregated:
        // upbom:ok6, playmogo:cf403/ext0x3, 1vid:ok1, voe:empty/ext0.
        val trail = LinkedHashMap<String, Int>()
        fun note(host: String, outcome: String) {
            val short = host.removePrefix("www.").substringBefore(".")
                .ifBlank { "?" }
            val key = "$short:$outcome"
            trail[key] = (trail[key] ?: 0) + 1
        }
        val counting: (ExtractorLink) -> Unit = { link ->
            emitted++
            callback(link)
        }
        for ((src, label) in ranked) {
            val elapsed = System.currentTimeMillis() - t0
            if (emitted >= 10 || elapsed > 35_000) {
                skipped++
                note(hostOf(src), "skip")
                continue
            }
            val host = hostOf(src)
            if (host.contains("upbom")) {
                val (directs, why) = digUpbom(src, watchUrl)
                for (d in directs) {
                    emitDirect(d.first, d.second, src, counting)
                    upCount++
                }
                note(host, if (directs.isEmpty()) why else "ok${directs.size}")
                continue
            }
            val (directs, why) = digAllForDirects(src, watchUrl)
            if (directs.isNotEmpty()) {
                for (d in directs) {
                    emitDirect(label, d, src, counting)
                    digCount++
                }
                note(host, "ok${directs.size}")
                continue
            }
            val before = emitted
            runCatching {
                loadExtractor(src, watchUrl, subtitleCallback, counting)
            }
            val extHere = emitted - before
            extCount += extHere
            note(host, "$why/ext$extHere")
        }
        val secs = (System.currentTimeMillis() - t0) / 1000
        val trailText = trail.entries.joinToString(",") { (k, n) ->
            if (n > 1) "${k}x$n" else k
        }
        emitDebug(
            listOf(
                "Moviz v8", "srv=${embeds.size}", "ext=$extCount",
                "dig=$digCount", "up=$upCount", "skip=$skipped",
                "t=${secs}s", "h=$trailText"
            ),
            callback
        )
        return true
    }

    /** upbom embed page lists direct mp4s (per quality) in plain HTML
     *  on cdnNNN.upbom.cam, which 302-redirects to a dl365s.com node.
     *  Some dl365s nodes empty-reply every HTTPS request while plain
     *  HTTP serves the file (proven 2026-12-29, Fight Against Evil 3:
     *  https 6/6 connection-closed, http 6/6 206). The ?h= parameter
     *  is base64 of the final host, so emit http://<final-host>/...
     *  first and the https form after it, per quality descending. */
    private suspend fun digUpbom(
        embed: String,
        referer: String
    ): Pair<List<Pair<String, String>>, String> {
        val res = fetchTextA(embed, referer)
            ?: return emptyList<Pair<String, String>>() to "fail"
        if (res.code != 200) {
            return emptyList<Pair<String, String>>() to outcomeOf(res)
        }
        val byQuality = LinkedHashMap<String, Pair<String, String>>()
        val httpsAlt = LinkedHashMap<String, String>()
        Regex("""https?://[^"'\s<>]+\.mp4(?![A-Za-z0-9])[^"'\s<>]*""")
            .findAll(res.text).forEach { m ->
                val u = m.value.trimEnd('\\')
                val q = Regex("""(360|480|720|1080)p""").find(u)
                    ?.groupValues?.get(1) ?: "HD"
                if (byQuality.containsKey(q)) return@forEach
                var finalUrl = u
                val hParam = Regex("""[?&]h=([A-Za-z0-9+/=_-]+)""")
                    .find(u)?.groupValues?.get(1)
                if (!hParam.isNullOrBlank()) {
                    val finalHost = runCatching {
                        val padded = hParam +
                            "=".repeat((4 - hParam.length % 4) % 4)
                        String(
                            android.util.Base64.decode(
                                padded, android.util.Base64.DEFAULT
                            ),
                            Charsets.UTF_8
                        ).trim().lowercase()
                    }.getOrNull()
                    if (finalHost != null &&
                        Regex("""[a-z0-9.-]+\.[a-z]{2,}""")
                            .matches(finalHost)
                    ) {
                        val path = u.replace(
                            Regex("""^https?://[^/]+"""), ""
                        ).substringBefore("?")
                        finalUrl = "http://$finalHost$path"
                        httpsAlt[q] = "https://$finalHost$path"
                    }
                }
                byQuality[q] = "موفيز لاند ${q}p" to finalUrl
            }
        val sorted = byQuality.entries.sortedByDescending {
            it.key.toIntOrNull() ?: 0
        }
        val out = mutableListOf<Pair<String, String>>()
        for ((_, pair) in sorted) out += pair
        for ((q, pair) in sorted) {
            httpsAlt[q]?.let { out += (pair.first + " https") to it }
        }
        return out to if (out.isEmpty()) "empty" else "ok"
    }

    private data class FetchRes(val code: Int, val text: String)

    /** DEBUG outcome word for a failed embed fetch: cf403 when the
     *  body is a Cloudflare challenge, else httpNNN. */
    private fun outcomeOf(res: FetchRes): String =
        if (res.code == 403 && res.text.contains("Just a moment")) {
            "cf403"
        } else {
            "http${res.code}"
        }

    // ---------------------------------------------------------------
    // Dig machinery (packed-JS unpacker etc.)
    // ---------------------------------------------------------------
    private suspend fun fetchTextA(url: String, referer: String?): FetchRes? =
        runCatching {
            val h = LinkedHashMap<String, String>()
            h["User-Agent"] = browserUA
            h["Accept"] = "text/html,application/xhtml+xml,*/*;q=0.8"
            if (!referer.isNullOrBlank()) h["Referer"] = asciiSafe(referer)
            val resp = app.get(url, headers = h)
            FetchRes(resp.code, resp.text)
        }.getOrNull()

    private fun asciiSafe(url: String): String {
        if (url.all { it.code < 128 }) return url
        val sb = StringBuilder()
        for (b in url.toByteArray(Charsets.UTF_8)) {
            val v = b.toInt() and 0xFF
            val c = v.toChar()
            if (v < 128 && (c.isLetterOrDigit() || c in "-._~:/?#[]@!$&'()*+,;=%")) {
                sb.append(c)
            } else {
                sb.append('%').append(v.toString(16).uppercase().padStart(2, '0'))
            }
        }
        return sb.toString()
    }

    private fun hostOf(url: String): String =
        Regex("""^[a-z]+://([^/]+)""").find(url)?.groupValues?.get(1)
            ?.lowercase() ?: ""

    private fun unescapeSlashes(text: String): String {
        var t = text
        var guard = 0
        while (t.contains("\\/") && guard < 5) {
            t = t.replace("\\/", "/")
            guard++
        }
        return t
    }

    private fun extractAllDirects(text: String): List<String> {
        // Entity-unescape first: ok.ru hides its m3u8 inside
        // &quot;-escaped JSON; without this the regex emits junk.
        var clean = unescapeSlashes(text)
        clean = clean.replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
            .replace("\\u0026", "&")
        val out = LinkedHashSet<String>()
        fun add(u: String) {
            val t = u.trim().trimEnd('\\', '"', '\'')
            if (t.isBlank()) return
            if (t.contains("&quot;") || t.contains("&lt;") ||
                t.contains(" ")
            ) return
            if (!t.contains(".m3u8") && !t.contains(".mp4")) return
            out += t
        }
        Regex("""file\s*:\s*["'](https?://[^"']+)["']""").findAll(clean).forEach {
            add(it.groupValues[1])
        }
        Regex("""videoUrl\s*=\s*"(https?://[^"]+)"""").findAll(clean).forEach {
            add(it.groupValues[1])
        }
        // (?![A-Za-z0-9]) stops «www.mp4upload.com» matching as .mp4.
        Regex("""https?://[^\s"'<>\\]+\.m3u8(?![A-Za-z0-9])[^\s"'<>\\]*""")
            .findAll(clean).forEach { add(it.value) }
        Regex("""https?://[^\s"'<>\\]+\.mp4(?![A-Za-z0-9])[^\s"'<>\\]*""")
            .findAll(clean).forEach { add(it.value) }
        Regex("""["'](//[^\s"'<>\\]+\.(?:m3u8|mp4)(?![A-Za-z0-9])[^\s"'<>\\]*)["']""")
            .findAll(clean).forEach {
                add("https:" + it.groupValues[1])
            }
        return out.take(4)
    }

    private val packedRegex = Regex(
        """eval\(function\(p,a,c,k,e,d\)\{.*?\}\('(.+?)',(\d+),(\d+),'(.+?)'\.split\('\|'\)""",
        RegexOption.DOT_MATCHES_ALL
    )

    private fun unpackPackedJs(text: String): List<String> {
        val out = mutableListOf<String>()
        for (m in packedRegex.findAll(text)) {
            val payload = m.groupValues[1]
            val radix = m.groupValues[2].toIntOrNull() ?: continue
            val count = m.groupValues[3].toIntOrNull() ?: continue
            if (radix < 2 || radix > 36 || count <= 0 || count > 5000) continue
            val keywords = m.groupValues[4].split("|")
            val map = HashMap<String, String>()
            for (i in 0 until count) {
                val tok = i.toString(radix)
                val kw = keywords.getOrNull(i)
                map[tok] = if (kw.isNullOrEmpty()) tok else kw
            }
            out += Regex("""\b\w+\b""").replace(payload) { mr ->
                map[mr.value] ?: mr.value
            }
        }
        return out
    }

    /** Returns directs + outcome word for the DEBUG trail:
     *  ok / empty / cf403 / httpNNN / fail. */
    private suspend fun digAllForDirects(
        url: String,
        referer: String?
    ): Pair<List<String>, String> {
        val res = fetchTextA(url, referer)
            ?: return emptyList<String>() to "fail"
        if (res.code != 200) return emptyList<String>() to outcomeOf(res)
        val doc = res.text
        val out = LinkedHashSet<String>()
        out += extractAllDirects(doc)
        for (iframe in Regex("""<iframe[^>]+src\s*=\s*["']([^"']+)["']""")
            .findAll(doc)) {
            val src = iframe.groupValues[1]
            if (src.contains(".m3u8") || src.contains(".mp4")) out += src
        }
        if (out.isEmpty()) {
            for (unpacked in unpackPackedJs(doc)) {
                out += extractAllDirects(unpacked)
                if (out.isNotEmpty()) break
            }
        }
        if (out.isEmpty()) {
            // JS redirect shell (voe.sx → mirror domain).
            val redir = Regex(
                """window\.location(?:\.href)?\s*=\s*['"](https?://[^'"]+)['"]"""
            ).find(doc)?.groupValues?.get(1)
            if (!redir.isNullOrBlank()) {
                val inner = fetchTextA(redir, url)?.text
                if (inner != null) {
                    out += extractAllDirects(inner)
                    if (out.isEmpty()) {
                        for (unpacked in unpackPackedJs(inner)) {
                            out += extractAllDirects(unpacked)
                            if (out.isNotEmpty()) break
                        }
                    }
                }
            }
        }
        if (out.isEmpty()) {
            val src = Regex("""<iframe[^>]+src\s*=\s*["']([^"']+)["']""")
                .find(doc)?.groupValues?.get(1)
            if (!src.isNullOrBlank() && !src.startsWith("about:") &&
                (src.startsWith("http") || src.startsWith("//"))
            ) {
                val abs = if (src.startsWith("//")) "https:$src" else src
                val inner = fetchTextA(abs, url)?.text
                if (inner != null) {
                    out += extractAllDirects(inner)
                    if (out.isEmpty()) {
                        for (unpacked in unpackPackedJs(inner)) {
                            out += extractAllDirects(unpacked)
                            if (out.isNotEmpty()) break
                        }
                    }
                }
            }
        }
        val directs = out.take(3)
        return directs to if (directs.isEmpty()) "empty" else "ok"
    }

    private suspend fun emitDirect(
        label: String,
        directUrl: String,
        referer: String?,
        callback: (ExtractorLink) -> Unit
    ) {
        val isHls = directUrl.contains(".m3u8")
        val headers = LinkedHashMap<String, String>()
        if (!referer.isNullOrBlank()) headers["Referer"] = asciiSafe(referer)
        headers["User-Agent"] = browserUA
        val quality = Regex("""(360|480|720|1080)p""").find(directUrl)
            ?.groupValues?.get(1)?.toIntOrNull()
            ?: Qualities.Unknown.value
        runCatching {
            callback(
                newExtractorLink(
                    name,
                    label,
                    directUrl,
                    if (isHls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                ) {
                    this.referer = referer?.let { asciiSafe(it) } ?: ""
                    this.quality = quality
                    this.headers = headers
                }
            )
        }
    }

    /** DEBUG source: unroutable by law — never a playable test clip,
     *  because the player auto-advances to the next mirror. */
    private suspend fun emitDebug(
        diag: List<String>,
        callback: (ExtractorLink) -> Unit
    ) {
        runCatching {
            callback(
                newExtractorLink(
                    name,
                    "DEBUG " + diag.joinToString(" | "),
                    "https://127.0.0.1/movizland-debug.m3u8",
                    ExtractorLinkType.M3U8
                ) {
                    this.quality = Qualities.Unknown.value
                }
            )
        }
    }
}
