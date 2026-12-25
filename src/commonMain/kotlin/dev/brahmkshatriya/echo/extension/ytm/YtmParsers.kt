package dev.brahmkshatriya.echo.extension.ytm

import dev.brahmkshatriya.echo.models.Account
import dev.brahmkshatriya.echo.models.Album
import dev.brahmkshatriya.echo.models.Artist
import dev.brahmkshatriya.echo.models.FeedPage
import dev.brahmkshatriya.echo.models.FeedRef
import dev.brahmkshatriya.echo.models.ImageSource
import dev.brahmkshatriya.echo.models.ItemAction
import dev.brahmkshatriya.echo.models.Lyrics
import dev.brahmkshatriya.echo.models.MediaItem
import dev.brahmkshatriya.echo.models.PartialDate
import dev.brahmkshatriya.echo.models.Playlist
import dev.brahmkshatriya.echo.models.QuickSearchItem
import dev.brahmkshatriya.echo.models.StandardFeedItem
import dev.brahmkshatriya.echo.models.Streamable
import dev.brahmkshatriya.echo.models.Tab
import dev.brahmkshatriya.echo.models.Track
import dev.brahmkshatriya.echo.models.album
import dev.brahmkshatriya.echo.models.artist
import dev.brahmkshatriya.echo.models.playlist
import dev.brahmkshatriya.echo.models.toFeedPage
import dev.brahmkshatriya.echo.models.toImageSource
import dev.brahmkshatriya.echo.models.track
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

internal object YtmParsers {
    private val defaultTrackActions = setOf(ItemAction.Play, ItemAction.Radio, ItemAction.Share)
    private val defaultContainerActions = setOf(ItemAction.Play, ItemAction.Share)

    fun extractText(obj: JsonObject?): String? {
        if (obj == null) return null
        obj.str("simpleText")?.takeIf { it.isNotBlank() }?.let { return it }
        val runs = obj.arr("runs") ?: return null
        val joined = buildString {
            for (el in runs) {
                el.asObj()?.str("text")?.let(::append)
            }
        }
        return joined.takeIf { it.isNotBlank() }
    }

    fun extractRuns(obj: JsonObject?): List<JsonObject> =
        obj?.arr("runs")?.mapNotNull { it.asObj() }.orEmpty()

    fun extractBestThumbnail(container: JsonObject?): ImageSource.Url? {
        if (container == null) return null
        val thumbs = container.arr("thumbnails")
            ?: container.obj("musicThumbnailRenderer")?.obj("thumbnail")?.arr("thumbnails")
            ?: container.obj("thumbnail")?.obj("musicThumbnailRenderer")?.obj("thumbnail")?.arr("thumbnails")
            ?: container.obj("thumbnail")?.arr("thumbnails")
            ?: return null
        val best = thumbs.mapNotNull { it.asObj() }
            .maxByOrNull { (it.int("width") ?: 0) * (it.int("height") ?: 0) }
            ?: return null
        val rawUrl = best.str("url") ?: return null
        val url = if (rawUrl.startsWith("//")) "https:$rawUrl" else rawUrl
        return url.toImageSource()
    }

    fun parseDurationMs(text: String?): Long? {
        if (text.isNullOrBlank()) return null
        val parts = text.trim().split(":").mapNotNull { it.toLongOrNull() }
        if (parts.isEmpty() || parts.size > 3) return null
        var seconds = 0L
        for (p in parts) seconds = seconds * 60L + p
        return seconds * 1000L
    }

