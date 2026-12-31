package com.wateruse.weartube.player

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Tune
import androidx.compose.runtime.DisposableEffect
import androidx.wear.compose.material.InlineSlider
import com.wateruse.weartube.data.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.CircularProgressIndicator
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import coil3.compose.AsyncImage
import com.wateruse.weartube.ui.NavCache
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private fun formatTime(ms: Long): String {
    if (ms < 0) return "0:00"
    val totalSec = ms / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

private fun formatSpeed(speed: Float): String {
    val s = if (speed == speed.toInt().toFloat()) speed.toInt().toString()
    else "%.2f".format(speed).trimEnd('0').trimEnd('.')
    return "$s×"
}

private val speeds = listOf(1f, 1.25f, 1.5f, 2f, 0.75f)

private fun nextSpeed(current: Float): Float =
    speeds[(speeds.indexOfFirst { it == current }.coerceAtLeast(0) + 1) % speeds.size]

@Composable
private fun MenuTitle(text: String) {
    Text(text, style = MaterialTheme.typography.caption1, color = MaterialTheme.colors.primary)
}

@Composable
private fun ControlPill(text: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0x2EFFFFFF))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.caption2, color = Color.White)
    }
}

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(videoId: String, onOpenDetails: (String) -> Unit) {
    val context = LocalContext.current
    val activePlayer by PlayerController.playerFlow.collectAsState()
    val nowPlaying by PlayerController.nowPlaying.collectAsState()
    val isLoading by PlayerController.isLoading.collectAsState()
    val error by PlayerController.error.collectAsState()
    val choice by PlayerController.choice.collectAsState()
    val bundle by PlayerController.bundle.collectAsState()

    var controlsVisible by remember { mutableStateOf(true) }
    var showQuality by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var brightness by remember { mutableFloatStateOf(Settings.brightness) }
    val showSpeed = Settings.showSpeed
    var isPlaying by remember { mutableStateOf(true) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var speed by remember { mutableFloatStateOf(1f) }
    var scrubbing by remember { mutableStateOf(false) }
    var scrubFrac by remember { mutableFloatStateOf(0f) }
    val focusRequester = remember { FocusRequester() }
    val audio = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    // Saved with the back-stack entry: coming back from Details after autoplay
    // moved on must not restart the video this screen was opened with.
    var started by rememberSaveable(videoId) { mutableStateOf(false) }

    LaunchedEffect(videoId) {
        PlayerController.ensureService(context)
        val playing = PlayerController.nowPlaying.value?.id
        // always consumed, so an unused queue cannot attach itself to a later video
        val queued = NavCache.takeQueue()
        if (playing == null || (!started && playing != videoId)) {
            PlayerController.play(NavCache.video(videoId), queued)
        }
        started = true
        focusRequester.requestFocus()
    }

    // Re-claim rotary (bezel = volume) every time this screen becomes the top
    // destination again. A one-shot request at composition fires mid nav-transition,
    // while the outgoing screen (e.g. Details) still owns focus — its disposal then
    // clears focus and the bezel goes dead. ON_RESUME of the back-stack entry lands
    // after the transition settles.
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                try {
                    focusRequester.requestFocus()
                } catch (_: IllegalStateException) {
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // brightness applies to this screen only; leaving it restores the watch setting
    val activity = context as? Activity
    DisposableEffect(brightness) {
        fun apply(value: Float) {
            val window = activity?.window ?: return
            window.attributes = window.attributes.apply { screenBrightness = value }
        }
        apply(brightness)
        onDispose { apply(-1f) }
    }

    // with the button hidden there is no way back from 2x, so play at normal speed
    LaunchedEffect(activePlayer, showSpeed) {
        if (!showSpeed) activePlayer?.setPlaybackSpeed(1f)
    }

    // observe play state
    LaunchedEffect(Unit) {
        while (isActive) {
            PlayerController.player?.let { p ->
                isPlaying = p.isPlaying
                if (!scrubbing) positionMs = p.currentPosition
                durationMs = p.duration.coerceAtLeast(0)
                speed = p.playbackParameters.speed
            }
            delay(500)
        }
    }

    // auto-hide controls while playing
    LaunchedEffect(controlsVisible, isPlaying, scrubbing) {
        if (controlsVisible && isPlaying && !scrubbing) {
            delay(4000)
            controlsVisible = false
        }
    }

    val audioOnlyActive = choice?.height == 0

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onRotaryScrollEvent { ev ->
                val dir = if (ev.verticalScrollPixels > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI)
                true
            }
            .focusRequester(focusRequester)
            .focusable()
            .pointerInput(Unit) {
                detectTapGestures(onTap = { controlsVisible = !controlsVisible })
            }
    ) {
        if (!audioOnlyActive) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        setShutterBackgroundColor(android.graphics.Color.BLACK)
                        keepScreenOn = true
                    }
                },
                update = { view -> view.player = activePlayer },
                onRelease = { view -> view.player = null },
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            // audio mode: artwork + title, screen may sleep
            val v = nowPlaying
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (v != null && v.thumb.isNotEmpty()) {
                    AsyncImage(
                        model = v.thumb,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        alpha = 0.35f,
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        if (v?.music == true && v.title.isNotEmpty()) v.title
                        else bundle?.title ?: v?.title.orEmpty(),
                        style = MaterialTheme.typography.caption1,
                        textAlign = TextAlign.Center,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 24.dp),
                    )
                    Text(
                        if (v?.music == true && v.channel.isNotEmpty()) v.channel
                        else bundle?.channel ?: v?.channel.orEmpty(),
                        style = MaterialTheme.typography.caption3,
                        color = MaterialTheme.colors.secondary,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }

        if (isLoading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(indicatorColor = MaterialTheme.colors.primary)
            }
        }

        error?.let { msg ->
            Column(
                Modifier
                    .fillMaxSize()
                    // opaque: the video title and controls sit underneath and were
                    // legible through the old transparent panel, overlapping the text
                    .background(androidx.compose.ui.graphics.Color.Black)
                    .padding(horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    msg,
                    style = MaterialTheme.typography.caption1,
                    textAlign = TextAlign.Center,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
                Chip(
                    onClick = { PlayerController.play(nowPlaying?.takeIf { it.music } ?: NavCache.video(videoId)) },
                    label = { Text("Retry") },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }

        // quality picker overlay
        if (showQuality) {
            Column(
                Modifier
                    .fillMaxSize()
                    .background(Color(0xE6000000))
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 28.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("Quality", style = MaterialTheme.typography.caption1, color = MaterialTheme.colors.primary)
                bundle?.choices?.forEach { c ->
                    Chip(
                        onClick = {
                            showQuality = false
                            PlayerController.applyChoice(c)
                        },
                        label = {
                            Text(
                                c.label + if (choice == c) "  ✓" else "",
                                modifier = Modifier.fillMaxWidth(),
                                textAlign = TextAlign.Center,
                            )
                        },
                        colors = if (choice == c) ChipDefaults.primaryChipColors() else ChipDefaults.secondaryChipColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // player menu: speed, brightness, audio language
        if (showMenu) {
            BackHandler { showMenu = false }
            Column(
                Modifier
                    .fillMaxSize()
                    .background(Color(0xF2000000))
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MenuTitle("Brightness")
                InlineSlider(
                    // on "auto" the thumb rests in the middle
                    value = if (brightness < 0f) 0.5f else brightness,
                    onValueChange = {
                        brightness = it.coerceIn(0.05f, 1f)
                        Settings.brightness = brightness
                    },
                    steps = 8,
                    valueRange = 0.1f..1f,
                    segmented = false,
                    decreaseIcon = { Icon(Icons.Filled.Remove, contentDescription = "Darker") },
                    increaseIcon = { Icon(Icons.Filled.Add, contentDescription = "Brighter") },
                )
                if (brightness >= 0f) {
                    ControlPill("Auto brightness") {
                        brightness = -1f
                        Settings.brightness = -1f
                    }
                }
                if (showSpeed) {
                    MenuTitle("Speed")
                    Chip(
                        onClick = {
                            val next = nextSpeed(speed)
                            PlayerController.player?.setPlaybackSpeed(next)
                            speed = next
                        },
                        label = {
                            Text(formatSpeed(speed), modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                        },
                        colors = ChipDefaults.secondaryChipColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (nowPlaying?.music == true) {
                    MenuTitle("Quality")
                    ControlPill(choice?.let { if (it.height == 0) "Audio only" else it.label } ?: "…") {
                        showMenu = false
                        showQuality = true
                    }
                }
                MenuTitle("Audio language")
                val tracks = bundle?.audioTracks.orEmpty()
                if (tracks.size < 2) {
                    Text("Only one for this video", style = MaterialTheme.typography.caption3,
                        color = MaterialTheme.colors.secondary)
                } else {
                    tracks.forEach { track ->
                        val selected = track.id == bundle?.audioTrackId
                        val original = track.isOriginal && !track.name.contains("original", ignoreCase = true)
                        Chip(
                            onClick = { PlayerController.applyAudioTrack(track.id) },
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
                Chip(
                    onClick = { showMenu = false },
                    label = { Text("Done", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center) },
                    colors = ChipDefaults.primaryChipColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // controls overlay
        AnimatedVisibility(
            visible = controlsVisible && error == null && !showQuality && !showMenu,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(Modifier.fillMaxSize().background(Color(0x66000000))) {
                Text(
                    nowPlaying?.takeIf { it.music }?.title?.ifEmpty { null }
                        ?: bundle?.title ?: nowPlaying?.title.orEmpty(),
                    style = MaterialTheme.typography.caption2,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 22.dp)
                        .padding(horizontal = 36.dp),
                )

                Row(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // songs get previous/next; seeking is done on the bar below
                    val song = nowPlaying?.music == true
                    Button(
                        onClick = {
                            if (song) PlayerController.playPrevious()
                            else PlayerController.player?.let { it.seekTo((it.currentPosition - 10_000).coerceAtLeast(0)) }
                        },
                        colors = ButtonDefaults.secondaryButtonColors(),
                        modifier = Modifier.size(40.dp),
                    ) {
                        if (song) Icon(Icons.Filled.SkipPrevious, contentDescription = "Previous song")
                        else Icon(Icons.Filled.Replay10, contentDescription = "Back 10s")
                    }
                    Button(
                        onClick = {
                            PlayerController.player?.let { p ->
                                if (p.isPlaying) p.pause() else {
                                    if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
                                    p.play()
                                }
                            }
                        },
                        colors = ButtonDefaults.primaryButtonColors(),
                        modifier = Modifier.size(52.dp),
                    ) {
                        Icon(
                            if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play",
                        )
                    }
                    Button(
                        onClick = {
                            if (song) PlayerController.playNext()
                            else PlayerController.player?.let { it.seekTo(it.currentPosition + 10_000) }
                        },
                        colors = ButtonDefaults.secondaryButtonColors(),
                        modifier = Modifier.size(40.dp),
                    ) {
                        if (song) Icon(Icons.Filled.SkipNext, contentDescription = "Next song")
                        else Icon(Icons.Filled.Forward10, contentDescription = "Forward 10s")
                    }
                }

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 14.dp)
                        .padding(horizontal = 40.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // Scrub bar: drag OR tap to seek.
                    //
                    // This was tap-only, on a 14dp strip with no thumb — effectively
                    // un-hittable on a watch, and the controls hid after 4s while you
                    // were still aiming. Now: a 30dp touch target (the visual bar stays
                    // slim), a thumb that grows while dragging, live time preview, and
                    // the seek is issued on release so a drag across a long video does
                    // not fire dozens of seeks at a rate-limited stream.
                    val shownFrac = if (scrubbing) scrubFrac
                    else if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
                    else 0f
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(30.dp)
                            .pointerInput(durationMs) {
                                // Wear's swipe-to-dismiss owns horizontal drags, and it
                                // won the race against detectHorizontalDragGestures: a
                                // drag on the bar navigated back to Home instead of
                                // seeking (seen on the Ultra 2). Claiming the pointer on
                                // the very first DOWN — before any touch-slop threshold —
                                // keeps the gesture here. This also handles a plain tap,
                                // since a down/up with no movement seeks to that point.
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    if (durationMs <= 0) return@awaitEachGesture
                                    down.consume()
                                    scrubbing = true
                                    scrubFrac = (down.position.x / size.width).coerceIn(0f, 1f)
                                    while (true) {
                                        val ev = awaitPointerEvent()
                                        val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                                        scrubFrac = (c.position.x / size.width).coerceIn(0f, 1f)
                                        c.consume()
                                        if (!c.pressed) break
                                    }
                                    PlayerController.player?.seekTo((durationMs * scrubFrac).toLong())
                                    scrubbing = false
                                }
                            },
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(if (scrubbing) 6.dp else 4.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(Color(0x4DFFFFFF))
                        )
                        Box(
                            Modifier
                                .fillMaxWidth(shownFrac)
                                .height(if (scrubbing) 6.dp else 4.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(MaterialTheme.colors.primary)
                        )
                        // thumb, positioned at the played fraction
                        androidx.compose.foundation.layout.BoxWithConstraints(
                            Modifier.fillMaxWidth()
                        ) {
                            val thumb = if (scrubbing) 14.dp else 9.dp
                            Box(
                                Modifier
                                    .offset(x = (maxWidth - thumb) * shownFrac)
                                    .size(thumb)
                                    .clip(RoundedCornerShape(thumb / 2))
                                    .background(MaterialTheme.colors.primary)
                            )
                        }
                    }
                    Text(
                        if (scrubbing && durationMs > 0)
                            "${formatTime((durationMs * scrubFrac).toLong())} / ${formatTime(durationMs)}"
                        else "${formatTime(positionMs)} / ${formatTime(durationMs)}",
                        style = MaterialTheme.typography.caption3,
                        color = if (scrubbing) MaterialTheme.colors.primary else MaterialTheme.colors.secondary,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // songs get shuffle here; their quality moves into the menu
                        if (nowPlaying?.music == true) {
                            val shuffled by PlayerController.shuffle.collectAsState()
                            Button(
                                onClick = { PlayerController.setShuffle(!shuffled) },
                                colors = if (shuffled) ButtonDefaults.primaryButtonColors()
                                else ButtonDefaults.secondaryButtonColors(),
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    Icons.Filled.Shuffle,
                                    contentDescription = if (shuffled) "Shuffle on" else "Shuffle off",
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        } else {
                            ControlPill(
                                text = choice?.let { if (it.height == 0) "♪" else it.label } ?: "…",
                            ) { showQuality = true }
                        }
                        Button(
                            onClick = { showMenu = true },
                            colors = ButtonDefaults.secondaryButtonColors(),
                            modifier = Modifier.size(32.dp),
                        ) { Icon(Icons.Filled.Tune, contentDescription = "Player settings", modifier = Modifier.size(16.dp)) }
                        Button(
                            onClick = {
                                // the video actually playing, which autoplay may have changed
                                val playing = nowPlaying
                                if (playing != null) NavCache.put(playing)
                                onOpenDetails(playing?.id ?: videoId)
                            },
                            colors = ButtonDefaults.secondaryButtonColors(),
                            modifier = Modifier.size(32.dp),
                        ) { Icon(Icons.Filled.Info, contentDescription = "Details", modifier = Modifier.size(16.dp)) }
                    }
                }
            }
        }
    }
}
