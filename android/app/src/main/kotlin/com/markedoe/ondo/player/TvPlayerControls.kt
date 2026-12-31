package com.markedoe.ondo.player

import android.text.format.DateFormat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.FormatSize
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueryStats
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.tv.material3.Icon
import androidx.tv.material3.IconButton
import androidx.tv.material3.IconButtonDefaults
import androidx.tv.material3.ListItem
import androidx.tv.material3.ListItemDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Text
import com.markedoe.ondo.R
import com.markedoe.ondo.data.SubtitleSize
import com.markedoe.ondo.data.VideoScale
import com.markedoe.ondo.ui.theme.OndoColors
import com.markedoe.ondo.ui.tv.TvSwitchRow
import com.markedoe.ondo.ui.tv.TvTokens
import com.markedoe.ondo.ui.tv.tvRowColors
import java.text.NumberFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay


/**
 * The player's controls on a TV, drawn for the remote over Media3's video view (which still draws the picture, the
 * subtitles and the buffering spinner): the title at the top; at the bottom the progress bar (or LIVE) and a row of large
 * round buttons that turn white with the focus, each named beneath when the remote is on it; side panels for the
 * subtitles, the audio, the speed and More (the aspect ratio, the sleep timer, the statistics); for an episode, its
 * series' [episodes] in a row under the buttons (Down, or Episodes). Everything keeps clear of the 5 % the screen may crop (TV-OV). Playback
 * controls are not mirrored in a right-to-left language: they follow the video's time, left to right.
 */
@Composable
fun TvPlayerOverlay(
    player: Player,
    controls: PlayerControls,
    info: PlayerInfo,
    statisticsShown: Boolean,
    onToggleStatistics: () -> Unit,
    onReportProblem: () -> Unit,
    scale: VideoScale,
    onScale: (VideoScale) -> Unit,
    sleep: SleepTimer,
    modifier: Modifier = Modifier,
    channels: ChannelList? = null,
    onRestart: () -> Unit = {},
    onWatchLive: () -> Unit = {},
    subtitles: SubtitleSizing? = null,
    episodes: EpisodeList? = null,
    online: OnlineSubtitles? = null,
    sync: SubtitleSync? = null,
) {
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = controls.refresh(player)
        }
        controls.refresh(player)
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    val playPause = remember { FocusRequester() }
    val buttons = remember { PlayerPanel.entries.associateWith { FocusRequester() } }
    val episodesButton = remember { FocusRequester() }
    // Play/Pause takes the focus each time the controls come (the episode playing when they come with the Episodes
    // row); a closed panel gives it back to its button.
    LaunchedEffect(controls.shows) {
        if (controls.shown && controls.panel == null && !controls.episodesShown) takeFocus(playPause)
    }
    // The Episodes row closed (Up, Back): the remote goes back to its button.
    var episodesWereShown by remember { mutableStateOf(false) }
    LaunchedEffect(controls.episodesShown) {
        val closed = episodesWereShown && !controls.episodesShown
        episodesWereShown = controls.episodesShown
        if (closed && controls.shown && controls.panel == null) takeFocus(episodesButton)
    }
    var openPanel by remember { mutableStateOf<PlayerPanel?>(null) }
    LaunchedEffect(controls.panel) {
        val closed = openPanel
        openPanel = controls.panel
        // From a panel of More, back to More's button.
        if (controls.panel == null && closed != null && controls.shown) takeFocus(buttons.getValue(closed.parent ?: closed))
    }
    val seekBar = !info.live || controls.seekable
    // Subtitle sync leaves the film clear: neither the buttons nor the veil.
    val syncing = controls.panel == PlayerPanel.SUBTITLE_SYNC
    Box(modifier.fillMaxSize()) {
        AnimatedVisibility(visible = !syncing && (controls.shown || controls.peeking), enter = fadeIn(), exit = fadeOut()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .then(if (controls.shown) Modifier.testTag("tvPlayerControls") else if (controls.peeking) Modifier.testTag("tvPlayerPeek") else Modifier),
            ) {
                TopLines(info, clock = controls.clockMs.takeIf { controls.shown }, sleepEndsAt = sleep.endsAt, Modifier.align(Alignment.TopCenter))
                Column(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(0f to Color.Transparent, 0.45f to Color.Black.copy(alpha = 0.55f), 1f to Color.Black.copy(alpha = 0.85f)))
                        .padding(start = TvTokens.EdgeEnd, end = TvTokens.EdgeEnd, top = 72.dp, bottom = TvTokens.EdgeTop)
                        .subtitlesAbove(controls),
                ) {
                    // The video's time runs left to right in every language.
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        if (seekBar) {
                            SeekBar(player, controls, focusable = controls.shown, live = info.live, replay = info.replay)
                        } else {
                            LiveLine(info, controls.clockMs)
                        }
                        if (controls.shown) {
                            Spacer(Modifier.height(18.dp))
                            ButtonRow(player, controls, info, playPause, buttons, channels, onRestart, onWatchLive, episodes, episodesButton)
                        }
                    }
                    // Titles in the viewer's language, right to left in Arabic.
                    if (controls.shown && controls.episodesShown && episodes != null && episodes.seasons.isNotEmpty()) {
                        TvEpisodeRow(
                            episodes,
                            controls,
                            onPlaying = {
                                controls.hideEpisodes()
                                if (!player.playWhenReady || player.playbackState == Player.STATE_ENDED) player.play()
                            },
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                // Back on the left, forward on the right, as the bar, in every language.
                if (controls.skipped != 0) SkipBadge(controls.skipped, Modifier.align(if (controls.skipped < 0) AbsoluteAlignment.CenterLeft else AbsoluteAlignment.CenterRight))
            }
        }
        val panel = controls.panel.takeUnless { syncing }
        // A dim veil over the video and the controls while a panel is open.
        AnimatedVisibility(visible = panel != null, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)))
        }
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        AnimatedVisibility(
            visible = panel != null,
            enter = slideInHorizontally { if (rtl) -it else it } + fadeIn(),
            exit = slideOutHorizontally { if (rtl) -it else it } + fadeOut(),
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            // The last panel stays drawn while it slides out.
            var shownPanel by remember { mutableStateOf(panel ?: PlayerPanel.SUBTITLES) }
            if (panel != null) shownPanel = panel
            SidePanel(
                panel = shownPanel,
                open = panel != null,
                player = player,
                controls = controls,
                statisticsShown = statisticsShown,
                onToggleStatistics = onToggleStatistics,
                onReportProblem = {
                    controls.closePanel()
                    onReportProblem()
                },
                scale = scale,
                onScale = onScale,
                sleep = sleep,
                channels = channels,
                subtitles = subtitles,
                online = online,
                sync = sync,
            )
        }
        if (syncing && sync != null) TvSubtitleSyncLine(sync, controls, Modifier.align(Alignment.TopCenter))
    }
}