    fun extractContinuation(sectionList: JsonObject?): String? {
        if (sectionList == null) return null
        sectionList.arr("continuations")?.firstOrNull()?.asObj()
            ?.obj("nextContinuationData")?.str("continuation")
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }
        sectionList.arr("contents")?.lastOrNull()?.asObj()
            ?.obj("continuationItemRenderer")?.obj("continuationEndpoint")
            ?.obj("continuationCommand")?.str("token")
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }
        return null
    }

    fun extractBrowseTabs(root: JsonObject): List<Tab> {
        val headerChips = root.obj("contents")
            ?.obj("singleColumnBrowseResultsRenderer")
            ?.arr("tabs")?.firstOrNull()?.asObj()
            ?.obj("tabRenderer")?.obj("content")
            ?.obj("sectionListRenderer")?.obj("header")
            ?.obj("chipCloudRenderer")?.arr("chips")
            ?: return emptyList()

        return headerChips.mapNotNull { chipEl ->
            val chip = chipEl.asObj()?.obj("chipCloudChipRenderer") ?: return@mapNotNull null
            val title = extractText(chip.obj("text")) ?: return@mapNotNull null
            val browseEndpoint = chip.obj("navigationEndpoint")?.obj("browseEndpoint") ?: return@mapNotNull null
            val browseId = browseEndpoint.str("browseId") ?: "FEmusic_home"
            val params = browseEndpoint.str("params")
            val extras = buildMap {
                put("browseId", browseId)
                if (!params.isNullOrBlank()) put("params", params)
            }
            Tab(id = params ?: browseId, title = title, extras = extras)
        }
    }

    fun parseHomePage(root: JsonObject, isFirstPage: Boolean): FeedPage<StandardFeedItem> {
        val sectionList = root.obj("contents")
            ?.obj("singleColumnBrowseResultsRenderer")
            ?.arr("tabs")?.firstOrNull()?.asObj()
            ?.obj("tabRenderer")?.obj("content")
            ?.obj("sectionListRenderer")
            ?: root.obj("continuationContents")?.obj("sectionListContinuation")

        val items = parseSections(sectionList?.arr("contents"))
        val continuation = extractContinuation(sectionList)
        val tabs = if (isFirstPage) extractBrowseTabs(root).takeIf { it.isNotEmpty() } else null
        return items.toFeedPage(nextCursor = continuation, tabs = tabs)
    }

    fun parseSearchSuggestions(root: JsonObject): List<QuickSearchItem> {
        val contents = root.arr("contents") ?: return emptyList()
        val results = mutableListOf<QuickSearchItem>()
        for (sectionEl in contents) {
            val section = sectionEl.asObj()?.obj("searchSuggestionsSectionRenderer") ?: continue
            val items = section.arr("contents") ?: continue
            for (itemEl in items) {
                val obj = itemEl.asObj() ?: continue
                obj.obj("searchSuggestionRenderer")?.let { s ->
                    val query = extractText(s.obj("suggestion"))
                        ?: s.obj("navigationEndpoint")?.obj("searchEndpoint")?.str("query")
                    if (!query.isNullOrBlank()) results += QuickSearchItem.Query(query)
                }
                obj.obj("historySuggestionRenderer")?.let { s ->
                    val query = extractText(s.obj("suggestion"))
                        ?: s.obj("navigationEndpoint")?.obj("searchEndpoint")?.str("query")
                    if (!query.isNullOrBlank()) results += QuickSearchItem.Query(query, isHistory = true)
                }
                obj.obj("musicResponsiveListItemRenderer")?.let { m ->
                    parseResponsiveItem(m)?.let { results += QuickSearchItem.Media(it) }
                }
            }
        }
        return results
    }

    fun parseSearchPage(root: JsonObject): FeedPage<StandardFeedItem> {
        val sectionList = root.obj("contents")
            ?.obj("tabbedSearchResultsRenderer")
            ?.arr("tabs")?.firstOrNull()?.asObj()
            ?.obj("tabRenderer")?.obj("content")
            ?.obj("sectionListRenderer")
            ?: root.obj("continuationContents")?.obj("musicShelfContinuation")
            ?: root.obj("continuationContents")?.obj("sectionListContinuation")

        if (sectionList == null) return emptyList<StandardFeedItem>().toFeedPage()

        // If continuation was a musicShelfContinuation directly
        if (sectionList.containsKey("contents") && !sectionList.containsKey("header")) {
            val arr = sectionList.arr("contents")
            val first = arr?.firstOrNull()?.asObj()
            if (first != null && first.containsKey("musicResponsiveListItemRenderer")) {
                val mediaItems = arr.mapNotNull {
                    it.asObj()?.obj("musicResponsiveListItemRenderer")?.let(::parseResponsiveItem)
                        ?.let(StandardFeedItem::Media)
                }
                return mediaItems.toFeedPage(nextCursor = extractContinuation(sectionList))
            }
        }

        val items = parseSections(sectionList.arr("contents"))
        val continuation = extractContinuation(sectionList)
            ?: sectionList.arr("contents")?.mapNotNull { it.asObj()?.obj("musicShelfRenderer") }
                ?.firstNotNullOfOrNull { extractContinuation(it) }
        return items.toFeedPage(nextCursor = continuation)
    }

    private fun parseSections(contents: JsonArray?): List<StandardFeedItem> {
        if (contents == null) return emptyList()
        val result = mutableListOf<StandardFeedItem>()
        for ((index, el) in contents.withIndex()) {
            val obj = el.asObj() ?: continue
            obj.obj("musicCarouselShelfRenderer")?.let { shelf ->
                val title = extractText(
                    shelf.obj("header")?.obj("musicCarouselShelfBasicHeaderRenderer")?.obj("title")
                ) ?: return@let
                val shelfItems = shelf.arr("contents")?.mapNotNull { itemEl ->
                    val itemObj = itemEl.asObj() ?: return@mapNotNull null
                    itemObj.obj("musicTwoRowItemRenderer")?.let(::parseTwoRowItem)
                        ?: itemObj.obj("musicResponsiveListItemRenderer")?.let(::parseResponsiveItem)
                }.orEmpty()
                if (shelfItems.isEmpty()) return@let
                val moreEndpoint = shelf.obj("header")
                    ?.obj("musicCarouselShelfBasicHeaderRenderer")
                    ?.obj("moreContentButton")?.obj("buttonRenderer")
                    ?.obj("navigationEndpoint")?.obj("browseEndpoint")
                val moreRef = moreEndpoint?.str("browseId")?.let { bid ->
                    FeedRef(
                        id = bid,
                        title = title,
                        extras = buildMap {
                            put("browseId", bid)
                            moreEndpoint.str("params")?.let { put("params", it) }
                        },
                    )
                }
                val id = moreRef?.id ?: "carousel_$index:${title.hashCode()}"
                result += StandardFeedItem.Section(
                    id = id,
                    title = title,
                    items = shelfItems,
                    more = moreRef,
                )
            }
            obj.obj("musicShelfRenderer")?.let { shelf ->
                val title = extractText(shelf.obj("title"))
                val shelfItems = shelf.arr("contents")?.mapNotNull { itemEl ->
                    itemEl.asObj()?.obj("musicResponsiveListItemRenderer")?.let(::parseResponsiveItem)
                }.orEmpty()
                if (shelfItems.isEmpty()) return@let
                if (title != null) {
                    val moreEndpoint = shelf.obj("bottomEndpoint")?.obj("browseEndpoint")
                    val moreRef = moreEndpoint?.str("browseId")?.let { bid ->
                        FeedRef(
                            id = bid,
                            title = title,
                            extras = buildMap {
                                put("browseId", bid)
                                moreEndpoint.str("params")?.let { put("params", it) }
                            },
                        )
                    }
                    result += StandardFeedItem.Section(
                        id = moreRef?.id ?: "shelf_$index:${title.hashCode()}",
                        title = title,
                        items = shelfItems,
                        more = moreRef,
                    )
                } else {
                    shelfItems.forEach { result += StandardFeedItem.Media(it) }
                }
            }
            obj.obj("gridRenderer")?.let { grid ->
                val title = extractText(grid.obj("header")?.obj("gridHeaderRenderer")?.obj("title"))
                val gridItems = grid.arr("items")?.mapNotNull { itemEl ->
                    itemEl.asObj()?.obj("musicTwoRowItemRenderer")?.let(::parseTwoRowItem)
                }.orEmpty()
                if (gridItems.isNotEmpty()) {
                    if (title != null) {
                        result += StandardFeedItem.Section(
                            id = "grid_$index:${title.hashCode()}",
                            title = title,
                            layout = StandardFeedItem.Layout.Grid,
                            items = gridItems,
                        )
                    } else {
                        gridItems.forEach { result += StandardFeedItem.Media(it) }
                    }
                }
            }
            obj.obj("musicCardShelfRenderer")?.let { card ->
                val title = extractText(card.obj("title")) ?: return@let
                val thumb = extractBestThumbnail(card)
                val nav = card.obj("title")?.arr("runs")?.firstOrNull()?.asObj()?.obj("navigationEndpoint")
                val topItem = parseEndpointToItem(nav, title, extractText(card.obj("subtitle")), thumb)
                if (topItem != null) result += StandardFeedItem.Media(topItem)
                val nested = card.arr("contents")?.mapNotNull {
                    it.asObj()?.obj("musicResponsiveListItemRenderer")?.let(::parseResponsiveItem)
                }.orEmpty()
                if (nested.isNotEmpty()) {
                    result += StandardFeedItem.Section(
                        id = "top_result_${title.hashCode()}",
                        title = extractText(card.obj("header")?.obj("musicCardShelfHeaderBasicRenderer")?.obj("title"))
                            ?: "Top result",
                        items = nested,
                    )
                }
            }
        }
        return result
    }

    private fun parseEndpointToItem(
        nav: JsonObject?,
        title: String,
        subtitle: String?,
        thumb: ImageSource.Url?,
    ): MediaItem? {
        if (nav == null) return null
        nav.obj("watchEndpoint")?.str("videoId")?.let { vid ->
            return track(vid, title) {
                this.subtitle = subtitle
                cover = thumb
                actions(*defaultTrackActions.toTypedArray())
            }
        }
        val browse = nav.obj("browseEndpoint") ?: return null
        val browseId = browse.str("browseId") ?: return null
        val pageType = browse.obj("browseEndpointContextSupportedConfigs")
            ?.obj("browseEndpointContextMusicConfig")?.str("pageType")
        return when {
            pageType == "MUSIC_PAGE_TYPE_ALBUM" || browseId.startsWith("MPREb_") -> album(browseId, title) {
                this.subtitle = subtitle
                cover = thumb
                actions(*defaultContainerActions.toTypedArray())
            }
            pageType == "MUSIC_PAGE_TYPE_ARTIST" || browseId.startsWith("UC") -> artist(browseId, title) {
                this.subtitle = subtitle
                cover = thumb
                actions(ItemAction.Share)
            }
            pageType == "MUSIC_PAGE_TYPE_PLAYLIST" || browseId.startsWith("VL") || browseId.startsWith("PL") -> {
                playlist(browseId, title) {
                    this.subtitle = subtitle
                    cover = thumb
                    actions(*defaultContainerActions.toTypedArray())
                }
            }
            else -> null
        }
    }

    fun parseTwoRowItem(obj: JsonObject): MediaItem? {
        val titleObj = obj.obj("title") ?: return null
        val title = extractText(titleObj) ?: return null
        val subtitleObj = obj.obj("subtitle")
        val subtitle = extractText(subtitleObj)
        val thumb = extractBestThumbnail(obj.obj("thumbnailRenderer"))
        val nav = obj.obj("navigationEndpoint")
            ?: titleObj.arr("runs")?.firstOrNull()?.asObj()?.obj("navigationEndpoint")
            ?: return null

        val watchEndpoint = nav.obj("watchEndpoint")
        if (watchEndpoint != null) {
            val videoId = watchEndpoint.str("videoId") ?: return null
            val artists = extractArtistsFromRuns(subtitleObj)
            val musicVideoType = watchEndpoint
                .obj("watchEndpointMusicSupportedConfigs")
                ?.obj("watchEndpointMusicConfig")
                ?.str("musicVideoType")
            return track(videoId, title) {
                type = mapVideoType(musicVideoType)
                this.subtitle = subtitle
                cover = thumb
                this.artists = artists
                actions(*defaultTrackActions.toTypedArray())
            }
        }

        val browse = nav.obj("browseEndpoint") ?: return null
        val browseId = browse.str("browseId") ?: return null
        val pageType = browse.obj("browseEndpointContextSupportedConfigs")
            ?.obj("browseEndpointContextMusicConfig")?.str("pageType")
        val artists = extractArtistsFromRuns(subtitleObj)

        return when {
            pageType == "MUSIC_PAGE_TYPE_ALBUM" || browseId.startsWith("MPREb_") -> album(browseId, title) {
                this.subtitle = subtitle
                cover = thumb
                this.artists = artists
                releaseDate = extractYear(subtitle)?.let { PartialDate(it) }
                actions(*defaultContainerActions.toTypedArray())
            }
            pageType == "MUSIC_PAGE_TYPE_ARTIST" || browseId.startsWith("UC") -> artist(browseId, title) {
                this.subtitle = subtitle
                cover = thumb
                actions(ItemAction.Share)
            }
            else -> playlist(browseId, title) {
                this.subtitle = subtitle
                cover = thumb
                this.artists = artists
                actions(*defaultContainerActions.toTypedArray())
            }
        }
    }

    fun parseResponsiveItem(obj: JsonObject): MediaItem? {
        val flex = obj.arr("flexColumns") ?: return null
        val titleRuns = flex.getOrNull(0)?.asObj()
            ?.obj("musicResponsiveListItemFlexColumnRenderer")?.obj("text")
        val title = extractText(titleRuns) ?: return null
        val subtitleRuns = flex.getOrNull(1)?.asObj()
            ?.obj("musicResponsiveListItemFlexColumnRenderer")?.obj("text")
        val subtitle = extractText(subtitleRuns)
        val thumb = extractBestThumbnail(obj)

        val videoId = obj.obj("playlistItemData")?.str("videoId")
            ?: obj.obj("overlay")?.obj("musicItemThumbnailOverlayRenderer")
                ?.obj("content")?.obj("musicPlayButtonRenderer")
                ?.obj("playNavigationEndpoint")?.obj("watchEndpoint")?.str("videoId")
            ?: titleRuns?.arr("runs")?.firstOrNull()?.asObj()
                ?.obj("navigationEndpoint")?.obj("watchEndpoint")?.str("videoId")

        val nav = obj.obj("navigationEndpoint")
            ?: titleRuns?.arr("runs")?.firstOrNull()?.asObj()?.obj("navigationEndpoint")

        val browse = nav?.obj("browseEndpoint")
        val pageType = browse?.obj("browseEndpointContextSupportedConfigs")
            ?.obj("browseEndpointContextMusicConfig")?.str("pageType")

        val isExplicit = obj.arr("badges")?.any { badge ->
            badge.asObj()?.obj("musicInlineBadgeRenderer")?.obj("icon")?.str("iconType") ==
                "MUSIC_EXPLICIT_BADGE"
        } == true

        val artists = extractArtistsFromRuns(subtitleRuns)
        val durationMs = parseDurationMs(
            obj.arr("fixedColumns")?.firstOrNull()?.asObj()
                ?.obj("musicResponsiveListItemFixedColumnRenderer")?.obj("text")?.let(::extractText)
                ?: extractRuns(subtitleRuns).lastOrNull()?.str("text")
        )
        val albumRef = extractAlbumFromRuns(subtitleRuns)

        if (videoId != null && (browse == null || pageType == null || pageType.contains("MUSIC_VIDEO"))) {
            val musicVideoType = obj.obj("overlay")?.obj("musicItemThumbnailOverlayRenderer")
                ?.obj("content")?.obj("musicPlayButtonRenderer")
                ?.obj("playNavigationEndpoint")?.obj("watchEndpoint")
                ?.obj("watchEndpointMusicSupportedConfigs")
                ?.obj("watchEndpointMusicConfig")
                ?.str("musicVideoType")
                ?: nav?.obj("watchEndpoint")
                    ?.obj("watchEndpointMusicSupportedConfigs")
                    ?.obj("watchEndpointMusicConfig")
                    ?.str("musicVideoType")
            return track(videoId, title) {
                type = mapVideoType(musicVideoType)
                this.subtitle = subtitle
                cover = thumb
                this.artists = artists
                album = albumRef
                this.durationMs = durationMs
                this.isExplicit = isExplicit
                actions(*defaultTrackActions.toTypedArray())
            }
        }

        if (browse != null) {
            val browseId = browse.str("browseId") ?: return null
            return when {
                pageType == "MUSIC_PAGE_TYPE_ALBUM" || browseId.startsWith("MPREb_") -> album(browseId, title) {
                    this.subtitle = subtitle
                    cover = thumb
                    this.artists = artists
                    this.isExplicit = isExplicit
                    releaseDate = extractYear(subtitle)?.let { PartialDate(it) }
                    actions(*defaultContainerActions.toTypedArray())
                }
                pageType == "MUSIC_PAGE_TYPE_ARTIST" || browseId.startsWith("UC") -> artist(browseId, title) {
                    this.subtitle = subtitle
                    cover = thumb
                    actions(ItemAction.Share)
                }
                else -> playlist(browseId, title) {
                    this.subtitle = subtitle
                    cover = thumb
                    this.artists = artists
                    actions(*defaultContainerActions.toTypedArray())
                }
            }
        }

        return null
    }

    private fun extractArtistsFromRuns(textObj: JsonObject?): List<Artist> {
        val runs = extractRuns(textObj)
        val list = mutableListOf<Artist>()
        for (run in runs) {
            val name = run.str("text")?.trim().orEmpty()
            if (name.isEmpty()) continue
            val browse = run.obj("navigationEndpoint")?.obj("browseEndpoint") ?: continue
            val browseId = browse.str("browseId") ?: continue
            val pageType = browse.obj("browseEndpointContextSupportedConfigs")
                ?.obj("browseEndpointContextMusicConfig")?.str("pageType")
            if (pageType == "MUSIC_PAGE_TYPE_ARTIST" || browseId.startsWith("UC")) {
                list += artist(browseId, name)
            }
        }
        return list
    }

    private fun extractAlbumFromRuns(textObj: JsonObject?): Album? {
        for (run in extractRuns(textObj)) {
            val name = run.str("text")?.trim().orEmpty()
            if (name.isEmpty()) continue
            val browse = run.obj("navigationEndpoint")?.obj("browseEndpoint") ?: continue
            val browseId = browse.str("browseId") ?: continue
            val pageType = browse.obj("browseEndpointContextSupportedConfigs")
                ?.obj("browseEndpointContextMusicConfig")?.str("pageType")
            if (pageType == "MUSIC_PAGE_TYPE_ALBUM" || browseId.startsWith("MPREb_")) {
                return album(browseId, name)
            }
        }
        return null
    }

    private fun extractYear(subtitle: String?): Int? {
        if (subtitle.isNullOrBlank()) return null
        val match = Regex("""\b(19|20)\d{2}\b""").find(subtitle)
        return match?.value?.toIntOrNull()
    }

    fun parseAlbumHeader(id: String, root: JsonObject, fallbackTitle: String): Album {
        val header = extractDetailHeader(root)
        val title = header?.let { extractText(it.obj("title")) } ?: fallbackTitle
        val subtitleObj = header?.obj("subtitle")
        val subtitle = extractText(subtitleObj)
        val secondSubtitle = extractText(header?.obj("secondSubtitle"))
        val description = extractText(header?.obj("description")?.obj("musicDescriptionShelfRenderer")?.obj("description"))
            ?: extractText(header?.obj("description"))
        val thumb = extractBestThumbnail(header)
        val artists = extractArtistsFromRuns(header?.obj("straplineTextOne") ?: subtitleObj)
        val year = extractYear(subtitle)
        return album(id, title) {
            this.subtitle = listOfNotNull(subtitle, secondSubtitle).joinToString(" • ").ifBlank { null }
            this.description = description
            cover = thumb
            this.artists = artists
            releaseDate = year?.let { PartialDate(it) }
            actions(*defaultContainerActions.toTypedArray())
        }
    }

    fun parsePlaylistHeader(id: String, root: JsonObject, fallbackTitle: String): Playlist {
        val header = extractDetailHeader(root)
        val title = header?.let { extractText(it.obj("title")) } ?: fallbackTitle
        val subtitleObj = header?.obj("subtitle")
        val subtitle = extractText(subtitleObj)
        val secondSubtitle = extractText(header?.obj("secondSubtitle"))
        val description = extractText(header?.obj("description")?.obj("musicDescriptionShelfRenderer")?.obj("description"))
            ?: extractText(header?.obj("description"))
        val thumb = extractBestThumbnail(header)
        val artists = extractArtistsFromRuns(header?.obj("straplineTextOne") ?: subtitleObj)
        return playlist(id, title) {
            this.subtitle = listOfNotNull(subtitle, secondSubtitle).joinToString(" • ").ifBlank { null }
            this.description = description
            cover = thumb
            this.artists = artists
            actions(*defaultContainerActions.toTypedArray())
        }
    }

    fun parseArtistHeader(id: String, root: JsonObject, fallbackName: String): Artist {
        val header = root.obj("header")?.obj("musicImmersiveHeaderRenderer")
            ?: root.obj("header")?.obj("musicVisualHeaderRenderer")
            ?: extractDetailHeader(root)
        val name = header?.let { extractText(it.obj("title")) } ?: fallbackName
        val description = extractText(header?.obj("description"))
        val thumb = extractBestThumbnail(header)
        return artist(id, name) {
            bio = description
            cover = thumb
            actions(ItemAction.Share)
        }
    }

    fun parseArtistFeed(root: JsonObject): FeedPage<StandardFeedItem> {
        val sectionList = root.obj("contents")
            ?.obj("singleColumnBrowseResultsRenderer")
            ?.arr("tabs")?.firstOrNull()?.asObj()
            ?.obj("tabRenderer")?.obj("content")
            ?.obj("sectionListRenderer")
            ?: root.obj("continuationContents")?.obj("sectionListContinuation")
        return parseSections(sectionList?.arr("contents")).toFeedPage(nextCursor = extractContinuation(sectionList))
    }

    fun parseListTracks(root: JsonObject, parentAlbum: Album? = null): FeedPage<Track> {
        val secondary = root.obj("contents")
            ?.obj("twoColumnBrowseResultsRenderer")
            ?.obj("secondaryContents")
            ?.obj("sectionListRenderer")
        val primary = root.obj("contents")
            ?.obj("singleColumnBrowseResultsRenderer")
            ?.arr("tabs")?.firstOrNull()?.asObj()
            ?.obj("tabRenderer")?.obj("content")
            ?.obj("sectionListRenderer")
        val contShelf = root.obj("continuationContents")?.obj("musicPlaylistShelfContinuation")
            ?: root.obj("continuationContents")?.obj("musicShelfContinuation")
            ?: root.obj("continuationContents")?.obj("sectionListContinuation")

        val shelf = contShelf
            ?: (secondary ?: primary)?.arr("contents")?.firstNotNullOfOrNull { el ->
                val o = el.asObj() ?: return@firstNotNullOfOrNull null
                o.obj("musicPlaylistShelfRenderer") ?: o.obj("musicShelfRenderer")
            }

        val items = shelf?.arr("contents")?.mapIndexedNotNull { idx, el ->
            val renderer = el.asObj()?.obj("musicResponsiveListItemRenderer") ?: return@mapIndexedNotNull null
            val media = parseResponsiveItem(renderer) as? Track ?: return@mapIndexedNotNull null
            if (parentAlbum != null) {
                media.copy(
                    album = media.album ?: parentAlbum,
                    cover = media.cover ?: parentAlbum.cover,
                    artists = media.artists.ifEmpty { parentAlbum.artists },
                    albumOrderNumber = idx + 1,
                )
            } else {
                media
            }
        }.orEmpty()

        val next = extractContinuation(shelf) ?: extractContinuation(secondary ?: primary)
        return items.toFeedPage(nextCursor = next)
    }

    private fun extractDetailHeader(root: JsonObject): JsonObject? {
        root.obj("contents")?.obj("twoColumnBrowseResultsRenderer")
            ?.arr("tabs")?.firstOrNull()?.asObj()
            ?.obj("tabRenderer")?.obj("content")
            ?.obj("sectionListRenderer")?.arr("contents")
            ?.firstOrNull()?.asObj()
            ?.obj("musicResponsiveHeaderRenderer")
            ?.let { return it }
        return root.obj("header")?.obj("musicDetailHeaderRenderer")
            ?: root.obj("header")?.obj("musicResponsiveHeaderRenderer")
            ?: root.obj("header")?.obj("musicEditablePlaylistDetailHeaderRenderer")
                ?.obj("header")?.obj("musicDetailHeaderRenderer")
    }

    fun parseWatchNextTracks(root: JsonObject): FeedPage<Track> {
        val playlistPanel = root.obj("contents")
            ?.obj("singleColumnMusicWatchNextResultsRenderer")
            ?.obj("tabbedRenderer")?.obj("watchNextTabbedResultsRenderer")
            ?.arr("tabs")?.firstOrNull()?.asObj()
            ?.obj("tabRenderer")?.obj("content")
            ?.obj("musicQueueRenderer")?.obj("content")
            ?.obj("playlistPanelRenderer")
            ?: root.obj("continuationContents")?.obj("playlistPanelContinuation")

        val tracks = playlistPanel?.arr("contents")?.mapNotNull { el ->
            val renderer = el.asObj()?.obj("playlistPanelVideoRenderer") ?: return@mapNotNull null
            val videoId = renderer.str("videoId") ?: return@mapNotNull null
            val title = extractText(renderer.obj("title")) ?: return@mapNotNull null
            val byline = renderer.obj("longBylineText") ?: renderer.obj("shortBylineText")
            val artists = extractArtistsFromRuns(byline)
            val durationMs = parseDurationMs(extractText(renderer.obj("lengthText")))
            val thumb = extractBestThumbnail(renderer)
            track(videoId, title) {
                subtitle = extractText(byline)
                cover = thumb
                this.artists = artists
                this.durationMs = durationMs
                actions(*defaultTrackActions.toTypedArray())
            }
        }.orEmpty()

        val next = extractContinuation(playlistPanel)
        return tracks.toFeedPage(nextCursor = next)
    }

    fun extractLyricsBrowseId(nextRoot: JsonObject): String? {
        val tabs = nextRoot.obj("contents")
            ?.obj("singleColumnMusicWatchNextResultsRenderer")
            ?.obj("tabbedRenderer")?.obj("watchNextTabbedResultsRenderer")
            ?.arr("tabs") ?: return null
        for (tabEl in tabs) {
            val renderer = tabEl.asObj()?.obj("tabRenderer") ?: continue
            val browseId = renderer.obj("endpoint")?.obj("browseEndpoint")?.str("browseId") ?: continue
            val pageType = renderer.obj("endpoint")?.obj("browseEndpoint")
                ?.obj("browseEndpointContextSupportedConfigs")
                ?.obj("browseEndpointContextMusicConfig")?.str("pageType")
            if (pageType == "MUSIC_PAGE_TYPE_TRACK_LYRICS" || browseId.startsWith("MPLYt_")) {
                return browseId
            }
        }
        return null
    }

    fun extractLyricsText(browseRoot: JsonObject): String? {
        val sections = browseRoot.obj("contents")
            ?.obj("sectionListRenderer")?.arr("contents") ?: return null
        for (secEl in sections) {
            val shelf = secEl.asObj()?.obj("musicDescriptionShelfRenderer") ?: continue
            val text = extractText(shelf.obj("description"))
            if (!text.isNullOrBlank()) return text
        }
        return null
    }

    fun extractSyncedLyrics(browseRoot: JsonObject): Lyrics.Line? {
        val model = findObjectByKey(browseRoot, "timedLyricsModel") ?: return null
        val data = model.obj("lyricsData")?.arr("timedLyricsData") ?: return null
        val lines = data.mapNotNull { el ->
            val obj = el.asObj() ?: return@mapNotNull null
            val text = obj.str("lyricLine") ?: return@mapNotNull null
            val cue = obj.obj("cueRange") ?: return@mapNotNull null
            val startMs = cue.lng("startTimeMilliseconds") ?: return@mapNotNull null
            val endMs = cue.lng("endTimeMilliseconds") ?: return@mapNotNull null
            Lyrics.LineLyric(
                startMs = startMs,
                endMs = endMs.coerceAtLeast(startMs),
                text = text,
            )
        }
        return if (lines.isNotEmpty()) Lyrics.Line(lines) else null
    }

    fun parseAccountMenu(root: JsonObject): Account? {
        val header = findObjectByKey(root, "activeAccountHeaderRenderer") ?: return null
        val name = extractText(header.obj("accountName")) ?: return null
        val handle = extractText(header.obj("channelHandle"))
        val email = extractText(header.obj("email"))
        val avatar = extractBestThumbnail(header.obj("accountPhoto"))
        val id = handle ?: email ?: name
        return Account(
            id = id,
            name = name,
            avatar = avatar,
            subtitle = handle ?: email,
        )
    }

    private fun findObjectByKey(element: kotlinx.serialization.json.JsonElement, targetKey: String): JsonObject? {
        when (element) {
            is JsonObject -> {
                element[targetKey]?.asObj()?.let { return it }
                for (value in element.values) {
                    findObjectByKey(value, targetKey)?.let { return it }
                }
            }
            is JsonArray -> {
                for (item in element) {
                    findObjectByKey(item, targetKey)?.let { return it }
                }
            }
            else -> {}
        }
        return null
    }

    fun extractAudioFormats(playerRoot: JsonObject, userAgent: String): List<YtmAudioFormat> {
        val streaming = playerRoot.obj("streamingData") ?: return emptyList()
        val rawFormats = buildList {
            streaming.arr("adaptiveFormats")?.forEach { it.asObj()?.let(::add) }
            streaming.arr("formats")?.forEach { it.asObj()?.let(::add) }
        }
        val all = rawFormats.mapNotNull { f ->
            val url = f.str("url")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val mime = f.str("mimeType") ?: return@mapNotNull null
            if (!mime.startsWith("audio/")) return@mapNotNull null
            val itag = f.int("itag") ?: 0
            val bitrate = f.int("averageBitrate") ?: f.int("bitrate") ?: 0
            val sampleRate = f.int("audioSampleRate")
            val contentLength = f.lng("contentLength")
            YtmAudioFormat(
                itag = itag,
                url = url,
                mimeType = mime.substringBefore(";").trim(),
                bitrate = bitrate,
                sampleRate = sampleRate,
                contentLength = contentLength,
                userAgent = userAgent,
            )
        }
        // Prefer Opus (audio/webm): YouTube's AAC (audio/mp4) adaptive streams fail in Echo's desktop player.
        val opusOnly = all.filter { it.mimeType.contains("webm", ignoreCase = true) }
        val chosen = if (opusOnly.isNotEmpty()) opusOnly else all
        return chosen.sortedByDescending { it.bitrate }
    }

    private fun mapVideoType(musicVideoType: String?): Track.Type = when (musicVideoType) {
        "MUSIC_VIDEO_TYPE_OMV",
        "MUSIC_VIDEO_TYPE_UGC",
        "MUSIC_VIDEO_TYPE_OFFICIAL_SOURCE_MUSIC",
        -> Track.Type.VideoSong
        "MUSIC_VIDEO_TYPE_PODCAST_EPISODE" -> Track.Type.Podcast
        else -> Track.Type.Song
    }

    fun extractVideoFormats(playerRoot: JsonObject, userAgent: String): List<YtmVideoFormat> {
        val streaming = playerRoot.obj("streamingData") ?: return emptyList()
        val parsed = mutableListOf<YtmVideoFormat>()

        fun parseList(arr: JsonArray?, isMuxed: Boolean) {
            if (arr == null) return
            for (el in arr) {
                val f = el.asObj() ?: continue
                val url = f.str("url")?.takeIf { it.isNotBlank() } ?: continue
                val mimeRaw = f.str("mimeType") ?: continue
                if (!mimeRaw.startsWith("video/")) continue
                // Skip AV1 (av01) which often renders black without a dedicated decoder on Windows Media Foundation
                if (mimeRaw.contains("av01", ignoreCase = true)) continue
                val itag = f.int("itag") ?: 0
                val bitrate = f.int("averageBitrate") ?: f.int("bitrate") ?: 0
                val width = f.int("width") ?: 0
                val height = f.int("height") ?: 0
                val qualityLabel = f.str("qualityLabel")
                parsed += YtmVideoFormat(
                    itag = itag,
                    url = url,
                    mimeType = mimeRaw.substringBefore(";").trim(),
                    bitrate = bitrate,
                    width = width,
                    height = height,
                    qualityLabel = qualityLabel,
                    isMuxed = isMuxed,
                    userAgent = userAgent,
                )
            }
        }

        // Adaptive video-only formats (paired with Opus audio via StreamMedia.Merged)
        parseList(streaming.arr("adaptiveFormats"), isMuxed = false)
        // Progressive muxed formats as fallback
        parseList(streaming.arr("formats"), isMuxed = true)

        // Deduplicate by (height, mimeType), preferring H.264/MP4 (native Windows Media Foundation decoder)
        return parsed
            .sortedWith(
                compareByDescending<YtmVideoFormat> { it.height }
                    .thenByDescending { it.mimeType == "video/mp4" }
                    .thenByDescending { !it.isMuxed }
                    .thenByDescending { it.bitrate }
            )
            .distinctBy { (it.height to it.mimeType) }
            .take(8)
    }

    fun extractTrackFromPlayer(
        fallback: Track,
        playerRoot: JsonObject,
        audioFormats: List<YtmAudioFormat>,
        videoFormats: List<YtmVideoFormat>,
    ): Track {
        val vd = playerRoot.obj("videoDetails")
        val title = vd?.str("title")?.takeIf { it.isNotBlank() } ?: fallback.title
        val author = vd?.str("author")?.takeIf { it.isNotBlank() }
        val durationMs = vd?.lng("lengthSeconds")?.let { it * 1000L } ?: fallback.durationMs
        val thumb = extractBestThumbnail(vd?.obj("thumbnail")) ?: fallback.cover
        val artists = fallback.artists.ifEmpty {
            if (author != null) listOf(artist(vd?.str("channelId") ?: "author:$author", author)) else emptyList()
        }
        val audioStreamables = audioFormats.map { fmt ->
            val kbps = (fmt.bitrate / 1000).coerceAtLeast(1)
            val codec = if (fmt.mimeType.contains("webm")) "OPUS" else "AAC"
            Streamable(
                id = "itag_${fmt.itag}",
                kind = Streamable.Kind.Audio,
                quality = kbps,
                label = "$codec ${kbps}k",
                mimeType = fmt.mimeType,
                bitrate = fmt.bitrate,
                sampleRate = fmt.sampleRate,
                extras = mapOf(
                    "url" to fmt.url,
                    "ua" to fmt.userAgent,
                    "mime" to fmt.mimeType,
                ),
            )
        }
        val bestAudio = audioFormats.firstOrNull { it.mimeType.contains("webm", ignoreCase = true) }
            ?: audioFormats.firstOrNull()
        val videoStreamables = videoFormats.mapNotNull { fmt ->
            val resLabel = fmt.qualityLabel ?: if (fmt.height > 0) "${fmt.height}p" else "Video"
            val container = if (fmt.mimeType.contains("mp4")) "MP4" else "WEBM"
            val isMerged = !fmt.isMuxed
            if (isMerged && bestAudio == null) return@mapNotNull null
            val extras = buildMap {
                put("url", fmt.url)
                put("ua", fmt.userAgent)
                put("mime", fmt.mimeType)
                if (isMerged && bestAudio != null) {
                    put("mode", "merged")
                    put("audioUrl", bestAudio.url)
                    put("audioUa", bestAudio.userAgent)
                    put("audioMime", bestAudio.mimeType)
                } else {
                    put("mode", "muxed")
                }
            }
            Streamable(
                id = "v_itag_${fmt.itag}",
                kind = Streamable.Kind.Video,
                quality = fmt.height.coerceAtLeast(1),
                label = "$resLabel ($container)",
                mimeType = fmt.mimeType,
                bitrate = fmt.bitrate,
                extras = extras,
            )
        }
        val isOfficialVideo = fallback.type == Track.Type.VideoSong ||
            fallback.type == Track.Type.Video ||
            fallback.type == Track.Type.HorizontalVideo
        // Echo 0.2.0 does not have a finished video player yet, so expose audio-only Opus streams
        // and keep Track.Type.Song so the player renders album artwork instead of a black surface.
        return fallback.copy(
            title = title,
            type = if (isOfficialVideo) Track.Type.Song else fallback.type,
            artists = artists,
            durationMs = durationMs,
            cover = thumb,
            streamables = audioStreamables,
            actions = if (fallback.actions.isEmpty()) defaultTrackActions else fallback.actions,
        )
    }
}
