package com.wateruse.weartube.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import com.wateruse.weartube.data.Repo
import kotlinx.coroutines.launch

@Composable
fun ForYouScreen(onOpenVideo: (String) -> Unit, onHome: () -> Unit) {
    val state = rememberScalingLazyListState(initialCenterItemIndex = 0)
    val scope = rememberCoroutineScope()
    var feed by remember { mutableStateOf(Repo.lastFeed) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    suspend fun load(reload: Boolean) {
        loading = true
        failed = false
        try {
            var next = if (reload || feed == null) Repo.homeFeed() else feed
            feed = next
            // the first page is only a handful of videos
            if (next != null && next.forYou.size < 12 && next.forYouMore.isNotEmpty()) {
                next = Repo.moreForYou()
                feed = next
            }
        } catch (_: Exception) {
            failed = true
        }
        loading = false
    }

    LaunchedEffect(Unit) { load(reload = false) }

    Scaffold(
        timeText = { TimeText() },
        positionIndicator = { PositionIndicator(scalingLazyListState = state) },
    ) {
        ScalingLazyColumn(
            state = state,
            contentPadding = PaddingValues(top = 28.dp, bottom = 28.dp, start = 8.dp, end = 8.dp),
            autoCentering = null,
        ) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onHome,
                        colors = ButtonDefaults.secondaryButtonColors(),
                        modifier = Modifier.size(38.dp),
                    ) { Icon(Icons.Filled.Subscriptions, contentDescription = "Subscriptions") }
                    Button(
                        onClick = { if (!loading) scope.launch { load(reload = true) } },
                        colors = ButtonDefaults.secondaryButtonColors(),
                        modifier = Modifier.size(38.dp),
                    ) { Icon(Icons.Filled.Refresh, contentDescription = "Refresh") }
                }
            }
            item { SectionHeader("For you") }
            val list = feed?.forYou.orEmpty()
            items(list, key = { it.id }) { v ->
                VideoCard(v) { NavCache.put(v); onOpenVideo(v.id) }
            }
            when {
                loading -> item { CenteredSpinner() }
                failed -> item { ErrorRetry("Couldn't load videos") { scope.launch { load(reload = true) } } }
                list.isEmpty() -> item {
                    Text("Watch a few videos first.", textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                }
                feed?.forYouMore?.isNotEmpty() == true -> item {
                    MoreChip(false) {
                        scope.launch {
                            loading = true
                            feed = Repo.moreForYou()
                            loading = false
                        }
                    }
                }
            }
        }
    }
}