/** Requests the focus a few frames in a row: the item may still be coming on screen. */
internal suspend fun takeFocus(requester: FocusRequester) {
    repeat(20) {
        if (runCatching { requester.requestFocus() }.getOrDefault(false)) return
        delay(16)
    }
}

/**
 * The title and its line beneath, and the time of day while the controls are shown ([clock]), after the time the
 * sleep timer pauses the player ([sleepEndsAt]).
 */
@Composable
private fun TopLines(info: PlayerInfo, clock: Long?, sleepEndsAt: Long?, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.75f), 0.6f to Color.Black.copy(alpha = 0.35f), 1f to Color.Transparent))
            .padding(start = TvTokens.EdgeEnd, top = TvTokens.EdgeTop, end = TvTokens.EdgeEnd, bottom = 56.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(info.title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            info.subtitle?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.titleMedium, color = Color.White.copy(alpha = 0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (clock != null) {
            if (sleepEndsAt != null) {
                Spacer(Modifier.width(24.dp))
                Row(Modifier.semantics(mergeDescendants = true) {}.testTag("sleepEndsAt"), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Bedtime, contentDescription = stringResource(R.string.sleep_timer), tint = Color.White.copy(alpha = 0.8f), modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(clockText(sleepEndsAt), style = MaterialTheme.typography.titleMedium, color = Color.White.copy(alpha = 0.8f))
                }
            }
            Spacer(Modifier.width(24.dp))
            Text(clockText(clock), style = MaterialTheme.typography.titleLarge, color = Color.White.copy(alpha = 0.9f))
        }
    }
}

@Composable
private fun clockText(now: Long): String = DateFormat.getTimeFormat(LocalContext.current).format(Date(now))

/** A live channel: the LIVE badge, and the programme on now with its times and how far it is. */
@Composable
private fun LiveLine(info: PlayerInfo, now: Long) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        LiveBadge()
        val start = info.programmeStart
        val end = info.programmeEnd
        if (start != null && end != null && end > start) {
            val format = DateFormat.getTimeFormat(LocalContext.current)
            Text("${format.format(Date(start))} – ${format.format(Date(end))}", style = MaterialTheme.typography.titleSmall, color = Color.White.copy(alpha = 0.85f))
            Box(Modifier.weight(1f).height(4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.25f))) {
                Box(Modifier.fillMaxWidth(((now - start).toFloat() / (end - start)).coerceIn(0f, 1f)).height(4.dp).background(TvTokens.Accent))
            }
        }
    }
}

@Composable
private fun LiveBadge() {
    Row(
        Modifier.background(LiveRed, RoundedCornerShape(6.dp)).padding(horizontal = 10.dp, vertical = 3.dp).testTag("liveBadge"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(7.dp).background(Color.White, CircleShape))
        Text(stringResource(R.string.live_badge), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.ExtraBold, color = Color.White)
    }
}

/** A channel played from the provider's archive, not live. */
@Composable
private fun ReplayBadge() {
    Text(
        stringResource(R.string.replay_badge),
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.ExtraBold,
        color = Color.White,
        modifier = Modifier.border(1.5.dp, Color.White.copy(alpha = 0.7f), RoundedCornerShape(6.dp)).padding(horizontal = 10.dp, vertical = 3.dp).testTag("replayBadge"),
    )
}

internal val LiveRed = Color(0xFFE53935)

/**
 * The progress bar, with the part already loaded. With the focus, Left and Right move a target along it (faster while
 * held) and the player goes there once the remote stops, or on OK ([PlayerControls.scrub]); OK also plays from there
 * when the video is paused, the remote staying on the bar. A [live] stream that can go
 * back has it too, with LIVE; a channel played from its archive ([replay]) has REPLAY.
 */
