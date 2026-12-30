package com.wateruse.weartube.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Comment
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.WatchLater
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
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
import com.wateruse.weartube.data.Repo
import com.wateruse.weartube.data.Store
import com.wateruse.weartube.data.Video
import com.wateruse.weartube.player.PlayerController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun DetailsScreen(
    videoId: String,
    onOpenVideo: (String) -> Unit,
    onOpenChannel: (String) -> Unit,
    onOpenComments: (String) -> Unit,
) {
    val state = rememberScalingLazyListState(initialCenterItemIndex = 0)
    val bundle by PlayerController.bundle.collectAsState()
    val upNext by PlayerController.upNext.collectAsState()

    val cached = remember(videoId) { NavCache.video(videoId) }
    // Fetched only when neither the player bundle nor NavCache knows this video
    // (deep link / process death) — without it Watch Later stores a blank row.
    var fetchedMeta by remember(videoId) { mutableStateOf<Pair<String, String>?>(null) }
    LaunchedEffect(videoId) {
        if (cached.title.isEmpty() && PlayerController.bundle.value?.title.isNullOrEmpty()) {
            val m = com.wateruse.weartube.data.Repo.videoMeta(videoId)
            if (m.first.isNotEmpty()) fetchedMeta = m
        }
    }
    val title = bundle?.title?.ifEmpty { null } ?: cached.title.ifEmpty { null }
        ?: fetchedMeta?.first.orEmpty()
    val channelName = bundle?.channel?.ifEmpty { null } ?: cached.channel.ifEmpty { null }
        ?: fetchedMeta?.second.orEmpty()

    // only for the video that is actually loaded in the player
    val audioBundle = bundle?.takeIf { it.videoId == videoId && it.audioTracks.size > 1 }
    var showAudio by remember(videoId) { mutableStateOf(false) }

    var inWatchLater by remember { mutableStateOf(false) }
    var related by remember { mutableStateOf<List<Video>>(emptyList()) }

    LaunchedEffect(videoId) {
        inWatchLater = withContext(Dispatchers.IO) { Store.inWatchLater(videoId) }
        related = if (upNext.isNotEmpty()) upNext else try {
            Repo.related(videoId)
        } catch (_: Exception) {
            emptyList()
        }
    }

    Scaffold(
        timeText = { TimeText() },
        positionIndicator = { PositionIndicator(scalingLazyListState = state) },
    ) {
        ScalingLazyColumn(
            state = state,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 28.dp, bottom = 28.dp, start = 8.dp, end = 8.dp),
            autoCentering = null,
        ) {
            item {
                Text(
                    title,
                    style = MaterialTheme.typography.caption1,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
            val meta = listOf(cached.views, cached.published).filter { it.isNotEmpty() }.joinToString(" · ")
            if (meta.isNotEmpty()) {
                item {
                    Text(
                        meta,
                        style = MaterialTheme.typography.caption3,
                        color = MaterialTheme.colors.secondary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            if (channelName.isNotEmpty() && cached.channelId.isNotEmpty()) {
                item {
                    Chip(
                        onClick = { onOpenChannel(cached.channelId) },
                        label = { Text(channelName, maxLines = 1) },
                        icon = { Icon(Icons.Filled.Person, contentDescription = null) },
                        colors = ChipDefaults.secondaryChipColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            item {
                Chip(
                    onClick = {
                        val v = if (cached.title.isNotEmpty()) cached
                        else cached.copy(title = title, channel = channelName)
                        inWatchLater = Store.toggleWatchLater(v)
                    },
                    label = { Text(if (inWatchLater) "Saved ✓" else "Watch Later") },
                    icon = { Icon(Icons.Filled.WatchLater, contentDescription = null) },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (audioBundle != null) {
                val current = audioBundle.audioTracks.firstOrNull { it.id == audioBundle.audioTrackId }
                item {
                    Chip(
                        onClick = { showAudio = !showAudio },
                        label = { Text("Audio language") },
                        secondaryLabel = { Text(current?.name.orEmpty(), maxLines = 1) },
                        icon = { Icon(Icons.Filled.Language, contentDescription = null) },
                        colors = ChipDefaults.secondaryChipColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (showAudio) {
                    items(audioBundle.audioTracks, key = { "audio-" + it.id }) { track ->
                        val selected = track.id == audioBundle.audioTrackId
                        val original = track.isOriginal && !track.name.contains("original", ignoreCase = true)
                        Chip(
                            onClick = {
                                showAudio = false
                                PlayerController.applyAudioTrack(track.id)
                            },
                            label = {
                                Text(
                                    track.name + (if (original) " (original)" else "") + (if (selected) "  ✓" else ""),
                                    maxLines = 2,
                                )
                            },
                            colors = if (selected) ChipDefaults.primaryChipColors() else ChipDefaults.secondaryChipColors(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
            item {
                Chip(
                    onClick = { onOpenComments(videoId) },
                    label = { Text("Comments") },
                    icon = { Icon(Icons.Filled.Comment, contentDescription = null) },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (related.isNotEmpty()) {
                item { SectionHeader("Up next") }
                items(related, key = { it.id }) { v ->
                    VideoCard(v) { NavCache.put(v); onOpenVideo(v.id) }
                }
            }
        }
    }
}
