package com.wateruse.weartube.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import coil3.compose.AsyncImage
import com.wateruse.weartube.data.MusicItem
import com.wateruse.weartube.data.MusicShelf
import com.wateruse.weartube.data.Playlist
import com.wateruse.weartube.data.Repo
import com.wateruse.weartube.data.Store
import com.wateruse.weartube.data.TvAuth
import com.wateruse.weartube.data.Video
import com.wateruse.weartube.data.friendlyError
import com.wateruse.weartube.player.PlayerController

/*
 * The YouTube Music side of the app: compact rows with square artwork instead of
 * the video cards. Everything started from here is a song (audio only, radio
 * autoplay); swiping back leads to the normal app, which is unaffected.
 */

/** Start [song] out of [list] (empty: on its own, followed by its radio). */
private fun start(song: Video, list: List<Video>, onPlay: (String) -> Unit) {
    NavCache.put(song)
    NavCache.setQueue(list)
    onPlay(song.id)
}

@Composable
private fun MusicColumn(content: ScalingLazyListScope.() -> Unit) {
    val state = rememberScalingLazyListState(initialCenterItemIndex = 0)
    Scaffold(
        timeText = { TimeText() },
        positionIndicator = { PositionIndicator(scalingLazyListState = state) },
    ) {
        ScalingLazyColumn(
            state = state,
            // extra room at the bottom for the mini player
            contentPadding = PaddingValues(top = 28.dp, bottom = 52.dp, start = 8.dp, end = 8.dp),
            autoCentering = null,
            content = content,
        )
    }
}