@Composable
private fun SeekBar(player: Player, controls: PlayerControls, focusable: Boolean, live: Boolean, replay: Boolean) {
    var focused by remember { mutableStateOf(false) }
    val locale = LocalConfiguration.current.locales[0]
    val duration = controls.durationMs
    val target = controls.scrubMs
    val position = target ?: controls.positionMs
    val fraction = if (duration != null) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val buffered = if (duration != null) (controls.bufferedMs.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val elapsed = time(position, locale)
    val total = duration?.let { time(it, locale) }
    Column {
        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                .height(36.dp)
                .onFocusChanged { focused = it.isFocused }
                .onKeyEvent { event ->
                    if (!focused || event.type != KeyEventType.KeyDown) return@onKeyEvent false
                    when (event.key) {
                        Key.DirectionLeft, Key.DirectionRight -> {
                            controls.scrub(player, forward = event.key == Key.DirectionRight, repeat = event.nativeKeyEvent.repeatCount)
                            true
                        }
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                            // OK plays from the time chosen, the remote staying on the bar: the target if the player
                            // has not gone there yet, and play if paused. It never pauses: the move may already have
                            // been applied by itself ([PlayerControls.SCRUB_APPLY_MS]), unseen by the viewer.
                            controls.commitScrub(player)
                            if (!player.playWhenReady || player.playbackState == Player.STATE_ENDED) player.play()
                            controls.refresh(player)
                            controls.touch()
                            true
                        }
                        else -> false
                    }
                }
                .focusable(focusable)
                .semantics {
                    progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                    stateDescription = listOfNotNull(elapsed, total).joinToString(" / ")
                }
                .testTag("tvSeekBar"),
            contentAlignment = Alignment.CenterStart,
        ) {
            val barHeight = if (focused) 8.dp else 5.dp
            Box(Modifier.fillMaxWidth().height(barHeight).clip(CircleShape).background(Color.White.copy(alpha = if (focused) 0.32f else 0.22f))) {
                Box(Modifier.fillMaxWidth(buffered).height(barHeight).background(Color.White.copy(alpha = 0.35f)))
                Box(Modifier.fillMaxWidth(fraction).height(barHeight).background(TvTokens.Accent))
            }
            val thumb = if (focused) 22.dp else 12.dp
            val x = (maxWidth - thumb) * fraction
            Box(
                Modifier
                    .offset(x = x)
                    .size(thumb)
                    .background(if (focused) Color.White else TvTokens.Accent, CircleShape)
                    .then(if (focused) Modifier.border(4.dp, TvTokens.Accent.copy(alpha = 0.5f), CircleShape) else Modifier),
            )
            if (target != null) {
                // Where the player will go: the time above the thumb.
                Text(
                    elapsed,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = TvTokens.Ink,
                    modifier = Modifier
                        .offset(x = (x + thumb / 2 - 36.dp).coerceIn(0.dp, maxWidth - 72.dp), y = (-30).dp)
                        .width(72.dp)
                        .background(Color.White, RoundedCornerShape(8.dp))
                        .padding(vertical = 4.dp)
                        .wrapContentSize(Alignment.Center)
                        .testTag("seekTarget"),
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(elapsed, style = MaterialTheme.typography.titleSmall, color = Color.White, modifier = Modifier.testTag("elapsed"))
            Spacer(Modifier.weight(1f))
            // A live stream that can go back (timeshift): its bar, and LIVE.
            if (live) {
                LiveBadge()
                Spacer(Modifier.width(12.dp))
            }
            if (replay) {
                ReplayBadge()
                Spacer(Modifier.width(12.dp))
            }
            if (duration != null) {
                Text("−" + time((duration - position).coerceAtLeast(0), locale), style = MaterialTheme.typography.titleSmall, color = Color.White.copy(alpha = 0.75f), modifier = Modifier.testTag("remaining"))
            }
        }
    }
}

/** "1:02:03", "4:05", in the app's digits. */
internal fun time(ms: Long, locale: Locale): String {
    val seconds = ms / 1_000
    val (h, m, s) = Triple(seconds / 3_600, seconds / 60 % 60, seconds % 60)
    return if (h > 0) String.format(locale, "%d:%02d:%02d", h, m, s) else String.format(locale, "%d:%02d", m, s)
}

@Composable
private fun ButtonRow(
    player: Player,
    controls: PlayerControls,
    info: PlayerInfo,
    playPause: FocusRequester,
    buttons: Map<PlayerPanel, FocusRequester>,
    channels: ChannelList?,
    onRestart: () -> Unit,
    onWatchLive: () -> Unit,
    episodes: EpisodeList?,
    episodesButton: FocusRequester,
) {
    // Where the player cannot seek (a live channel, a film without an index), a skip would start the video over.
    val transport = controls.seekable
    val playing = controls.playWhenReady
    val hasEpisodes = episodes != null && episodes.seasons.isNotEmpty()
    Row(
        Modifier
            .fillMaxWidth()
            // A series: Down from the buttons opens the Episodes row.
            .onKeyEvent { event ->
                if (!hasEpisodes || event.type != KeyEventType.KeyDown || event.key != Key.DirectionDown) return@onKeyEvent false
                controls.showEpisodes()
                true
            }
            .focusGroup(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (transport) {
            RoundButton(Icons.Rounded.Replay10, stringResource(R.string.skip_back_10), tag = "tvSkipBack", labelAlignment = Alignment.TopStart) {
                controls.skip(player, -PlayerControls.SKIP_MS)
            }
        }
        RoundButton(
            if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            stringResource(if (playing) R.string.pause else R.string.play),
            tag = "tvPlayPause",
            size = LargeButton,
            labelAlignment = if (transport) Alignment.TopCenter else Alignment.TopStart,
            modifier = Modifier.focusRequester(playPause),
        ) {
            if (player.playWhenReady && player.playbackState != Player.STATE_ENDED) player.pause() else player.play()
            controls.touch()
        }
        if (transport) {
            RoundButton(Icons.Rounded.Forward10, stringResource(R.string.skip_forward_10), tag = "tvSkipForward") {
                controls.skip(player, PlayerControls.SKIP_MS)
            }
        }
        // The programme on now from its start, from the provider's archive; from a replay, back to the channel.
        if (info.live && info.canRestart) {
            RoundButton(Icons.Rounded.SkipPrevious, stringResource(R.string.restart_programme), tag = "tvRestart", onClick = onRestart)
        }
        if (info.replay) {
            RoundButton(Icons.Rounded.LiveTv, stringResource(R.string.back_to_live), tag = "tvWatchLive", onClick = onWatchLive)
        }
        Spacer(Modifier.weight(1f))
        // A series: its episodes, the next one a press away.
        if (hasEpisodes) {
            RoundButton(Icons.Rounded.VideoLibrary, stringResource(R.string.episodes), tag = "tvEpisodes", modifier = Modifier.focusRequester(episodesButton)) {
                controls.showEpisodes()
            }
        }
        // A live channel: the others, with what is on now (a mini-guide).
        if (channels != null) {
            RoundButton(Icons.AutoMirrored.Rounded.List, stringResource(R.string.channels), tag = "tvChannels", modifier = Modifier.focusRequester(buttons.getValue(PlayerPanel.CHANNELS))) {
                controls.open(PlayerPanel.CHANNELS)
            }
        }
        val subtitlesOn = !TrackChoices.noneSelected(controls.tracks, C.TRACK_TYPE_TEXT)
        RoundButton(Icons.Rounded.Subtitles, stringResource(R.string.subtitles), tag = "tvSubtitles", on = subtitlesOn, modifier = Modifier.focusRequester(buttons.getValue(PlayerPanel.SUBTITLES))) {
            controls.open(PlayerPanel.SUBTITLES)
        }
        RoundButton(Icons.Rounded.RecordVoiceOver, stringResource(R.string.audio), tag = "tvAudio", modifier = Modifier.focusRequester(buttons.getValue(PlayerPanel.AUDIO))) {
            controls.open(PlayerPanel.AUDIO)
        }
        if (!info.live) {
            RoundButton(Icons.Rounded.Speed, stringResource(R.string.speed), tag = "tvSpeed", on = controls.speed != 1f, modifier = Modifier.focusRequester(buttons.getValue(PlayerPanel.SPEED))) {
                controls.open(PlayerPanel.SPEED)
            }
        }
        RoundButton(Icons.Rounded.MoreHoriz, stringResource(R.string.more), tag = "tvMore", labelAlignment = Alignment.TopEnd, modifier = Modifier.focusRequester(buttons.getValue(PlayerPanel.MORE))) {
            controls.open(PlayerPanel.MORE)
        }
        // Last, whatever the stream lets the player do: away from what plays, and where Right held stops.
        LocalPlaybackReport.current?.let { report ->
            RoundButton(Icons.Rounded.Flag, stringResource(R.string.report_playback), tag = "reportPlayback", labelAlignment = Alignment.TopEnd, onClick = report)
        }
    }
}

/**
 * A large round button of the player: translucent, white with a dark icon when the remote is on it, its name beneath
 * then. [on] puts a white dot under it (subtitles on, another speed). The name may be wider than the button, which keeps
 * its width all the same: no button moves as the remote goes along them. [labelAlignment] keeps the first and last
 * names inside the screen.
 */
@Composable
private fun RoundButton(
    icon: ImageVector,
    label: String,
    tag: String,
    modifier: Modifier = Modifier,
    size: Dp = 56.dp,
    on: Boolean = false,
    labelAlignment: Alignment = Alignment.TopCenter,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Box(Modifier.size(width = size, height = LargeButton + 30.dp)) {
        IconButton(
            onClick = onClick,
            modifier = modifier
                .align(Alignment.TopCenter)
                .padding(top = (LargeButton - size) / 2)
                .size(size)
                .onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = label }
                .testTag(tag),
            scale = IconButtonDefaults.scale(focusedScale = 1.12f),
            shape = IconButtonDefaults.shape(CircleShape),
            colors = IconButtonDefaults.colors(
                containerColor = Color.White.copy(alpha = 0.14f),
                contentColor = Color.White,
                focusedContainerColor = Color.White,
                focusedContentColor = TvTokens.Ink,
            ),
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(size * 0.5f))
        }
        if (on) Box(Modifier.align(Alignment.TopCenter).padding(top = LargeButton + 3.dp).size(5.dp).background(TvTokens.Accent, CircleShape))
        if (focused) {
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
                maxLines = 1,
                modifier = Modifier.align(labelAlignment).padding(top = LargeButton + 8.dp).wrapContentSize(unbounded = true, align = labelAlignment),
            )
        }
    }
}

