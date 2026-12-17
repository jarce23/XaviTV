package com.minuevaapp.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.minuevaapp.tv.MiTVApp
import com.minuevaapp.tv.player.PlayerActivity
import com.minuevaapp.tv.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Ficha de película (MovieInfoActivity) responsive para móvil vertical y TV panorámico. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MovieDetailScreen(id: String, onBack: () -> Unit) {
    val app = MiTVApp.instance
    val repo = app.repo ?: return
    val ctx = LocalContext.current
    val state = rememberLoad(id, repo) { repo.vodInfo(id) }
    var isFav by remember(id) { mutableStateOf(id in app.store.favorites("movie")) }
    val progressMap by app.store.playbackProgressFlow.collectAsState()
    val movieProgress = progressMap["movie:$id"] ?: progressMap["vod:$id"] ?: progressMap[id]
    val movieFraction = movieProgress?.progressFraction ?: 0f
    val movieResumeMs = movieProgress?.resumePositionMs ?: 0L

    AppScaffold(
        title = "Ficha de película",
        onBack = onBack,
        actions = {
            IconButton(onClick = {
                app.store.toggleFavorite("movie", id)
                isFav = id in app.store.favorites("movie")
            }) {
                Icon(
                    imageVector = if (isFav) Icons.Default.Star else Icons.Default.StarBorder,
                    contentDescription = "Favorito",
                    tint = if (isFav) GoldLight else TextSecondaryGray,
                )
            }
        },
    ) { pad ->
        LoadContent(state) { r ->
            val info = r.info
            val backdrop = remember(info) {
                info?.backdrop?.let { el ->
                    when {
                        el.isJsonArray && el.asJsonArray.size() > 0 ->
                            runCatching { el.asJsonArray[0].asString }.getOrNull()
                        el.isJsonPrimitive ->
                            runCatching { el.asString }.getOrNull()
                        else -> null
                    }
                }
            }
            BoxWithConstraints(Modifier.padding(pad).fillMaxSize()) {
                val isCompact = maxWidth < 600.dp

                if (!backdrop.isNullOrBlank() || !info?.image.isNullOrBlank()) {
                    NetworkImage(
                        url = backdrop ?: info?.image,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        alpha = 0.25f,
                        targetWidthPx = 640,
                        targetHeightPx = 360,
                    )
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    listOf(
                                        BetisGreenDark.copy(alpha = 0.55f),
                                        DarkBackground.copy(alpha = 0.96f),
                                    )
                                )
                            )
                    )
                }

                val posterBlock: @Composable (Modifier) -> Unit = { posterMod ->
                    val posterShape = RoundedCornerShape(14.dp)
                    Box(
                        modifier = posterMod
                            .aspectRatio(2f / 3f)
                            .shadow(10.dp, posterShape)
                            .clip(posterShape)
                            .border(1.5.dp, GoldPrimary.copy(alpha = 0.65f), posterShape)
                    ) {
                        NetworkImage(
                            url = info?.image,
                            contentDescription = info?.name,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                            targetWidthPx = 320,
                            targetHeightPx = 480,
                        )
                        if (movieProgress?.isCompleted == true) {
                            Box(
                                Modifier
                                    .align(Alignment.TopStart)
                                    .padding(8.dp)
                                    .background(BetisGreenDark.copy(alpha = 0.92f), RoundedCornerShape(6.dp))
                                    .border(1.dp, GoldLight, RoundedCornerShape(6.dp))
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = "✓ Visto",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = GoldLight,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                        if (movieFraction > 0.01f) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .align(Alignment.BottomCenter)
                                    .background(Color.Black.copy(alpha = 0.68f))
                            ) {
                                Box(
                                    Modifier
                                        .fillMaxWidth(movieFraction.coerceIn(0f, 1f))
                                        .fillMaxHeight()
                                        .background(GoldLight)
                                )
                            }
                        }
                    }
                }

                val detailsColumn: @Composable (Modifier) -> Unit = { colMod ->
                    Column(colMod) {
                        val title = info?.name?.ifBlank { null } ?: r.movieData?.name.orEmpty()
                        Text(
                            text = title,
                            style = if (isCompact) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.ExtraBold,
                            color = TextPrimaryWhite,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = listOfNotNull(
                                info?.releaseDate,
                                info?.duration,
                                info?.genre,
                                info?.rating?.takeIf { it != "0" }?.let { "★ $it" },
                            ).filter { it.isNotBlank() }.joinToString("  ·  "),
                            color = GoldLight,
                            fontWeight = FontWeight.Medium,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(16.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Button(
                                onClick = {
                                    val sid = r.movieData?.streamId?.takeIf { it.isNotBlank() } ?: id
                                    app.store.addRecentlyViewed("movie", sid)
                                    PlayerActivity.start(ctx, repo.movieUrl(sid, r.movieData?.extension), title, live = false, streamType = "movie", streamId = sid)
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = GoldPrimary,
                                    contentColor = DarkBackground,
                                ),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = if (movieResumeMs > 0L) "Continuar (${movieResumeMs / 60000} min)" else "Reproducir",
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            if (movieResumeMs > 0L) {
                                OutlinedButton(
                                    onClick = {
                                        val sid = r.movieData?.streamId?.takeIf { it.isNotBlank() } ?: id
                                        app.store.savePlaybackProgress("movie:$sid", 0L, 0L)
                                        app.store.addRecentlyViewed("movie", sid)
                                        PlayerActivity.start(ctx, repo.movieUrl(sid, r.movieData?.extension), title, live = false, streamType = "movie", streamId = sid)
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = GoldLight),
                                ) {
                                    Text("Desde el principio")
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    app.store.toggleFavorite("movie", id)
                                    isFav = id in app.store.favorites("movie")
                                },
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = GoldLight),
                            ) {
                                Icon(
                                    imageVector = if (isFav) Icons.Default.Star else Icons.Default.StarBorder,
                                    contentDescription = null,
                                    tint = GoldLight,
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(if (isFav) "En favoritos" else "Añadir a favoritos")
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                        info?.plot?.takeIf { it.isNotBlank() }?.let {
                            Text(it, style = MaterialTheme.typography.bodyMedium, color = TextPrimaryWhite)
                            Spacer(Modifier.height(14.dp))
                        }
                        info?.director?.takeIf { it.isNotBlank() }?.let {
                            Text(
                                text = "Dirección: $it",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondaryGray,
                            )
                            Spacer(Modifier.height(4.dp))
                        }
                        info?.cast?.takeIf { it.isNotBlank() }?.let {
                            Text(
                                text = "Reparto: $it",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondaryGray,
                            )
                        }
                    }
                }

                if (isCompact) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        posterBlock(Modifier.width(175.dp))
                        Spacer(Modifier.height(18.dp))
                        detailsColumn(Modifier.fillMaxWidth())
                    }
                } else {
                    Row(Modifier.fillMaxSize().padding(24.dp)) {
                        posterBlock(Modifier.width(210.dp))
                        Spacer(Modifier.width(28.dp))
                        detailsColumn(Modifier.weight(1f).verticalScroll(rememberScrollState()))
                    }
                }
            }
        }
    }
}