@Composable
private fun MusicRow(
    title: String,
    subtitle: String,
    thumb: String,
    onClick: () -> Unit,
) {
    Chip(
        onClick = onClick,
        label = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        secondaryLabel = if (subtitle.isEmpty()) null else {
            { Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        },
        icon = {
            if (thumb.isEmpty()) {
                Icon(Icons.Filled.MusicNote, contentDescription = null)
            } else {
                AsyncImage(
                    model = thumb,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(32.dp).clip(RoundedCornerShape(6.dp)),
                )
            }
        },
        colors = ChipDefaults.secondaryChipColors(),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun SongRow(song: Video, onClick: () -> Unit) {
    MusicRow(
        title = song.title,
        subtitle = listOf(song.channel, song.duration).filter { it.isNotEmpty() }.joinToString(" · "),
        thumb = song.thumb,
        onClick = onClick,
    )
}

@Composable
private fun Note(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.caption2,
        color = MaterialTheme.colors.secondary,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Lists whose id is the same for everyone but whose songs follow the signed-in account. */
private val personalMixes = listOf(
    "My Supermix" to "RDTMAK5uy_kset8DisdE7LSD4TNjEVvrKRTmG7a56sY",
    "Replay Mix" to "RDTMAK5uy_nilrsVWxrKskY0ZUpVZ3zpB0u4LwWTVJ4",
    "Liked music" to Repo.LIKED_MUSIC,
)

@Composable
fun MusicHomeScreen(
    onPlay: (String) -> Unit,
    onOpenList: (String) -> Unit,
    onOpenPlaylists: () -> Unit,
    onSearch: (String) -> Unit,
    onBackToVideos: () -> Unit,
) {
    var shelves by remember { mutableStateOf<List<MusicShelf>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var recent by remember { mutableStateOf(Store.musicHistory().take(5)) }

    LaunchedEffect(reload) {
        loading = true
        error = null
        recent = Store.musicHistory().take(5)
        try {
            shelves = Repo.musicHome(forceRefresh = reload > 0)
        } catch (e: Exception) {
            error = friendlyError(e, "Couldn't load music")
        }
        loading = false
    }

    val keyboard = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        queryFromResult(result.resultCode, result.data)?.let(onSearch)
    }

    MusicColumn {
        item { SectionHeader("♪ YouTube Music") }
        item {
            Chip(
                onClick = { keyboard.launch(searchInputIntent("Search music")) },
                label = { Text("Search songs") },
                icon = { Icon(Icons.Filled.Search, contentDescription = null) },
                colors = ChipDefaults.primaryChipColors(),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (TvAuth.isSignedIn) {
            item {
                Chip(
                    onClick = onOpenPlaylists,
                    label = { Text("Your playlists") },
                    icon = { Icon(Icons.Filled.PlaylistPlay, contentDescription = null) },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        if (TvAuth.isSignedIn) {
            item { SectionHeader("Mixed for you") }
            items(personalMixes.size) { i ->
                val (title, id) = personalMixes[i]
                MusicRow(title, "Made for you", "") { onOpenList(id) }
            }
        } else {
            item { Note("Sign in (Library) for your mixes.") }
        }
        if (recent.isNotEmpty()) {
            item { SectionHeader("Recently played") }
            items(recent.size) { i -> SongRow(recent[i]) { start(recent[i], emptyList(), onPlay) } }
        }
        shelves.forEach { shelf ->
            item { SectionHeader(shelf.title) }
            val entries: List<MusicItem> = shelf.items.take(6)
            items(entries.size) { i ->
                val entry = entries[i]
                MusicRow(entry.title, entry.subtitle, entry.thumb) {
                    val song = entry.song
                    if (song != null) start(song, emptyList(), onPlay) else onOpenList(entry.listId)
                }
            }
        }
        if (loading) item { CenteredSpinner() }
        error?.let { message -> item { ErrorRetry(message) { reload++ } } }
        if (!loading) {
            item {
                Chip(
                    onClick = { reload++ },
                    label = { Text("Refresh", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center) },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        item {
            Chip(
                onClick = onBackToVideos,
                label = { Text("Back to videos") },
                icon = { Icon(Icons.Filled.SmartDisplay, contentDescription = null) },
                colors = ChipDefaults.secondaryChipColors(),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
fun MusicResultsScreen(query: String, onPlay: (String) -> Unit) {
    var songs by remember { mutableStateOf<List<Video>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(query, reload) {
        loading = true
        error = null
        try {
            songs = Repo.musicSearch(query)
        } catch (e: Exception) {
            error = friendlyError(e, "Search failed")
        }
        loading = false
    }

    MusicColumn {
        item { SectionHeader(query) }
        when {
            loading -> item { CenteredSpinner() }
            error != null -> item { ErrorRetry(error!!) { reload++ } }
            songs.isEmpty() -> item { Note("No songs found.") }
            // a picked search result starts its own radio, like on music.youtube.com
            else -> items(songs, key = { it.id }) { s -> SongRow(s) { start(s, emptyList(), onPlay) } }
        }
    }
}

@Composable
fun MusicListScreen(id: String, onPlay: (String) -> Unit) {
    var songs by remember { mutableStateOf<List<Video>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(id, reload) {
        loading = true
        error = null
        try {
            songs = Repo.musicList(id)
        } catch (e: Exception) {
            error = friendlyError(e, "Couldn't load this list")
        }
        loading = false
    }

    MusicColumn {
        when {
            loading -> item { CenteredSpinner() }
            error != null -> item { ErrorRetry(error!!) { reload++ } }
            songs.isEmpty() -> item { Note("No songs in this list.") }
            else -> {
                item {
                    Chip(
                        onClick = {
                            PlayerController.setShuffle(false)
                            start(songs.first(), songs, onPlay)
                        },
                        label = { Text("Play all") },
                        icon = { Icon(Icons.Filled.PlayArrow, contentDescription = null) },
                        colors = ChipDefaults.primaryChipColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                item {
                    Chip(
                        onClick = {
                            // not the song that is already on, or nothing would change
                            val playing = PlayerController.nowPlaying.value?.id
                            val first = songs.filterNot { it.id == playing }.randomOrNull() ?: songs.first()
                            PlayerController.setShuffle(true)
                            start(first, songs, onPlay)
                        },
                        label = { Text("Shuffle") },
                        icon = { Icon(Icons.Filled.Shuffle, contentDescription = null) },
                        colors = ChipDefaults.secondaryChipColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                items(songs.size) { i -> SongRow(songs[i]) { start(songs[i], songs, onPlay) } }
            }
        }
    }
}

@Composable
fun MusicPlaylistsScreen(onOpenList: (String) -> Unit) {
    var playlists by remember { mutableStateOf<List<Playlist>?>(null) }

    LaunchedEffect(Unit) {
        val account = Repo.musicPlaylists()
        val ids = account.map { it.id }.toSet()
        playlists = account + Store.savedPlaylists().filterNot { it.id in ids }
    }

    MusicColumn {
        item { SectionHeader("Your playlists") }
        val list = playlists
        when {
            list == null -> item { CenteredSpinner() }
            list.isEmpty() -> item { Note("No playlists found.") }
            else -> items(list, key = { it.id }) { p ->
                MusicRow(p.title, p.count, p.thumb) { onOpenList(p.id) }
            }
        }
    }
}