/** Play/Pause; the other buttons are a little smaller. */
private val LargeButton = 64.dp

/** After a skip with the controls hidden: the skip's icon on its side of the screen, for a moment. */
@Composable
private fun SkipBadge(direction: Int, modifier: Modifier = Modifier) {
    Box(
        modifier
            .padding(horizontal = TvTokens.EdgeEnd + 48.dp)
            .size(88.dp)
            .background(Color.Black.copy(alpha = 0.5f), CircleShape)
            .testTag("tvSkipBadge"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(if (direction < 0) Icons.Rounded.Replay10 else Icons.Rounded.Forward10, contentDescription = null, tint = Color.White, modifier = Modifier.size(48.dp))
    }
}

/** The side panel of [panel], on the end side, the remote kept inside it until Back. */
@Composable
private fun SidePanel(
    panel: PlayerPanel,
    open: Boolean,
    player: Player,
    controls: PlayerControls,
    statisticsShown: Boolean,
    onToggleStatistics: () -> Unit,
    onReportProblem: () -> Unit,
    scale: VideoScale,
    onScale: (VideoScale) -> Unit,
    sleep: SleepTimer,
    channels: ChannelList?,
    subtitles: SubtitleSizing?,
    online: OnlineSubtitles?,
    sync: SubtitleSync?,
) {
    val first = remember(panel) { FocusRequester() }
    Surface(
        modifier = Modifier
            .fillMaxHeight()
            .width(400.dp)
            // The remote stays in the panel: Back closes it.
            .focusProperties { onExit = { if (controls.panel != null && controls.panel != PlayerPanel.SUBTITLE_SYNC) cancelFocusChange() } }
            .focusGroup()
            .then(if (open) Modifier.testTag("tvTrackPanel") else Modifier),
        shape = RectangleShape,
        colors = SurfaceDefaults.colors(containerColor = OndoColors.SurfaceHigh.copy(alpha = 0.97f), contentColor = Color.White),
    ) {
        val title = when (panel) {
            PlayerPanel.SUBTITLES -> R.string.subtitles
            PlayerPanel.AUDIO -> R.string.audio
            PlayerPanel.SPEED -> R.string.speed
            PlayerPanel.MORE -> R.string.more
            PlayerPanel.ASPECT -> R.string.aspect_ratio
            PlayerPanel.SUBTITLE_SIZE -> R.string.subtitle_size
            PlayerPanel.SLEEP -> R.string.sleep_timer
            PlayerPanel.CHANNELS -> R.string.channels
            PlayerPanel.ONLINE_SUBTITLES -> R.string.online_subtitles
            PlayerPanel.SUBTITLE_SYNC -> R.string.subtitle_sync
        }
        Column(Modifier.fillMaxSize().padding(start = 28.dp, top = TvTokens.EdgeTop + 16.dp, end = TvTokens.EdgeEnd, bottom = TvTokens.EdgeTop)) {
            Text(stringResource(title), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 12.dp, bottom = 16.dp))
            val words = trackWords()
            val locale = LocalConfiguration.current.locales[0]
            val type = if (panel == PlayerPanel.SUBTITLES) C.TRACK_TYPE_TEXT else C.TRACK_TYPE_AUDIO
            val choices = if (panel == PlayerPanel.SUBTITLES || panel == PlayerPanel.AUDIO) TrackChoices.of(controls.tracks, type, words, locale) else emptyList()
            val channelChoices = remember(panel, open) { if (panel == PlayerPanel.CHANNELS && open) channels?.load().orEmpty() else emptyList() }
            // Again when the tracks come (the line saying there are none goes, and had the focus).
            LaunchedEffect(panel, open, choices.isEmpty()) { if (open) takeFocus(first) }
            // The search starts as its panel opens; the remote goes to its first row again when the list changes.
            LaunchedEffect(panel, open) { if (open && panel == PlayerPanel.ONLINE_SUBTITLES) online?.start() }
            LaunchedEffect(panel, open, online?.choosingLanguage) { if (open && panel == PlayerPanel.ONLINE_SUBTITLES) takeFocus(first) }
            // The list opens on the row in use: a row far down a long list is not drawn yet, and could not take the focus.
            val selectedRow = when (panel) {
                // Back from Subtitle sync: on its row, after the tracks.
                PlayerPanel.SUBTITLES -> if (controls.cameBackFrom == PlayerPanel.SUBTITLE_SYNC) choices.size + 1 else choices.indexOfFirst { it.selected } + 1
                PlayerPanel.SUBTITLE_SYNC -> 0
                PlayerPanel.AUDIO -> choices.indexOfFirst { it.selected }.coerceAtLeast(0)
                PlayerPanel.SPEED -> SPEEDS.indexOf(controls.speed).takeIf { it >= 0 } ?: SPEEDS.indexOf(1f)
                PlayerPanel.MORE -> 0
                PlayerPanel.ASPECT -> scale.ordinal
                PlayerPanel.SUBTITLE_SIZE -> subtitles?.size?.ordinal ?: 0
                PlayerPanel.SLEEP -> SLEEP_CHOICES.indexOf(sleep.minutes).coerceAtLeast(0)
                PlayerPanel.CHANNELS -> channelChoices.indexOfFirst { it.playing }.coerceAtLeast(0)
                // The language list opens on the language searched.
                PlayerPanel.ONLINE_SUBTITLES -> if (online?.choosingLanguage == true) onlineLanguageCodes(locale).indexOf(online.languages.first()).coerceAtLeast(0) else 0
            }
            val list = remember(panel, online?.choosingLanguage) { LazyListState(firstVisibleItemIndex = selectedRow) }
            LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = PaddingValues(vertical = 4.dp)) {
                when (panel) {
                    PlayerPanel.SUBTITLES, PlayerPanel.AUDIO -> tracks(player, controls, type, choices, first, online, sync)
                    PlayerPanel.SPEED -> speeds(player, controls, locale, first)
                    PlayerPanel.MORE -> more(controls, scale, subtitles, sleep, statisticsShown, onToggleStatistics, onReportProblem, first)
                    PlayerPanel.ASPECT -> scales(controls, scale, onScale, first)
                    PlayerPanel.SUBTITLE_SIZE -> subtitles?.let { sizes(controls, it, first) }
                    PlayerPanel.SLEEP -> sleeps(controls, sleep, first)
                    PlayerPanel.CHANNELS -> channelRows(controls, channelChoices, first) { id -> channels?.onChoose?.invoke(id) }
                    PlayerPanel.ONLINE_SUBTITLES -> online?.let { onlineRows(it, locale, words, first) }
                    PlayerPanel.SUBTITLE_SYNC -> Unit
                }
            }
        }
    }
}