/** Ficha de serie con temporadas y episodios (SeriesInfoActivity + SeasonActivity). */
@Composable
fun SeriesDetailScreen(id: String, onBack: () -> Unit) {
    val app = MiTVApp.instance
    val repo = app.repo ?: return
    val ctx = LocalContext.current
    val state = rememberLoad(id, repo) { repo.seriesInfo(id) }
    var season by rememberSaveable(id) { mutableStateOf<String?>(null) }
    var isFav by remember(id) { mutableStateOf(id in app.store.favorites("series")) }
    val progressMap by app.store.playbackProgressFlow.collectAsState()
    val seriesCoverProgress = resolveSeriesProgressFraction(progressMap, id)

    AppScaffold(
        title = "Ficha de serie",
        onBack = onBack,
        actions = {
            IconButton(onClick = {
                app.store.toggleFavorite("series", id)
                isFav = id in app.store.favorites("series")
            }) {
                Icon(
                    imageVector = if (isFav) Icons.Default.Star else Icons.Default.StarBorder,
                    contentDescription = "Favorito",
                    tint = if (isFav) GoldLight else TextSecondaryGray,
                )
            }
        },
    ) { pad ->
        LoadContent(state) { (info, seasons) ->
            val current = season ?: seasons.keys.firstOrNull()
            Column(Modifier.padding(pad).fillMaxSize().padding(18.dp)) {
                Row(verticalAlignment = Alignment.Top) {
                    val coverShape = RoundedCornerShape(12.dp)
                    Box(
                        modifier = Modifier
                            .width(125.dp)
                            .aspectRatio(2f / 3f)
                            .shadow(8.dp, coverShape)
                            .clip(coverShape)
                            .border(1.5.dp, GoldPrimary.copy(alpha = 0.65f), coverShape)
                    ) {
                        NetworkImage(
                            url = info?.cover,
                            contentDescription = info?.name,
                            fallbackIcon = Icons.Default.VideoLibrary,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                        )
                        if (seriesCoverProgress > 0.01f) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .align(Alignment.BottomCenter)
                                    .background(Color.Black.copy(alpha = 0.68f))
                            ) {
                                Box(
                                    Modifier
                                        .fillMaxWidth(seriesCoverProgress.coerceIn(0f, 1f))
                                        .fillMaxHeight()
                                        .background(GoldLight)
                                )
                            }
                        }
                    }
                    Spacer(Modifier.width(18.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = info?.name.orEmpty(),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.ExtraBold,
                            color = TextPrimaryWhite,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = listOfNotNull(
                                info?.releaseDate,
                                info?.genre,
                                info?.rating?.takeIf { it != "0" }?.let { "★ $it" },
                            ).filter { it.isNotBlank() }.joinToString("  ·  "),
                            color = GoldLight,
                            fontWeight = FontWeight.Medium,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = info?.plot.orEmpty(),
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondaryGray,
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    seasons.keys.forEach { s ->
                        val isSelected = s == current
                        FilterChip(
                            selected = isSelected,
                            onClick = { season = s },
                            label = {
                                Text(
                                    text = "Temporada $s",
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = BetisGreenPrimary,
                                selectedLabelColor = GoldLight,
                                containerColor = DarkSurface,
                                labelColor = TextSecondaryGray,
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = isSelected,
                                borderColor = GoldPrimary.copy(alpha = 0.30f),
                                selectedBorderColor = GoldLight,
                            ),
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                val episodes = seasons[current].orEmpty()
                if (episodes.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("No hay episodios disponibles.", color = TextSecondaryGray)
                    }
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(episodes, key = { it.id }, contentType = { "episode_row" }) { ep ->
                            val epShape = RoundedCornerShape(10.dp)
                            val epProgress = resolveEpisodeProgressFraction(progressMap, id, ep.id)
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .tvClickable(
                                        shape = epShape,
                                        idleBorderColor = GoldPrimary.copy(alpha = 0.22f),
                                    ) {
                                        app.store.addRecentlyViewed("series", id)
                                        PlayerActivity.start(
                                            ctx = ctx,
                                            url = repo.episodeUrl(ep.id, ep.extension),
                                            title = ep.title,
                                            live = false,
                                            streamType = "series",
                                            streamId = id,
                                            episodeId = ep.id,
                                        )
                                    }
                                    .background(DarkSurface, epShape)
                            ) {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .width(145.dp)
                                            .aspectRatio(16f / 9f)
                                            .clip(RoundedCornerShape(8.dp))
                                            .border(1.dp, GoldPrimary.copy(alpha = 0.30f), RoundedCornerShape(8.dp))
                                    ) {
                                        NetworkImage(
                                            url = ep.info?.image ?: info?.cover,
                                            contentDescription = ep.title,
                                            fallbackIcon = Icons.Default.VideoLibrary,
                                            targetWidthPx = 240,
                                            targetHeightPx = 135,
                                            modifier = Modifier.fillMaxSize(),
                                            contentScale = ContentScale.Crop,
                                        )
                                        if (epProgress >= 0.95f) {
                                            Box(
                                                Modifier
                                                    .align(Alignment.TopStart)
                                                    .padding(4.dp)
                                                    .background(BetisGreenDark.copy(alpha = 0.92f), RoundedCornerShape(5.dp))
                                                    .border(0.8.dp, GoldLight, RoundedCornerShape(5.dp))
                                                    .padding(horizontal = 5.dp, vertical = 2.dp)
                                            ) {
                                                Text(
                                                    text = "✓ Visto",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = GoldLight,
                                                    fontWeight = FontWeight.Bold,
                                                )
                                            }
                                        }
                                    }
                                    Spacer(Modifier.width(14.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = "E${ep.episodeNum.orEmpty()}  ·  ${ep.title?.ifBlank { "Episodio ${ep.episodeNum.orEmpty()}" } ?: "Episodio"}",
                                            fontWeight = FontWeight.SemiBold,
                                            color = TextPrimaryWhite,
                                        )
                                        ep.info?.duration?.takeIf { it.isNotBlank() }?.let {
                                            Text(
                                                text = it,
                                                color = GoldLight,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Medium,
                                            )
                                        }
                                        ep.info?.plot?.takeIf { it.isNotBlank() }?.let {
                                            Spacer(Modifier.height(2.dp))
                                            Text(
                                                text = it,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = TextSecondaryGray,
                                            )
                                        }
                                    }
                                }
                                if (epProgress > 0.01f) {
                                    Box(
                                        Modifier
                                            .fillMaxWidth()
                                            .height(4.dp)
                                            .background(Color.Black.copy(alpha = 0.65f))
                                    ) {
                                        Box(
                                            Modifier
                                                .fillMaxWidth(epProgress.coerceIn(0f, 1f))
                                                .fillMaxHeight()
                                                .background(GoldLight)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Búsqueda global en canales en vivo, películas y series (SearchActivity). */
@Composable
fun SearchScreen(onMovie: (String) -> Unit, onSeries: (String) -> Unit, onBack: () -> Unit) {
    val app = MiTVApp.instance
    val repo = app.repo ?: return
    val ctx = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    var debouncedQuery by remember { mutableStateOf(query) }
    LaunchedEffect(query) {
        if (query.isBlank()) {
            debouncedQuery = ""
        } else {
            delay(150L)
            debouncedQuery = query
        }
    }
    val data = rememberLoad(repo) {
        Triple(repo.live().second, repo.vod().second, repo.series().second)
    }
    val favLive = remember { app.store.favorites("live") }
    val favMovies = remember { app.store.favorites("movie") }
    val favSeries = remember { app.store.favorites("series") }
    val progressMap by app.store.playbackProgressFlow.collectAsState()

    AppScaffold("Buscar en el catálogo", onBack) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).fillMaxSize()) {
            GoldOutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = "Buscar canales, películas o series…",
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(14.dp))
            LoadContent(data) { (lives, movies, series) ->
                val q = debouncedQuery.trim()
                val results by produceState(
                    initialValue = emptyList<Triple<String, String?, String?>>(),
                    q,
                    lives,
                    movies,
                    series,
                ) {
                    value = if (q.length < 2) {
                        emptyList()
                    } else {
                        withContext(Dispatchers.Default) {
                            val liveHits = lives.asSequence()
                                .filter { it.name?.contains(q, ignoreCase = true) == true }
                                .distinctBy { it.streamId }
                                .take(60)
                                .map { Triple("l" + it.streamId, it.name, it.icon) }
                            val movieHits = movies.asSequence()
                                .filter { it.name?.contains(q, ignoreCase = true) == true }
                                .distinctBy { it.streamId }
                                .take(100)
                                .map { Triple("m" + it.streamId, it.name, it.icon) }
                            val seriesHits = series.asSequence()
                                .filter { it.name?.contains(q, ignoreCase = true) == true }
                                .distinctBy { it.seriesId }
                                .take(100)
                                .map { Triple("s" + it.seriesId, it.name, it.cover) }
                            (liveHits + movieHits + seriesHits).toList()
                        }
                    }
                }
                if (q.length >= 2 && results.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("No se encontraron resultados para «$debouncedQuery».", color = TextSecondaryGray)
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(130.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(results, key = { it.first }, contentType = { "search_poster" }) { (key, name, img) ->
                            val id = key.drop(1)
                            val typeTag = when (key[0]) {
                                'l' -> "En directo"
                                'm' -> "Película"
                                else -> "Serie"
                            }
                            val isFav = when (key[0]) {
                                'l' -> id in favLive
                                'm' -> id in favMovies
                                else -> id in favSeries
                            }
                            val itemProg = when (key[0]) {
                                'm' -> resolveMovieProgressFraction(progressMap, id)
                                's' -> resolveSeriesProgressFraction(progressMap, id)
                                else -> 0f
                            }
                            PosterCard(
                                title = name,
                                image = img,
                                subtitle = typeTag,
                                isFavorite = isFav,
                                progress = itemProg,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                when (key[0]) {
                                    'l' -> {
                                        app.store.addRecentlyViewed("live", id)
                                        PlayerActivity.start(ctx, repo.liveUrl(id), name, live = true, streamType = "live", streamId = id)
                                    }
                                    'm' -> {
                                        app.store.addRecentlyViewed("movie", id)
                                        onMovie(id)
                                    }
                                    else -> {
                                        app.store.addRecentlyViewed("series", id)
                                        onSeries(id)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