/**
 * Subtitles → Search online…: the language searched (OK changes it), then what the services found, the viewer's
 * language first; OK on one downloads it and shows it.
 */
private fun LazyListScope.onlineRows(online: OnlineSubtitles, locale: Locale, words: TrackWords, first: FocusRequester) {
    if (!online.configured) {
        item(key = "onlineHint") {
            // With no row to choose, the line keeps the remote in the panel.
            Text(
                stringResource(R.string.online_subtitles_no_service),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.focusRequester(first).focusable().padding(horizontal = 16.dp, vertical = 12.dp).testTag("onlineHint"),
            )
        }
        return
    }
    if (online.choosingLanguage) {
        val codes = onlineLanguageCodes(locale)
        codes.forEachIndexed { index, code ->
            item(key = "language-$code") {
                val selected = code == online.languages.first()
                ChoiceRow(onlineLanguage(code, locale), null, selected, tag = "onlineLanguage-$code", modifier = if (selected || (index == 0 && online.languages.first() !in codes)) Modifier.focusRequester(first) else Modifier) { online.chooseLanguage(code) }
            }
        }
        return
    }
    item(key = "onlineQuery") {
        Text(online.hint.label(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).testTag("onlineQuery"))
    }
    item(key = "onlineLanguages") {
        MoreRow(stringResource(R.string.online_subtitles_language), online.languages.joinToString(", ") { onlineLanguage(it, locale) }, Icons.Rounded.Language, tag = "onlineLanguages", modifier = Modifier.focusRequester(first)) {
            online.choosingLanguage = true
        }
    }
    onlineStatus(online).forEach { (key, text) ->
        item(key = key) {
            Text(text(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag(key))
        }
    }
    online.results.forEachIndexed { index, subtitle ->
        item(key = "online-${subtitle.id}") {
            ChoiceRow(onlineLanguage(subtitle.language, locale), onlineDetail(subtitle, words), selected = false, tag = "onlineResult-$index") { online.choose(subtitle) }
        }
    }
}

@Composable
internal fun trackWords(): TrackWords {
    val resources = LocalResources.current
    return TrackWords(
        track = { resources.getString(R.string.track_number, it) },
        forced = stringResource(R.string.track_forced),
        hearingImpaired = stringResource(R.string.track_hearing_impaired),
        commentary = stringResource(R.string.track_commentary),
        audioDescription = stringResource(R.string.track_audio_description),
        mono = stringResource(R.string.track_mono),
        stereo = stringResource(R.string.track_stereo),
        unsupported = stringResource(R.string.track_unsupported),
    )
}

private fun LazyListScope.tracks(player: Player, controls: PlayerControls, type: Int, choices: List<TrackChoice>, first: FocusRequester, online: OnlineSubtitles? = null, sync: SubtitleSync? = null) {
    val off = choices.none { it.selected }
    val choose = { choice: TrackChoice? ->
        TrackChoices.choose(player, type, choice)
        controls.closePanel()
    }
    // Subtitle sync has something to move only while a track shows.
    val syncs = type == C.TRACK_TYPE_TEXT && sync != null && !off
    val backOnSync = syncs && controls.cameBackFrom == PlayerPanel.SUBTITLE_SYNC
    if (type == C.TRACK_TYPE_TEXT) {
        item(key = "off") {
            ChoiceRow(stringResource(R.string.off), null, selected = off, tag = "trackOff", modifier = if (off) Modifier.focusRequester(first) else Modifier) { choose(null) }
        }
    }
    choices.forEachIndexed { index, choice ->
        item(key = "track-$index") {
            val focusFirst = (choice.selected && !backOnSync) || (type == C.TRACK_TYPE_AUDIO && index == 0 && choices.none { it.selected })
            // A track this device cannot show keeps its row (the remote passes over it); OK does nothing.
            ChoiceRow(choice.name, choice.detail, selected = choice.selected, tag = "track-$index", modifier = if (focusFirst) Modifier.focusRequester(first) else Modifier) { if (choice.available) choose(choice) }
        }
    }
    if (type == C.TRACK_TYPE_AUDIO) {
        choices.firstOrNull { it.selected }?.let { selected -> item(key = "audioRoute") { AudioRouteLine(player, selected) } }
    }
    if (syncs && sync != null) {
        item(key = "subtitleSync") {
            MoreRow(stringResource(R.string.subtitle_sync), subtitleSyncValue(sync.offsetMs), Icons.Rounded.Sync, tag = "subtitleSync", modifier = if (backOnSync) Modifier.focusRequester(first) else Modifier) { controls.open(PlayerPanel.SUBTITLE_SYNC) }
        }
    }
    // Below the stream's own tracks (or the line saying it has none): the subtitle services.
    if (type == C.TRACK_TYPE_TEXT && online != null) {
        item(key = "searchOnline") {
            MoreRow(stringResource(R.string.search_online), online.hint.label(), Icons.Rounded.Search, tag = "searchOnline") { controls.open(PlayerPanel.ONLINE_SUBTITLES) }
        }
    }
    if (choices.isEmpty()) {
        item(key = "none") {
            val hint = when {
                controls.tracks.isEmpty -> R.string.tracks_pending
                type == C.TRACK_TYPE_TEXT -> R.string.no_subtitles
                else -> R.string.no_audio
            }
            // With no row to choose, the line itself keeps the remote in the panel (Subtitles has Off).
            val holdsFocus = type == C.TRACK_TYPE_AUDIO
            Text(
                stringResource(hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .then(if (holdsFocus) Modifier.focusRequester(first).focusable() else Modifier)
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .testTag("tracksHint"),
            )
        }
    }
}

/** Under the audio tracks: whether the chosen one goes as it is to the TV or amplifier, or is decoded here. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun AudioRouteLine(player: Player, selected: TrackChoice) {
    val context = LocalContext.current
    val format = selected.group.getTrackFormat(selected.index)
    val attributes = player.audioAttributes
    val route = remember(format, attributes) {
        TrackChoices.route(format, androidx.media3.exoplayer.audio.AudioCapabilities.getCapabilities(context, attributes, null, emptyList()), attributes)
    } ?: return
    Text(
        stringResource(if (route == AudioRoute.AS_IS) R.string.audio_as_is else R.string.audio_decoded),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp).testTag("audioRoute"),
    )
}

internal val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)

private fun LazyListScope.speeds(player: Player, controls: PlayerControls, locale: Locale, first: FocusRequester) {
    val numbers = NumberFormat.getNumberInstance(locale)
    SPEEDS.forEach { speed ->
        item(key = "speed-$speed") {
            val selected = controls.speed == speed
            // Another speed than these (set elsewhere): the remote starts on Normal.
            val focusFirst = selected || (speed == 1f && controls.speed !in SPEEDS)
            val label = if (speed == 1f) stringResource(R.string.speed_normal) else numbers.format(speed) + "×"
            ChoiceRow(label, null, selected = selected, tag = "speed-$speed", modifier = if (focusFirst) Modifier.focusRequester(first) else Modifier) {
                player.setPlaybackSpeed(speed)
                controls.closePanel()
            }
        }
    }
}

private fun LazyListScope.more(
    controls: PlayerControls,
    scale: VideoScale,
    subtitles: SubtitleSizing?,
    sleep: SleepTimer,
    statisticsShown: Boolean,
    onToggleStatistics: () -> Unit,
    onReportProblem: () -> Unit,
    first: FocusRequester,
) {
    // The remote starts on the first row, or on the row of the panel Back came from.
    val back = controls.cameBackFrom
    val focusSleep = back == PlayerPanel.SLEEP
    val focusSize = back == PlayerPanel.SUBTITLE_SIZE && subtitles != null
    item(key = "aspect") {
        MoreRow(stringResource(R.string.aspect_ratio), stringResource(scale.label), Icons.Rounded.AspectRatio, tag = "tvAspect", modifier = if (!focusSleep && !focusSize) Modifier.focusRequester(first) else Modifier) {
            controls.open(PlayerPanel.ASPECT)
        }
    }
    if (subtitles != null) {
        item(key = "subtitleSize") {
            MoreRow(stringResource(R.string.subtitle_size), stringResource(subtitles.size.label), Icons.Rounded.FormatSize, tag = "tvSubtitleSize", modifier = if (focusSize) Modifier.focusRequester(first) else Modifier) {
                controls.open(PlayerPanel.SUBTITLE_SIZE)
            }
        }
    }
    item(key = "sleep") {
        val value = sleep.endsAt?.let { stringResource(R.string.sleep_ends_at, clockText(it)) } ?: stringResource(R.string.off)
        MoreRow(stringResource(R.string.sleep_timer), value, Icons.Rounded.Bedtime, tag = "tvSleep", modifier = if (focusSleep) Modifier.focusRequester(first) else Modifier) {
            controls.open(PlayerPanel.SLEEP)
        }
    }
    item(key = "statistics") {
        TvSwitchRow(
            title = stringResource(R.string.stream_statistics),
            subtitle = null,
            checked = statisticsShown,
            onChange = { onToggleStatistics() },
            icon = Icons.Rounded.QueryStats,
            modifier = Modifier.testTag("statisticsToggle"),
        )
    }
    controls.previousVersion?.let { previous ->
        item(key = "previousVersion") {
            MoreRow(stringResource(R.string.back_to_previous_version), previous.label, Icons.Rounded.Replay, tag = "tvPreviousVersion") {
                controls.closePanel()
                previous.onBack()
            }
        }
    }
    item(key = "report") {
        ListItem(
            selected = false,
            onClick = onReportProblem,
            headlineContent = { Text(stringResource(R.string.report_problem), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingContent = { Icon(Icons.Rounded.BugReport, contentDescription = null, modifier = Modifier.size(24.dp)) },
            modifier = Modifier.testTag("reportProblem"),
            colors = tvRowColors(),
            shape = ListItemDefaults.shape(RoundedCornerShape(14.dp)),
            scale = ListItemDefaults.scale(focusedScale = 1.02f),
        )
    }
}

private fun LazyListScope.sizes(controls: PlayerControls, subtitles: SubtitleSizing, first: FocusRequester) {
    SubtitleSize.entries.forEach { option ->
        item(key = "size-$option") {
            val selected = option == subtitles.size
            ChoiceRow(stringResource(option.label), null, selected = selected, tag = "size-${option.name}", modifier = if (selected) Modifier.focusRequester(first) else Modifier) {
                subtitles.onChange(option)
                controls.closePanel()
            }
        }
    }
}

private fun LazyListScope.scales(controls: PlayerControls, scale: VideoScale, onScale: (VideoScale) -> Unit, first: FocusRequester) {
    VideoScale.entries.forEach { option ->
        item(key = "scale-$option") {
            val selected = option == scale
            ChoiceRow(stringResource(option.label), null, selected = selected, tag = "scale-${option.name}", modifier = if (selected) Modifier.focusRequester(first) else Modifier) {
                onScale(option)
                controls.closePanel()
            }
        }
    }
}

/** Off, then the minutes of [SleepTimer.CHOICES]. */
internal val SLEEP_CHOICES: List<Int?> = listOf(null) + SleepTimer.CHOICES

private fun LazyListScope.sleeps(controls: PlayerControls, sleep: SleepTimer, first: FocusRequester) {
    SLEEP_CHOICES.forEach { minutes ->
        val tag = "sleep-${minutes ?: "off"}"
        item(key = tag) {
            val selected = sleep.minutes == minutes
            val name = if (minutes == null) stringResource(R.string.off) else stringResource(R.string.sleep_minutes, minutes)
            ChoiceRow(name, null, selected = selected, tag = tag, modifier = if (selected) Modifier.focusRequester(first) else Modifier) {
                sleep.set(minutes)
                controls.closePanel()
            }
        }
    }
}

private fun LazyListScope.channelRows(controls: PlayerControls, choices: List<ChannelChoice>, first: FocusRequester, onChoose: (String) -> Unit) {
    choices.forEachIndexed { index, channel ->
        item(key = "channel-${channel.id}") {
            val focusFirst = channel.playing || (index == 0 && choices.none { it.playing })
            ChoiceRow(channel.label, channel.now, selected = channel.playing, tag = "channel-${channel.id}", modifier = if (focusFirst) Modifier.focusRequester(first) else Modifier) {
                controls.closePanel()
                if (!channel.playing) onChoose(channel.id)
            }
        }
    }
}

/** A row of More that opens a panel: what it sets, its value beneath. */
@Composable
private fun MoreRow(title: String, value: String, icon: ImageVector, tag: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    ListItem(
        selected = false,
        onClick = onClick,
        headlineContent = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(value, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingContent = { Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp)) },
        trailingContent = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, modifier = Modifier.size(22.dp)) },
        modifier = modifier.testTag(tag),
        colors = tvRowColors(),
        shape = ListItemDefaults.shape(RoundedCornerShape(14.dp)),
        scale = ListItemDefaults.scale(focusedScale = 1.02f),
    )
}

/** A row of a panel: the choice, what tells it apart, a tick on the one in use. */
@Composable
private fun ChoiceRow(name: String, detail: String?, selected: Boolean, tag: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    ListItem(
        selected = selected,
        onClick = onClick,
        headlineContent = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = detail?.let { { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) } },
        trailingContent = { if (selected) Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(22.dp)) },
        modifier = modifier.semantics { this.selected = selected }.testTag(tag),
        colors = tvRowColors(),
        shape = ListItemDefaults.shape(RoundedCornerShape(14.dp)),
        scale = ListItemDefaults.scale(focusedScale = 1.02f),
    )
}
