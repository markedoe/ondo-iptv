package com.markedoe.ondo.ui

import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.tracing.trace
import com.markedoe.ondo.core.TextNormalizer
import com.markedoe.ondo.core.library.CarouselRotation
import com.markedoe.ondo.core.library.FilmVersions
import com.markedoe.ondo.core.library.RecentReleases
import com.markedoe.ondo.core.library.RowOrder
import com.markedoe.ondo.core.library.SeriesVersions
import com.markedoe.ondo.core.library.MetadataKey
import com.markedoe.ondo.core.library.RatingFill
import com.markedoe.ondo.core.library.TitleMetadata
import com.markedoe.ondo.core.library.TrendingMatch
import com.markedoe.ondo.core.library.VersionWords
import com.markedoe.ondo.core.model.EpgProgram
import com.markedoe.ondo.core.model.Episode
import com.markedoe.ondo.core.model.MediaDetails
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.core.model.PlaylistContent
import com.markedoe.ondo.core.model.Profile
import com.markedoe.ondo.core.model.Series
import com.markedoe.ondo.core.model.SeriesDetails
import com.markedoe.ondo.data.CarouselDay
import com.markedoe.ondo.data.HomeSnapshot
import com.markedoe.ondo.data.ItemKind
import com.markedoe.ondo.data.LaunchMarks
import com.markedoe.ondo.data.LoadError
import com.markedoe.ondo.data.OndoRepository
import com.markedoe.ondo.data.OndoState
import com.markedoe.ondo.data.PosterSort
import com.markedoe.ondo.data.Reminder
import com.markedoe.ondo.data.SyncDevice
import com.markedoe.ondo.data.WatchEntry
import com.markedoe.ondo.data.identity
import com.markedoe.ondo.diagnostics.Diag
import com.markedoe.ondo.diagnostics.DiagEvent
import com.markedoe.ondo.diagnostics.Title
import com.markedoe.ondo.diagnostics.Word
import com.markedoe.ondo.player.PlayRequest
import com.markedoe.ondo.ui.components.HeroPage
import com.markedoe.ondo.ui.model.PersonRow
import com.markedoe.ondo.ui.model.ChannelRow
import com.markedoe.ondo.ui.model.ShowcaseItem
import com.markedoe.ondo.ui.model.TitleHeader
import com.markedoe.ondo.ui.screens.GuideUiState
import com.markedoe.ondo.ui.screens.HomeUiState
import com.markedoe.ondo.ui.screens.LiveUiState
import com.markedoe.ondo.ui.screens.MyListUiState
import com.markedoe.ondo.ui.screens.PlaylistForm
import com.markedoe.ondo.ui.screens.SearchFilters
import com.markedoe.ondo.ui.screens.SearchUiState
import com.markedoe.ondo.ui.screens.VodUiState
import com.markedoe.ondo.ui.screens.RowOrderUiState
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingCommand
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Live TV filter: one category, the favourites, or everything. No filter at all (null in [OndoViewModel.liveFilter]):
 * the viewer has chosen nothing yet, and Live TV opens on My List, or on all channels while My List has none.
 */
data class LiveFilter(val categoryId: String? = null, val favoritesOnly: Boolean = false)

/**
 * Screen states derived from [OndoRepository.state], computed off the main thread, and the user's
 * actions. Playback requests come out of [playRequests] (the activity starts the player).
 */
@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class OndoViewModel(
    private val repository: OndoRepository,
    labels: Labels,
    private val clock: () -> Long = System::currentTimeMillis,
    private val computation: CoroutineDispatcher = Dispatchers.Default,
    /** The time, every minute: "now on" and progress of live programmes. */
    private val minutes: Flow<Long> = everyMinute(clock),
    /** Keeps the picture at this address on the device, ahead of the start that shows it. */
    private val keepPicture: (String) -> Unit = {},
    /** The time since the device started, in ms, which setting its clock does not change. */
    private val elapsed: () -> Long = { System.nanoTime() / 1_000_000 },
) : ViewModel() {
    val state: StateFlow<OndoState> = repository.state

    /**
     * The screens' states are worked out while a screen shows them, and 5 seconds more (a rotation, another tab); not under
     * the player: a film starting shares the processor and the memory with nothing. Picture in picture leaves a screen that
     * shows them, which goes on.
     */
    private val sharing = SharingStarted { shown ->
        combine(shown, repository.playerOpenNow) { count, player -> if (count > 0) 0 else if (player) 1 else 2 }
            .distinctUntilChanged()
            .transformLatest { step ->
                if (step == 0) {
                    emit(SharingCommand.START)
                } else {
                    if (step == 2) delay(5_000)
                    emit(SharingCommand.STOP)
                }
            }
            .dropWhile { it != SharingCommand.START }
            .distinctUntilChanged()
    }

    private val labels = MutableStateFlow(labels)

    /** The words and locale of the app's language, again after the language changes (the view model stays). */
    fun setLabels(labels: Labels) {
        this.labels.value = labels
    }

    /** Changes when the carousel's fill brought release dates ([fillCarouselReleases]): Home reads what was kept again. */
    private val carouselVersion = MutableStateFlow(0)

    /**
     * What TMDb said of a catalogue's titles and the device kept ([facts]: votes and release dates included), and the
     * catalogue it was read for ([content]; null: not read yet). Home tells "not read for this catalogue yet" from "none".
     */
    private class Kept(content: PlaylistContent?, val facts: Map<String, TitleMetadata>) {
        private val known = content?.let(::Known)
        val content: PlaylistContent? get() = known?.content

        /** Read for a catalogue with titles or channels, the one on screen or one before it. */
        val isRead: Boolean get() = known?.isEmpty == false
    }

    /**
     * Which catalogue something was made for, told by identity, without holding it: a refresh replaces a catalogue, and the
     * one before (tens of megabytes) must leave a TV's memory at once.
     */
    private class Known(content: PlaylistContent) {
        private val reference = java.lang.ref.WeakReference(content)
        val isEmpty = content.isEmpty
        val content: PlaylistContent? get() = reference.get()
    }

    /**
     * The last of [keptFacts] read, whoever read it: a screen that starts watching again (a tab opened anew) has it at
     * once for the same catalogue, rather than nothing until it is read again.
     */
    @Volatile private var latestKept: Kept? = null

    /** What TMDb said of the catalogue's titles and the device kept, again as more is kept; empty until read. */
    private val keptFacts: Flow<Kept> =
        combine(state.distinctUntilChanged { old, new -> old.content === new.content && old.tmdbRatings === new.tmdbRatings }, carouselVersion) { state, _ -> state }
            .mapLatest { current ->
                // The first read for a catalogue is part of getting it ready ([sortingNow]); a later one (more kept) is not.
                val first = !current.content.isEmpty && latestKept?.content !== current.content
                sorting(first) { Kept(current.content, repository.keptPosterFacts()).also { kept -> latestKept = kept } }
            }
            .onStart { emit(Kept(null, emptyMap())) }

    /**
     * How many pieces of work are getting a catalogue ready now (its films and series grouped, what the device kept of
     * it read, Home worked out for it the first time): the background activity says so ([activity]). Not the work a
     * later change starts (a title added to My List works Home out again, in a moment): the top bar would flicker.
     */
    private val sortingNow = MutableStateFlow(0)

    /** [block], counted in [sortingNow] while it runs when [counted]. */
    private inline fun <T> sorting(counted: Boolean, block: () -> T): T {
        if (!counted) return block()
        sortingNow.update { it + 1 }
        try {
            return block()
        } finally {
            sortingNow.update { it - 1 }
        }
    }

    /** [kept] when it was read for [state]'s catalogue; else the last one read for it, if any ([latestKept]). */
    private fun keptFor(state: OndoState, kept: Kept): Kept =
        if (kept.content === state.content) kept else latestKept?.takeIf { it.content === state.content } ?: kept

    /** How many times Home's state and the Movies and Series tabs' were started and worked out, and how long that took in all (ColdStartTimingTest). */
    @VisibleForTesting internal val homeStarted = AtomicInteger()
    @VisibleForTesting internal val homeComputations = AtomicInteger()
    @VisibleForTesting internal val homeNanos = AtomicLong()
    @VisibleForTesting internal val moviesComputations = AtomicInteger()
    @VisibleForTesting internal val moviesNanos = AtomicLong()
    @VisibleForTesting internal val seriesComputations = AtomicInteger()
    @VisibleForTesting internal val seriesNanos = AtomicLong()

    /** How many times Home was the one kept from the last start ([HomeSnapshots]) rather than worked out. */
    @VisibleForTesting internal val savedHomesShown = AtomicInteger()

    /**
     * When Home was first worked out whole (its catalogue, what the device kept of it, its carousel), by
     * [System.nanoTime]; 0: not yet. Equal to Home kept, it is no new state for the screen: only this tells it came.
     */
    @VisibleForTesting internal val workedOutWhole = AtomicLong(0L)

    /** Home kept from the last time it was drawn ([HomeSnapshots]), read once as the view model starts; [read] once known. */
    private class SavedHome(val read: Boolean, val snapshot: HomeSnapshot?)

    private val savedHome = MutableStateFlow(SavedHome(read = false, snapshot = null))

    /** Home worked out anew, or the saved one no longer fits: the saved one is not shown again. */
    @Volatile private var savedHomeDone = false

    /** The last Home kept for the next start: not written again unchanged. */
    @Volatile private var keptHome: HomeSnapshot? = null

    init {
        // The saved Home of the playlist in use, read off the main thread (a small file, apart from the catalogue's read).
        viewModelScope.launch {
            val ready = state.first { it.isReady }
            val snapshot = ready.activePlaylistId?.let { repository.homeSnapshot(it) }
            keptHome = snapshot
            savedHome.value = SavedHome(read = true, snapshot = snapshot)
        }
        // A playlist or a profile deleted or replaced may take its kept Home away: the next one is kept, even unchanged.
        viewModelScope.launch {
            state.map { current -> current.playlists.map { it.id } to current.profiles.map { it.id } }
                .distinctUntilChanged()
                .drop(1)
                .collect { keptHome = null }
        }
        // The title on screen as the player opens: past midnight, the new day's carousel opens on it.
        viewModelScope.launch { repository.playerOpenNow.collect { open -> if (open) carouselHeld = carouselOn } }
    }

    /** What the carousel's titles are about, while Home is on screen. */
    @Volatile private var heroPlots = keptPlots()

    /** What titles are about for a screen that opens ([TitlePlots]), with what the device kept of TMDb's overviews. */
    internal fun keptPlots() = TitlePlots { state, item -> repository.keptOverview(asked(state, item).keys) }

    private class HomeInput(val state: OndoState, val now: Long, val labels: Labels, val kept: Kept) {
        fun sameAs(other: HomeInput): Boolean = other.state === state && other.now == now && other.labels == labels &&
            other.kept.content === kept.content && other.kept.facts === kept.facts
    }

    /**
     * At a cold start, Home as it was last drawn ([HomeSnapshots]) while the saved catalogue is read and until Home is
     * worked out with it and with what the device kept of it (its carousel); then Home worked out anew.
     */
    val home: StateFlow<HomeUiState?> = combine(state, minutes, this.labels, keptFacts) { state, now, labels, kept -> HomeInput(state, now, labels, keptFor(state, kept)) }
        // Watched anew (back from the player), what was kept is read again: the same Home is not worked out twice.
        .distinctUntilChanged { old, new -> new.sameAs(old) }
        // Home shows again: its carousel says the best that is known of its titles, then keeps to it while it is read.
        .onStart {
            heroPlots = keptPlots()
            // And it is the day's now: while Home stays on screen, midnight does not change it under the viewer.
            carouselSince = null
            carouselLead = carouselHeld
            carouselHeld = null
        }
        .transform<HomeInput, HomeUiState?> { input ->
            // A refreshed catalogue: Home stays as it is on screen until what the device kept of it is read too (the
            // carousel comes of it), rather than without its carousel for a moment, or for the length of a film.
            if (staysUntilWhole(input)) return@transform
            // Nothing before the saved playlists and settings are read: no screen shows Home then (OndoApp).
            val home = if (!input.state.isReady) null else savedHomeShown(input) ?: run {
                // The catalogue just came and Home, drawn without it, waits for its rows: it says so before they are
                // worked out (the long step on a large catalogue), rather than "reading" until they show.
                sortingStep(input)?.let { emit(it) }
                groupFirst(input.state)
                workedOutHome(input)
            }
            lastHome = home
            lastHomeFor = owner(input.state)
            emit(home)
        }
        .flowOn(computation)
        .stateIn(viewModelScope, sharing, null)

    /**
     * The time Home's carousel goes by ([now]), until Home is left; [minute]: the minute it was taken at; [clock] and
     * [elapsed]: the device's clock and the time since it started, then.
     */
    private class CarouselSince(val now: Long, val minute: Long, val clock: Long, val elapsed: Long)

    @Volatile private var carouselSince: CarouselSince? = null

    /** Titles of the carousel on screen before today's is chosen, by their [identity], and whose they are. */
    private class OnScreen(val profileId: String, val playlistId: String?, val titles: List<String>)

    /** The day's carousel, prepared the day before, as Home kept from the last start shows it: it is the day's. */
    @Volatile private var carouselReady: OnScreen? = null

    /** The page of the carousel on screen; the one the player was opened from; and that one once Home is back. */
    @Volatile private var carouselOn: OnScreen? = null
    @Volatile private var carouselHeld: OnScreen? = null
    @Volatile private var carouselLead: OnScreen? = null

    private fun OnScreen?.of(state: OndoState): List<String> =
        this?.takeIf { it.profileId == state.activeProfile.id && it.playlistId == state.activePlaylistId }?.titles.orEmpty()

    private fun carouselDay(state: OndoState, now: Long) = CarouselDay(
        now, state.activeProfile.id, repository.carouselMemory(state.activeProfile.id), carouselLead.of(state).firstOrNull(), carouselReady.of(state),
    )

    /**
     * The time Home's carousel goes by: when Home came on screen, whatever [now] is meanwhile (midnight changes nothing
     * under the viewer), and never a time the device's clock cannot be right about ([CarouselRotation.day]: a TV may start
     * before it has the time from the network). Taken again once that clock was set right. [fetchedAt]: the catalogue's
     * download; [known]: the last day of a carousel.
     */
    private fun carouselTime(now: Long, fetchedAt: Long, known: () -> Long?): Long {
        val clock = clock()
        val sinceStart = elapsed()
        carouselSince?.let { since ->
            val passed = clock - since.clock
            val jump = passed - (sinceStart - since.elapsed)
            // Not before [now], which comes every minute, says the new time too.
            if (abs(jump) <= CLOCK_SET_MS || abs(now - since.minute - passed) > CLOCK_SET_MS) return since.now
            carouselReady = null
            // Set back: what is after today was a wrong clock's.
            if (jump < 0 && now >= fetchedAt) repository.updateCarousel(repository.state.value.activeProfile.id) { it.until(epochDay(now)) }
        }
        val today = epochDay(now)
        val day = CarouselRotation.day(today, fetchedAt.takeIf { it > 0 }?.let(::epochDay), known())
        val time = if (day == today) now else java.time.LocalDate.ofEpochDay(day).atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        carouselSince = CarouselSince(time, now, clock, sinceStart)
        return time
    }

    /** This page of the carousel is on screen. */
    fun carouselShown(page: HeroPage) {
        val state = state.value
        carouselOn = OnScreen(state.activeProfile.id, state.activePlaylistId, listOf(page.item.identity))
    }

    /** This page of the carousel was seen, on the carousel's own day: the next days' go by it, never the one on screen. */
    fun carouselSeen(page: HeroPage) =
        repository.carouselSeen(page.item.identity, page.released, page.item is ShowcaseItem.SeriesItem, epochDay(carouselSince?.now ?: clock()))

    private fun epochDay(time: Long): Long = java.time.Instant.ofEpochMilli(time).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toEpochDay()

    /** The last Home sent to the screen, whose it was, and the catalogue Home's rows were last worked out for. */
    @Volatile private var lastHome: HomeUiState? = null
    @Volatile private var lastHomeFor: HomeOwner? = null
    @Volatile private var rowsFor: Known? = null

    /**
     * The versions of the catalogue's titles, which a screen's state needs and which take long on a catalogue just
     * refreshed: made here, where they stop with the caller (the player opens, the screen goes).
     */
    private suspend fun groupFirst(state: OndoState) {
        if (state.content.isEmpty || !state.settings.groupVersions) return
        val job = currentCoroutineContext().job
        CatalogueTitles.films(state.content.movies) { job.ensureActive() }
        CatalogueTitles.shows(state.content.series) { job.ensureActive() }
        job.ensureActive()
    }

    /** Whether Home on screen, whole and of another catalogue of the same playlist and profile, stays until [input] is whole. */
    private fun staysUntilWhole(input: HomeInput): Boolean {
        val state = input.state
        val shown = homeWorkedOut.value ?: return false
        return !state.content.isEmpty && input.kept.content !== state.content && shown.content !== state.content && !shown.catalogue.isEmpty &&
            lastHome != null && lastHomeFor == owner(state)
    }

    private fun owner(state: OndoState) = HomeOwner(state.activePlaylistId, state.activeProfile.id)

    /**
     * Home as it is on screen, waiting for its catalogue ([HomeUiState.pending]), once that catalogue came and before its
     * rows are worked out: the same Home at the step "sorting". Null otherwise: nothing more to say, never for Home
     * kept from the last start, which waits for nothing, and never the Home of another profile or playlist.
     */
    private fun sortingStep(input: HomeInput): HomeUiState? {
        val content = input.state.content
        if (content.isEmpty || rowsFor?.content === content) return null
        return atSortingStep(lastHome, lastHomeFor, owner(input.state))
    }

    /**
     * Home of the last state without a catalogue (the saved one being read, the first download), and what it was worked
     * out from: without titles, neither what the device kept of TMDb nor the awards change it, which come meanwhile.
     */
    @Volatile private var withoutCatalogue: Pair<HomeInput, HomeUiState>? = null

    /**
     * The saved Home while it fits: the same playlist, profile and everything else Home is made of ([HomeSnapshots.matches]),
     * the saved catalogue being read, or read (the same download) while what the device kept of it is not read yet. Null
     * once it no longer fits, for good.
     */
    private suspend fun savedHomeShown(input: HomeInput): HomeUiState? {
        if (savedHomeDone) return null
        val state = input.state
        if (!state.isReady) return null
        // The saved Home is read as the playlists are (one small file): Home without its carousel is not shown meanwhile.
        val snapshot = savedHome.first { it.read }.snapshot
        val fits = snapshot != null && HomeSnapshots.matches(snapshot, state, input.labels) && if (state.content.isEmpty) {
            state.isRestoring
        } else {
            input.kept.content !== state.content && state.content.fetchedAt == snapshot.fetchedAt
        }
        if (!fits || snapshot == null) {
            savedHomeDone = true
            return null
        }
        savedHomesShown.incrementAndGet()
        LaunchMarks.mark("home kept shown")
        val heroAt = carouselTime(input.now, snapshot.fetchedAt) { RecentReleases.epochDay(snapshot.day) }
        return HomeSnapshots.home(snapshot, state, input.now, heroAt).also { home ->
            carouselReady = if (!HomeSnapshots.showsNextHero(snapshot, heroAt)) null else OnScreen(snapshot.profileId, snapshot.playlistId, home.hero.map { it.item.identity })
        }
    }

    private fun workedOutHome(input: HomeInput): HomeUiState {
        val state = input.state
        if (state.content.isEmpty) {
            withoutCatalogue?.let { (before, home) ->
                if (before.now == input.now && before.labels == input.labels && before.state.copy(awards = state.awards, awardsPending = state.awardsPending) == state) return home
            }
        }
        homeStarted.incrementAndGet()
        val start = System.nanoTime()
        // With its catalogue and what the device kept of it: Home whole.
        val whole = !state.isRestoring && !state.content.isEmpty && input.kept.content === state.content
        val pending = when {
            state.content.isEmpty -> if (state.isRestoring) HomeStep.READING else if (state.isLoading) HomeStep.DOWNLOADING else null
            whole -> null
            // Channels only, or the carousel hidden: no carousel will come, no place is kept for one.
            state.content.movies.isEmpty() && state.content.series.isEmpty() -> null
            UiMappers.carouselHidden(state) -> null
            else -> HomeStep.FINISHING
        }
        // Worked out for this catalogue the first time: part of getting it ready ([sortingNow]).
        val first = !state.content.isEmpty && (rowsFor?.content !== state.content || (whole && homeWorkedOut.value?.content !== state.content))
        val day = if (state.content.isEmpty) CarouselDay(input.now) else carouselDay(state, carouselTime(input.now, state.content.fetchedAt) { repository.carouselMemory(state.activeProfile.id).lastDay })
        var nextHero = emptyList<HeroPage>()
        val home = sorting(first) {
            UiMappers.home(state, input.labels, input.now, input.kept.facts, keptRead = input.kept.content === state.content, plots = heroPlots, day = day) { nextHero = it }
        }.copy(pending = pending)
        homeNanos.addAndGet(System.nanoTime() - start)
        Diag.built("home", start, atLaunch = first)
        if (Diag.isOn) sayRows(home)
        homeComputations.incrementAndGet()
        withoutCatalogue = if (state.content.isEmpty) input to home else null
        if (!state.content.isEmpty) {
            rowsFor = Known(state.content)
            LaunchMarks.mark("home rows")
        }
        // Whole: kept for the next start, and the tabs worked out.
        if (whole) {
            if (home.hero.isNotEmpty()) {
                // Today's carousel from now on, whatever is learnt of the titles meanwhile.
                val titles = home.hero.map { it.item.identity }
                val episodes = HashMap<String, Long>()
                for (page in home.hero) if (page.item is ShowcaseItem.SeriesItem && page.released != null) episodes[page.item.identity] = page.released
                repository.updateCarousel(day.profileId) { it.planning(state.activePlaylistId.orEmpty(), epochDay(day.now), titles, episodes) }
                carouselLead = null
                carouselReady = null
            }
            if (home.hero.isNotEmpty() || home.carouselHidden) {
                workedOutWhole.compareAndSet(0L, System.nanoTime())
                LaunchMarks.mark("home whole")
            }
            // Without a carousel too (a playlist whose titles have no recent release date): its rows show at the next
            // start as they do with one, rather than a wheel where no carousel will come. Only once it is known that
            // none will come ([carouselSettled]): kept before TMDb gave the release dates, the next start would show
            // the rows, then the carousel pushing them down.
            if (home.hero.isNotEmpty() || (home.shownRows.isNotEmpty() && carouselSettled(state))) keepHome(home, nextHero, day.now, state, input.labels, input.kept.facts)
            homeWorkedOut.value = TabsFor(state.content, state.activeProfile.id)
        }
        return home
    }

    /** Home's rows as Live diagnostics last heard them, and in which session. */
    private var rowsSaid: Pair<Int, List<Any?>>? = null

    /** Home's rows, when they changed: each one's name, whether it shows, is empty or hidden, and how many items it has. */
    private fun sayRows(home: HomeUiState) {
        val order = home.order ?: RowOrder.homeBuiltIns(home.hasVod, collections = false)
        val rows = (order + RowOrder.homeBuiltIns(home.hasVod, collections = false)).distinct().map { key ->
            val items = home.itemsIn(key)
            listOf(Title(home.selections[key]?.name ?: key), Word(if (key !in order) "hidden" else if (items == 0) "empty" else "shown"), items)
        }
        val said = Diag.sessions to rows
        if (said == rowsSaid) return
        rowsSaid = said
        Diag.event(DiagEvent.ROWS, "page" to Word("Home"), "carousel" to home.hero.size, "pending" to home.pending, "rows" to rows)
    }

    /** The catalogue whose carousel's release dates were all asked ([fillCarouselReleases]): no more will come. */
    @Volatile private var carouselSettledFor: Known? = null

    /**
     * Whether [state]'s carousel is all it will be: without a TMDb token nothing is asked ([fillCarouselReleases]);
     * with one, once the release dates were asked for this catalogue; hidden by the viewer, none will come.
     */
    private fun carouselSettled(state: OndoState): Boolean =
        state.settings.tmdbToken == null || state.tmdbRefused || carouselSettledFor?.content === state.content || UiMappers.carouselHidden(state)

    /**
     * [content]'s release dates were asked. A Home still without a carousel was not kept while they could bring one
     * ([workedOutHome]): it is worked out once more, and kept as it then is.
     */
    private fun settleCarousel(content: PlaylistContent) {
        carouselAsked.done(content)
        if (carouselSettledFor?.content === content) return
        carouselSettledFor = Known(content)
        if (state.value.content === content && lastHome?.hero.isNullOrEmpty()) carouselVersion.value += 1
    }

    /** The next day's titles without a word about them, by what the device kept of the titles as they were looked for. */
    @Volatile private var noPlots: Pair<Map<String, TitleMetadata>, HashSet<Any>> = emptyMap<String, TitleMetadata>() to HashSet()

    private fun keepHome(home: HomeUiState, nextHero: List<HeroPage>, heroAt: Long, state: OndoState, labels: Labels, kept: Map<String, TitleMetadata>) {
        // Its titles' scores too: their badges show at once at the next start.
        val scores = UiMappers.posterScores(state, kept, labels.locale, only = HomeSnapshots.keys(home) + nextHero.map { it.item.key })
        // And what its carousel's titles are about, the best that is known: the next start has it at once.
        val hero = home.hero.map { it.copy(plot = heroPlots.best(state, it.item, labels.locale)?.text) }
        // The next day's too, read once for each.
        val known = keptHome?.takeIf { it.fingerprint == HomeSnapshots.fingerprint(state, labels) }?.nextHero.orEmpty()
            .associate { (it.title.movie ?: it.title.series) to it.plot }
        // Those nothing is known about are not looked for again until something new is kept of the titles.
        val without = noPlots.takeIf { it.first === kept }?.second ?: HashSet<Any>().also { noPlots = kept to it }
        val next = nextHero.map { page ->
            val title: Any = when (val item = page.item) {
                is ShowcaseItem.MovieItem -> item.movie
                is ShowcaseItem.SeriesItem -> item.series
            }
            val plot = known[title] ?: if (title in without) null else heroPlots.best(state, page.item, labels.locale)?.text
            if (plot == null) without += title
            page.copy(plot = plot)
        }
        val snapshot = HomeSnapshots.of(home.copy(hero = hero), state, labels, scores, next, heroAt) ?: return
        if (snapshot == keptHome) return
        // The first start of the next day opens on this title: its picture is there at once, as its words.
        val opensOn = nextHero.firstOrNull()
        if (opensOn != null && snapshot.nextHero.first().title != keptHome?.nextHero?.firstOrNull()?.title) {
            listOfNotNull(opensOn.backdropUrl, opensOn.item.posterUrl).filter { it.isNotBlank() }.forEach(keepPicture)
        }
        keptHome = snapshot
        repository.keepHomeSnapshot(snapshot)
    }

    /**
     * Whether Home can be drawn with its content now (the saved one while the catalogue is read: its carousel, or its rows
     * when it was kept without one): the splash screen goes.
     */
    val homeShown: Boolean get() = home.value?.let { it.hero.isNotEmpty() || ((it.keptWithoutCarousel || it.carouselHidden) && it.shownRows.isNotEmpty()) } == true

    /** A catalogue and a profile, which the Movies and Series tabs are worked out for (compared by identity). */
    private class TabsFor(content: PlaylistContent, val profileId: String) {
        val catalogue = Known(content)
        val content: PlaylistContent? get() = catalogue.content
        fun sameAs(other: TabsFor?): Boolean = other != null && other.profileId == profileId && content.let { it != null && it === other.content }
    }

    /**
     * Set when Home, or the Movies or Series tab, was worked out whole (its catalogue and what was kept of it): the tabs
     * are worked out after it. Not Home's alone: Home kept from the last start shows at once, and the viewer may have
     * left it for a tab long before the catalogue is read, Home then no longer worked out.
     */
    private val homeWorkedOut = MutableStateFlow<TabsFor?>(null)

    /**
     * The playlist in use for a TV's top bar: when its catalogue was last fetched, whether it is being fetched again or
     * that failed, again every minute. Only the catalogue's fetch, which the time is of: not what TMDb fills in.
     */
    val playlistStatus: StateFlow<com.markedoe.ondo.ui.tv.TvPlaylistStatus?> = combine(
        state.map { state ->
            state.activePlaylist?.let { playlist ->
                com.markedoe.ondo.ui.tv.TvPlaylistStatus(
                    name = playlist.name,
                    updatedAt = state.fetchedAt.takeIf { it > 0 && !state.content.isEmpty },
                    now = 0L,
                    refreshing = state.isLoading,
                    failed = !state.isLoading && state.error != null,
                )
            }
        }.distinctUntilChanged(),
        minutes,
    ) { status, now -> status?.copy(now = now) }
        .stateIn(viewModelScope, sharing, null)

    /** The titles fetched ahead so far and how many there are ([prepareAhead]), once TMDb is really asked; null: none. */
    private val fetchingAhead = MutableStateFlow<Pair<Int, Int>?>(null)

    /** Whether the carousel's release dates are being asked ([fillCarouselReleases]). */
    private val fillingCarousel = MutableStateFlow(false)

    /**
     * What Ondo does in the background now, for a TV's top bar ([BackgroundActivity.of]): the playlist read or
     * downloaded, its titles sorted, the guide loaded, details fetched ahead. Null: nothing. It follows the state's few
     * flags only, never the catalogue: no screen is worked out again for it.
     */
    private val activityNow: StateFlow<BackgroundActivity?> = combine(
        state.map { ActivityInput(it.isReady, it.playlists.isEmpty(), it.isLoading, it.isRestoring, it.content.isEmpty) }.distinctUntilChanged(),
        sortingNow.map { it > 0 }.distinctUntilChanged(),
        repository.guideLoading,
        fetchingAhead,
        fillingCarousel,
    ) { input, isSorting, guide, ahead, carousel ->
        BackgroundActivity.of(input.isReady, input.noPlaylist, input.isLoading, input.isRestoring, input.noCatalogue, isSorting, guide, ahead ?: NO_COUNT.takeIf { carousel })
    }
        .stateIn(viewModelScope, sharing, null)

    /**
     * [activityNow] as the top bar says it: work over in a moment (the guide read from the device, a small catalogue
     * sorted) is not said; once something is said, what follows it is said at once, and its end too ([saidAfter]).
     */
    val activity: StateFlow<BackgroundActivity?> = activityNow.saidAfter(ACTIVITY_SAID_AFTER_MS).stateIn(viewModelScope, sharing, null)

    private data class ActivityInput(val isReady: Boolean, val noPlaylist: Boolean, val isLoading: Boolean, val isRestoring: Boolean, val noCatalogue: Boolean)

    /** The device's date, again when it changes: a selection's row is a new pick every day. */
    private val days: Flow<String> = minutes.map { SelectionRows.day(it) }.distinctUntilChanged()

    /**
     * What a tab is worked out from: the same again (the tab watched anew, what was kept read again) is not worked out
     * again. What was kept is compared with the catalogue it was read for: an empty one (a playlist of channels only)
     * is the same map for every catalogue. [home]: Home kept from the last start, its titles shown while the catalogue
     * is read; worked out again once it is read.
     */
    private class TabInput(
        val state: OndoState,
        val kept: Kept,
        val day: String,
        val locale: java.util.Locale,
        val home: SavedHome,
        val versionWords: VersionWords,
    ) {
        fun sameAs(other: TabInput): Boolean =
            other.state === state && other.kept.content === kept.content && other.kept.facts === kept.facts && other.day == day &&
                other.locale == locale && other.home === home && other.versionWords == versionWords
    }

    /**
     * The Movies tab ([series] false) or the Series tab: both worked out by this one path, so that they never differ.
     * Its state holds the header a TV shows above its rows as it opens ([VodUiState.header]), worked out with it off the
     * main thread from what is in memory and kept on the device: the header is whole at once, as Home's carousel is.
     */
    private inner class VodTab(private val series: Boolean, private val computations: AtomicInteger, private val nanos: AtomicLong) {
        /** Set once the tab was worked out with its catalogue and what the device kept of it. */
        val workedOut = MutableStateFlow<TabsFor?>(null)

        val state: StateFlow<VodUiState?> = combine(this@OndoViewModel.state, keptFacts, days, this@OndoViewModel.labels, savedHome) { state, kept, day, labels, home ->
            TabInput(state, keptFor(state, kept), day, labels.locale, home, labels.versionWords)
        }
            .distinctUntilChanged { old, new -> new.sameAs(old) }
            .map { groupFirst(it.state); workedOutTab(it) }
            .flowOn(computation)
            .stateIn(viewModelScope, sharing, null)

        private fun workedOutTab(input: TabInput): VodUiState {
            val state = input.state
            val start = System.nanoTime()
            // A card whose title the catalogue does not hold yet (being read): the one Home kept from the last start.
            val keptTitles by lazy { HomeSnapshots.titles(input.home.snapshot) }
            val vod = UiMappers.vod(state, series, title = "", now = clock(), kept = input.kept.facts, versionWords = input.versionWords) { entry ->
                keptTitles[HomeSnapshots.resumeKey(entry)]
            }
            val header = vod.headerTitle?.let { UiMappers.titleHeader(state, it, input.kept.facts[it.key], input.locale, keptPlots()) }
            nanos.addAndGet(System.nanoTime() - start)
            Diag.built(if (series) "series" else "movies", start, atLaunch = false)
            computations.incrementAndGet()
            if (input.kept.content === state.content) {
                val whole = TabsFor(state.content, state.activeProfile.id)
                workedOut.value = whole
                if (!state.content.isEmpty) LaunchMarks.mark(if (series) "series tab" else "movies tab")
                // The catalogue in use, read: the other tab is worked out after this one, Home on screen or not.
                if (state.isReady && !state.isRestoring && !state.content.isEmpty && this@OndoViewModel.state.value.content === state.content) {
                    homeWorkedOut.value = whole
                }
            }
            return vod.copy(header = header)
        }
    }

    private val moviesTab = VodTab(series = false, moviesComputations, moviesNanos)
    private val seriesTab = VodTab(series = true, seriesComputations, seriesNanos)

    val movies: StateFlow<VodUiState?> = moviesTab.state

    val series: StateFlow<VodUiState?> = seriesTab.state

    init {
        // Once Home or a tab was worked out whole (its catalogue and what the device kept of it), the Movies and Series
        // tabs are worked out in the background, one after the other, once per catalogue and profile: their first
        // opening shows them at once (a tab keeps its last state while no one watches it), then as the state is when it
        // opens. Watched only until worked out: no work for them while they are not open.
        viewModelScope.launch {
            // Not under the player nor just after it: the film, then the return to Home, come first.
            var done: TabsFor? = null
            combine(homeWorkedOut.filterNotNull().distinctUntilChanged { old, new -> new.sameAs(old) }, repository.quiet, ::Pair)
                .collectLatest { (target, quiet) ->
                    if (!quiet || target.sameAs(done)) return@collectLatest
                    workOut(moviesTab, target)
                    workOut(seriesTab, target)
                    done = target
                }
        }
    }

    /**
     * Watches [tab] until it was worked out for [target]: started if no one watches it, left as it was after. Not longer
     * than [target] is what the app shows: another catalogue (a download ended, Home not on screen) or another profile
     * ends it, and a minute at most, so that the tab is never watched for nothing.
     */
    private suspend fun workOut(tab: VodTab, target: TabsFor) = coroutineScope {
        val watching = launch { tab.state.collect {} }
        tabsWatched.incrementAndGet()
        try {
            withTimeoutOrNull(WORK_OUT_LIMIT_MS) {
                combine(tab.workedOut, state) { done, current ->
                    target.sameAs(done) || current.content !== target.content || current.activeProfile.id != target.profileId
                }.first { it }
            }
        } finally {
            tabsWatched.decrementAndGet()
            watching.cancel()
        }
    }

    /** How many tabs are watched to be worked out ahead now ([workOut]). */
    @VisibleForTesting internal val tabsWatched = AtomicInteger()

    /** Settings → Row order: the rows of the Home, Movies and Series tabs in the viewer's order. */
    val rowOrder: StateFlow<RowOrderUiState?> = state.map { UiMappers.rowOrder(it) }
        .flowOn(computation)
        .stateIn(viewModelScope, sharing, null)

    val myList: StateFlow<MyListUiState?> = combine(state, minutes) { state, now -> UiMappers.myList(state, now) }
        .flowOn(computation)
        .stateIn(viewModelScope, sharing, null)

    private val _liveFilter = MutableStateFlow<LiveFilter?>(null)
    val liveFilter: StateFlow<LiveFilter?> = _liveFilter.asStateFlow()

    init {
        // As soon as a catalogue (or a newer awards file) arrives, in the background, once: a film's versions are grouped
        // (UiMappers.films, which Home needs first), then its movies and series are matched with the awards (MovieAwards),
        // which the Movies and Series tabs need: their first opening would otherwise wait for that whole match.
        viewModelScope.launch(computation) {
            state.map { Triple(it.content, it.settings.groupVersions, it.awards) }
                .distinctUntilChanged { a, b -> a.first === b.first && a.second == b.second && a.third === b.third }
                .combine(repository.quiet, ::Pair)
                .collectLatest { (input, quiet) ->
                    val (content, group, awards) = input
                    // The player opened: stopped at once, and made after it (or as soon as a screen needs it).
                    if (!quiet || content.isEmpty || MovieAwards.isPrepared(content, awards)) return@collectLatest
                    // Launched, not in place (nor withContext, which stays in place on the same threads): [collectLatest] would only
                    // hear of the player once the work is over.
                    coroutineScope {
                        launch {
                            val job = currentCoroutineContext().job
                            sorting(true) {
                                trace("Ondo.prepareCatalogue") {
                                    if (group && content.movies.isNotEmpty()) CatalogueTitles.films(content.movies) { job.ensureActive() }
                                    job.ensureActive()
                                    // A series' versions likewise (one pass over the series, a fraction of the films' grouping).
                                    if (group && content.series.isNotEmpty()) CatalogueTitles.shows(content.series) { job.ensureActive() }
                                    job.ensureActive()
                                    MovieAwards.prepare(content, awards) { job.ensureActive() }
                                }
                            }
                        }
                    }
                }
        }
    }

    init {
        // Another playlist, or another profile, opens Live TV anew (My List, else all channels): the choice made on the
        // previous one is not carried over. Within one, the choice stays while the viewer goes from tab to tab.
        viewModelScope.launch {
            state.map { it.activePlaylistId }.distinctUntilChanged().drop(1).collect { _liveFilter.value = null }
        }
        viewModelScope.launch {
            state.map { it.activeProfile.id }.distinctUntilChanged().drop(1).collect { _liveFilter.value = null }
        }
    }

    val live: StateFlow<LiveUiState?> = combine(state, _liveFilter, minutes) { state, filter, now ->
        UiMappers.live(state, filter?.categoryId, filter?.favoritesOnly, now)
    }
        .flowOn(computation)
        .stateIn(viewModelScope, sharing, null)

    /** The TV guide of the channels chosen on Live TV. */
    val guide: StateFlow<GuideUiState?> = combine(state, _liveFilter, minutes) { state, filter, now ->
        UiMappers.guide(state, filter?.categoryId, filter?.favoritesOnly, now)
    }
        .flowOn(computation)
        .stateIn(viewModelScope, sharing, null)

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private data class SearchKey(val content: PlaylistContent, val hidden: Set<String>, val tags: Set<String>, val groupVersions: Boolean)

    private val searchIndex = state
        .map { SearchKey(it.content, UiMappers.hiddenCategoryIds(it), it.library.hiddenTags, it.settings.groupVersions) }
        .distinctUntilChanged()
        .map { key ->
            UiMappers.SearchIndex.of(
                key.content, key.hidden, key.tags,
                if (key.groupVersions) UiMappers.films(key.content) else FilmVersions.none(),
                if (key.groupVersions) UiMappers.shows(key.content) else SeriesVersions.NONE,
            )
        }

    /** What a search reads besides its index: a change of the library or the settings does not run it again. */
    private val searchState = state.distinctUntilChanged { old, new ->
        old.content === new.content && old.movieDetails === new.movieDetails && old.seriesDetails === new.seriesDetails &&
            old.awards === new.awards && old.guide === new.guide
    }

    private class SearchInput(val index: UiMappers.SearchIndex, val query: String, val filters: SearchFilters, val state: OndoState)

    private val _searchFilters = MutableStateFlow(SearchFilters())
    val searchFilters: StateFlow<SearchFilters> = _searchFilters.asStateFlow()

    /**
     * A newer query stops the search under way (it is not finished for nothing). The titles and channels found come
     * first, the playlist's people (slower to find) after them: the results show as they come.
     */
    private val playlistSearch: Flow<SearchUiState> = combine(searchIndex, _query.debounce(200), _searchFilters, searchState) { index, query, filters, state ->
        SearchInput(index, query, filters, state)
    }
        .transformLatest { input ->
            val job = currentCoroutineContext().job
            val started = System.nanoTime()
            val titles = UiMappers.search(input.index, input.query, input.state, clock(), input.filters, checkCancelled = { job.ensureActive() }, withPeople = false)
            if (Diag.isOn && input.query.isNotBlank()) {
                Diag.event(
                    DiagEvent.SEARCH, "query" to Title(input.query), "filtered" to input.filters.isActive, "ms" to (System.nanoTime() - started) / 1_000_000L,
                    "movies" to titles.movies.size, "series" to titles.series.size, "channels" to titles.channels.size, "first" to titles.movies.take(3).map { Title(it.title) },
                )
            }
            if (input.filters.isActive || input.query.isBlank()) {
                emit(titles)
            } else {
                emit(titles.copy(searching = true))
                val people = UiMappers.people(input.index, input.state, input.query)
                emit(titles.copy(people = people, photos = UiMappers.faces(input.state, people)))
            }
        }
        .flowOn(computation)

    /**
     * With the viewer's TMDb token, the people TMDb knows by the words typed, once typing pauses (not for a filtered
     * search); null while TMDb is asked.
     */
    private val tmdbPeople: Flow<Pair<String, List<PersonRow>?>> = combine(_query.debounce(TMDB_PEOPLE_DEBOUNCE_MS), _searchFilters) { query, filters -> query to filters }
        .transformLatest { (query, filters) ->
            if (filters.isActive || query.trim().length < TMDB_PEOPLE_MIN_LENGTH) {
                emit(query to emptyList())
            } else {
                emit(query to null)
                emit(query to repository.tmdbPeopleWithPhotos(query))
            }
        }
        .onStart { emit("" to emptyList()) }

    /** The results as they come: Search says it is still searching until TMDb's people are in too. */
    val search: StateFlow<SearchUiState> = combine(playlistSearch, tmdbPeople) { search, (query, online) ->
        val asking = !search.filters.isActive && search.query.trim().length >= TMDB_PEOPLE_MIN_LENGTH && (query != search.query || online == null)
        val found = online.orEmpty()
        val photos = found.mapNotNull { person -> person.photoUrl?.let { TextNormalizer.normalize(person.name) to it } }.toMap()
        UiMappers.withTmdbPeople(search, query, found.map { it.name }, photos).copy(searching = search.searching || asking)
    }
        .stateIn(viewModelScope, sharing, SearchUiState())

    private val _preparing = MutableStateFlow<String?>(null)
    private var preparingJob: Job? = null

    /** The Home title or card whose Play is getting ready (a series' episodes loading): it shows progress meanwhile. */
    val preparing: StateFlow<String?> = _preparing.asStateFlow()

    private val _seriesErrors = MutableStateFlow<Map<String, LoadError>>(emptyMap())
    val seriesErrors: StateFlow<Map<String, LoadError>> = _seriesErrors.asStateFlow()

    private val _playRequests = Channel<PlayRequest>(Channel.BUFFERED)
    val playRequests: Flow<PlayRequest> = _playRequests.receiveAsFlow()

    init {
        repository.bootstrap()
    }

    // Catalogue

    fun setQuery(query: String) {
        _query.value = query
    }

    fun setSearchFilters(filters: SearchFilters) {
        _searchFilters.value = filters
    }

    /** Search opened anew (not come back to from a result): no words, no filters left from the last time. */
    fun newSearch() {
        _query.value = ""
        _searchFilters.value = SearchFilters()
    }

    fun setLiveFilter(filter: LiveFilter) {
        _liveFilter.value = filter
    }

    fun loadMovie(id: String) {
        // What the player measured of the films it played, read once from the device (never at launch).
        repository.loadMeasuredSpecs()
        viewModelScope.launch {
            val movie = withContext(computation) { UiMappers.movie(state.value, id) } ?: return@launch
            // The version in the viewer's language tells of the film, when it is not the one listed.
            val told = withContext(computation) { UiMappers.toldMovie(state.value, movie) }
            if (told.id != movie.id) launch { repository.details(told) }
            repository.details(movie)
            wantTmdb(ShowcaseItem.MovieItem(movie))
        }
    }

    /**
     * A film's page is open: once it has been idle a moment ([VERSION_SPECS_IDLE_MS]), the details of its other visible
     * versions not known yet, for what their streams are made of (`get_vod_info`'s video and audio), one at a time, in
     * the caller's coroutine (the page's), so cancelled when it closes. Never while browsing: rows and headers ask for
     * nothing of the sort. Returns how many were asked.
     */
    suspend fun loadVersionSpecs(id: String, idle: Long = VERSION_SPECS_IDLE_MS): Int {
        delay(idle)
        val others = withContext(computation) {
            val current = state.value
            val movie = UiMappers.movie(current, id) ?: return@withContext emptyList()
            UiMappers.visibleVersions(current, movie).filter { it.id != id }
        }
        if (others.isEmpty()) return 0
        return repository.versionDetails(others)
    }

    fun loadSeries(id: String) {
        viewModelScope.launch {
            val series = withContext(computation) { UiMappers.series(state.value, id) } ?: return@launch
            seriesDetails(series)
                .onSuccess { _seriesErrors.value -= id }
                .onFailure { error -> _seriesErrors.value += (id to LoadError.of(error)) }
            wantTmdb(ShowcaseItem.SeriesItem(series))
        }
    }

    /**
     * What TMDb says about a title whose page opens (backdrop, trailer, rating, cast photos): kept on the device, else
     * asked with the viewer's token, by the TMDb id its provider gave, else by its title and year. [ahead]: a title
     * about to be seen (Home's carousel), asked at a pace behind the pages opened.
     */
    fun wantTmdb(item: ShowcaseItem, ahead: Boolean = false) {
        val asked = asked(state.value, item)
        repository.findTmdbMetadata(item.key, asked.series, asked.tmdbId, asked.title, asked.year, ahead)
    }

    /**
     * TMDb's stills and names of the episodes of [season] of the series [id] whose page shows it, for those its provider
     * leaves without them: kept on the device, else asked once its TMDb id is known ([wantTmdb]).
     */
    fun wantSeason(id: String, season: Int) = repository.findTmdbSeason("s-$id", season)

    /** A title Home shows: what TMDb says about it is read or asked ahead (its backdrop when the provider's fails). */
    fun wantBackdrop(item: ShowcaseItem) = wantTmdb(item, ahead = true)

    /** What TMDb is asked about a title with: the TMDb id its provider gave, else its title and year. */
    private class Asked(val series: Boolean, val tmdbId: String?, val title: String, val year: Int?) {
        /** What the device keeps of it is under these. */
        val keys: List<String> get() = MetadataKey.all(series, tmdbId, title, year)
    }

    private fun asked(state: OndoState, item: ShowcaseItem): Asked {
        val details = details(state, item)
        return Asked(
            series = item is ShowcaseItem.SeriesItem,
            tmdbId = details?.tmdbId,
            title = details?.title?.takeIf { it.isNotBlank() } ?: item.title,
            year = item.year ?: details?.releaseDate?.take(4)?.toIntOrNull(),
        )
    }

    private fun details(state: OndoState, item: ShowcaseItem): MediaDetails? = when (item) {
        is ShowcaseItem.MovieItem -> state.movieDetails[item.movie.id]
        is ShowcaseItem.SeriesItem -> state.seriesDetails[item.series.id]?.info
    }

    /**
     * What a TV's header shows of [item], the poster with the focus, again as more of it is known (its details, TMDb's
     * answer). Worked out off the main thread; what TMDb said and the device kept (rating, genres) joins it once read.
     */
    fun titleHeader(item: ShowcaseItem, locale: java.util.Locale): Flow<TitleHeader> {
        val kept = state.distinctUntilChanged { old, new -> old.content === new.content && old.tmdbRatings === new.tmdbRatings }
            .mapLatest<OndoState, TitleMetadata?> { repository.keptPosterFacts()[item.key] }
            // What was last read for this catalogue first, if anything: the header never shows less than it did (a tab's
            // header worked out with it, VodUiState.header) while it is read again.
            .onStart { emit(latestKept?.takeIf { it.content === state.value.content }?.facts?.get(item.key)) }
        val plots = keptPlots()
        return combine(state, kept) { state, stored -> UiMappers.titleHeader(state, item, stored, locale, plots) }
            .distinctUntilChanged()
            .flowOn(computation)
    }

    /**
     * The remote stays on [item] (a TV's header shows it): what the header lacks is fetched, in the caller's coroutine,
     * so one title at a time, cancelled when the remote moves on. What the device keeps comes first: TMDb's answer kept
     * on the device, then TMDb with the viewer's token, then the provider's details of a movie that still has no plot
     * (a series' list gives its plot; its details would bring every episode). Nothing is asked when [online] is false,
     * and nothing kept is asked again.
     */
    suspend fun loadHeader(item: ShowcaseItem, online: Boolean) {
        if (!online) return
        val asked = asked(state.value, item)
        repository.awaitTmdbMetadata(item.key, asked.series, asked.tmdbId, asked.title, asked.year)
        val movie = (item as? ShowcaseItem.MovieItem)?.movie ?: return
        if (movie.id in state.value.movieDetails || !movie.plot.isNullOrBlank() || movie.xtreamStreamId == null) return
        // TMDb says what it is about in the viewer's language: the provider's text would not show.
        if (state.value.tmdbOverviews[item.key]?.let { it.text.isNotBlank() && !it.english } == true) return
        repository.details(movie)
    }

    /** With the viewer's TMDb token, the person's titles on TMDb that the playlist has; null without one, or if TMDb fails. */
    suspend fun tmdbWorks(name: String): List<TrendingMatch>? = repository.tmdbWorks(name)

    /**
     * The same as last read for [state]'s catalogue, at once and without reading anything: what the scores on the posters
     * ([posterScores]) come from, for a title's page to say the same. Empty until it was read.
     */
    fun keptFactsNow(state: OndoState): Map<String, TitleMetadata> = latestKept?.takeIf { it.content === state.content }?.facts.orEmpty()

    /** What the device kept of TMDb's ratings and genres, by poster key, for the posters of a category's page. */
    suspend fun keptPosterFacts(): Map<String, TitleMetadata> = repository.keptPosterFacts()

    /** The playlist's titles that the titles kept on the device credit the person with, token or not. */
    suspend fun localWorks(name: String): List<TrendingMatch> = repository.localWorks(name)

    /** The backdrop at [url] did not load: the title shows TMDb's instead when the viewer has a token. */
    fun backdropFailed(item: ShowcaseItem, url: String) {
        repository.backdropFailed(url)
        wantBackdrop(item)
    }

    // Library

    /**
     * A film is in My List when one of its versions is: out of it, every version kept goes; into it, [version] (the one a
     * page selects) or else the film's default version (`UiMappers.defaultVersion`). Each stream is kept as before.
     */
    fun toggleMyList(item: ShowcaseItem, version: Movie? = null, shown: Series? = null) {
        when (item) {
            is ShowcaseItem.MovieItem -> {
                val current = state.value
                val playlistId = current.activePlaylistId.orEmpty()
                // The versions grouped in the background already (never grouped here, on the main thread).
                val versions = UiMappers.visibleVersions(current, item.movie, UiMappers.filmsIfReady(current))
                val kept = versions.filter { current.library.isFavorite(playlistId, ItemKind.MOVIE, it.id) }
                val chosen = version ?: UiMappers.defaultVersion(current, item.movie, versions)
                if (kept.isEmpty()) {
                    repository.toggleFavorite(ItemKind.MOVIE, chosen.id, chosen.name, chosen.posterUrl ?: item.posterUrl)
                } else {
                    kept.forEach { repository.toggleFavorite(ItemKind.MOVIE, it.id, it.name, it.posterUrl) }
                }
            }
            // A series likewise: in My List when one of its versions is; into it, [shown] (the version its page
            // shows) or else its default version.
            is ShowcaseItem.SeriesItem -> {
                val current = state.value
                val playlistId = current.activePlaylistId.orEmpty()
                val versions = UiMappers.visibleSeriesVersions(current, item.series, UiMappers.showsIfReady(current))
                val kept = versions.filter { current.library.isFavorite(playlistId, ItemKind.SERIES, it.id) }
                if (kept.isEmpty()) {
                    val added = ShowcaseItem.SeriesItem(shown ?: UiMappers.defaultSeriesVersion(current, item.series, versions))
                    repository.toggleFavorite(ItemKind.SERIES, added.series.id, added.title, added.posterUrl ?: item.posterUrl)
                } else {
                    kept.forEach { repository.toggleFavorite(ItemKind.SERIES, it.id, it.name, it.coverUrl) }
                }
            }
        }
    }

    /** A version picked on a film's page: remembered on this device, the film's card and page start from it. */
    fun chooseVersion(movieId: String) = repository.rememberVersion(movieId)

    /** A version picked on a series' page: remembered on this device, the series' card and page start from it. */
    fun chooseSeriesVersion(seriesId: String) = repository.rememberSeriesVersion(seriesId)

    /** "Mark as watched" / "Mark as unwatched" on a film's page: [version] marked, or every version unmarked. */
    fun setFilmWatched(movie: Movie, version: Movie, watched: Boolean) {
        val current = state.value
        viewModelScope.launch {
            // Every version, as the badge counts them ([UiMappers.watchedKeys]): grouped off the main thread if not yet.
            val versions = withContext(computation) { UiMappers.films(current).versions(movie) }
            repository.setFilmWatched(watched, version, versions, current.movieDetails[version.id]?.durationSeconds ?: current.movieDetails[movie.id]?.durationSeconds)
        }
    }

    /** A season of the series ([number]) marked watched or unwatched. */
    fun setSeasonWatched(seriesId: String, number: Int, watched: Boolean) {
        val season = state.value.seriesDetails[seriesId]?.seasons?.firstOrNull { it.number == number } ?: return
        setEpisodesWatched(seriesId, season.episodes, watched)
    }

    /** One episode, or a season, marked watched or unwatched. */
    fun setEpisodesWatched(seriesId: String, episodes: List<Episode>, watched: Boolean) {
        val series = state.value.content.series.firstOrNull { it.id == seriesId } ?: return
        repository.setEpisodesWatched(watched, series, episodes)
    }

    /**
     * The whole series as its page shows it: every episode of that version's seasons as known. Another version's episodes
     * are its own (the page's state is this version's, [UiMappers.seriesDetail]): never marked or unmarked from here.
     */
    fun setSeriesWatched(seriesId: String, watched: Boolean) {
        val details = state.value.seriesDetails[seriesId] ?: return
        setEpisodesWatched(seriesId, details.seasons.flatMap { it.episodes }, watched)
    }

    // Reminders

    fun toggleReminder(channel: com.markedoe.ondo.core.model.Channel, program: EpgProgram) = repository.toggleReminder(channel, program)

    fun removeReminder(reminder: Reminder) = repository.removeReminder(reminder)

    /** Upcoming reminders of the current playlist, soonest first. */
    fun upcomingReminders(): List<Reminder> = state.value.let { it.library.upcomingReminders(it.activePlaylistId.orEmpty(), clock()) }

    // Collections

    fun toggleInCollection(id: String, item: ShowcaseItem) {
        when (item) {
            is ShowcaseItem.MovieItem -> repository.toggleInCollection(id, ItemKind.MOVIE, item.movie.id, item.title, item.posterUrl)
            is ShowcaseItem.SeriesItem -> {
                // A series is in a collection when one of its versions is: out of it, every version kept goes; into it, [item].
                val current = state.value
                val playlistId = current.activePlaylistId.orEmpty()
                val list = current.collections.firstOrNull { it.id == id }
                val kept = list?.let { collection ->
                    UiMappers.visibleSeriesVersions(current, item.series, UiMappers.showsIfReady(current)).filter { collection.contains(playlistId, ItemKind.SERIES, it.id) }
                }.orEmpty()
                if (kept.isEmpty()) {
                    repository.toggleInCollection(id, ItemKind.SERIES, item.series.id, item.title, item.posterUrl)
                } else {
                    kept.forEach { repository.toggleInCollection(id, ItemKind.SERIES, it.id, it.name, it.coverUrl) }
                }
            }
        }
    }

    /** Makes a collection, with the item in it when there is one. */
    fun newCollection(name: String, item: ShowcaseItem? = null) {
        val id = repository.createCollection(name)
        if (item != null) toggleInCollection(id, item)
    }

    /** A genre's titles of the playlist beyond the pages opened (kept on the device, and TMDb's most popular). */
    suspend fun genreTitles(genre: String): List<TrendingMatch> = repository.genreTitles(genre)

    /** TMDb's photo of the person kept on the device, if any. */
    suspend fun personPhoto(name: String): String? = repository.personPhoto(name)

    /** An actor or a director in My List, or out of it. */
    fun togglePerson(name: String, photoUrl: String?) = repository.togglePerson(name, photoUrl)

    fun keepPersonPhoto(name: String, photoUrl: String) = repository.keepPersonPhoto(name, photoUrl)

    suspend fun fillPersonPhotos(names: List<String>) = repository.fillPersonPhotos(names)

    /** Shares a collection with every profile, or takes a shared one back into the open profile. */
    fun setCollectionShared(id: String, shared: Boolean) = repository.setCollectionShared(id, shared)

    fun togglePersonInCollection(id: String, name: String, photoUrl: String?) = repository.togglePersonInCollection(id, name, photoUrl)

    /** Makes a collection holding the person. */
    fun newCollectionWithPerson(collection: String, name: String, photoUrl: String?) =
        repository.togglePersonInCollection(repository.createCollection(collection), name, photoUrl)

    fun renameCollection(id: String, name: String) = repository.renameCollection(id, name)

    fun deleteCollection(id: String) = repository.deleteCollection(id)

    fun toggleFavorite(row: ChannelRow) =
        repository.toggleFavorite(ItemKind.CHANNEL, row.channel.id, row.channel.name, row.channel.logoUrl)

    // Playback

    /**
     * Plays the movie [id]: that stream only. When it stops, the player asks before it plays another stream or version
     * (docs/PLAYBACK-RECOVERY.md). Main thread: the grouping only when already built.
     */
    fun playMovie(id: String, fromStart: Boolean = false) {
        val current = state.value
        current.content.movies.firstOrNull { it.id == id }?.let { movie ->
            val films = UiMappers.filmsIfReady(current)
            // Where another version of the same length was left, when this one has nothing newer (docs/VERSIONS.md).
            val visible = UiMappers.visibleVersions(current, movie, films)
            val shared = if (fromStart) null else UiMappers.sharedResume(current, movie, visible)
            // None: this version's length may not be known yet. The player reads it, and offers the place then.
            val elsewhere = if (fromStart || shared != null) null else UiMappers.placesElsewhere(current, movie, visible)
            emit(repository.playRequest(movie, fromStart, films.versions(movie), shared)?.copy(elsewhere = elsewhere))
        }
    }

    fun playEpisode(seriesId: String, episode: Episode) {
        state.value.content.series.firstOrNull { it.id == seriesId }?.let { emit(repository.playRequest(it, episode)) }
    }

    /** The channel as the catalogue has it now: one no longer in it (Home kept from the last start) plays nothing. */
    fun playChannel(row: ChannelRow) {
        if (afterRestoring { playChannel(row) }) return
        state.value.content.channels.firstOrNull { it.id == row.channel.id }?.let { emit(repository.playRequest(it)) }
    }

    /** What was asked while the saved catalogue is read ([afterRestoring]). */
    private var afterRestore: Job? = null

    /**
     * Home left before the catalogue was read (another page, Ondo in the background): what was asked on it then is
     * dropped, the player never opens over what the viewer went to.
     */
    fun cancelHeldPlay() {
        afterRestore?.cancel()
        afterRestore = null
    }

    /**
     * While the saved catalogue is read at a start, Home kept from the last start on screen (its titles not in the
     * catalogue yet): [action] once it is read, on the same playlist, the last one asked only. False otherwise (another
     * playlist being opened plays nothing of the one before, as always).
     */
    private fun afterRestoring(action: () -> Unit): Boolean {
        val current = state.value
        if (!current.isRestoring || savedHomeDone || savedHome.value.snapshot == null) return false
        val playlist = current.activePlaylistId
        afterRestore?.cancel()
        afterRestore = viewModelScope.launch {
            val restored = state.first { !it.isRestoring }
            if (restored.activePlaylistId == playlist) action()
        }
        return true
    }

    /** A programme of the guide from its start, from the provider's archive. */
    fun playReplay(channel: com.markedoe.ondo.core.model.Channel, programme: EpgProgram) = emit(repository.replayRequest(channel, programme))

    /** Movie: plays it. Series: the next episode (details loaded first when needed, see [preparing]). */
    fun play(item: ShowcaseItem) {
        if (afterRestoring { play(item) }) return
        when (item) {
            // A film's card plays its default version (the one in progress, chosen last, or best for the screen), the film
            // as the catalogue has it now: one no longer in it (Home kept from the last start) plays nothing.
            is ShowcaseItem.MovieItem -> {
                val current = state.value
                val movie = current.content.movies.firstOrNull { it.id == item.movie.id } ?: return
                val versions = UiMappers.visibleVersions(current, movie, UiMappers.filmsIfReady(current))
                playMovie(UiMappers.defaultVersion(current, movie, versions).id)
            }
            // The series as the catalogue has it now: one no longer in it (Home kept from the last start) plays nothing.
            // A series of several versions: its default one (the one watched last, chosen last, or best for the screen).
            is ShowcaseItem.SeriesItem -> {
                val current = state.value
                val listed = current.content.series.firstOrNull { it.id == item.series.id } ?: return
                val series = UiMappers.defaultSeriesVersion(current, listed, UiMappers.visibleSeriesVersions(current, listed, UiMappers.showsIfReady(current)))
                prepare(item.key) { nextEpisode(series)?.let { emit(repository.playRequest(series, it)) } }
            }
        }
    }

    /** Long press on a "Continue watching" card: the card goes. */
    fun removeFromContinueWatching(key: String) {
        val current = state.value
        val entry = current.library.progress(key) ?: return
        // The film goes, with its other versions in progress: one of them would take the card's place.
        val grouped = UiMappers.filmsIfReady(current)
        if (entry.kind != ItemKind.MOVIE || grouped.isGrouped) {
            repository.removeFromContinueWatching(key, UiMappers.behindCard(current, entry, grouped))
            return
        }
        // The catalogue not read or not grouped yet (Home kept from the last start): the others once it is, in the background,
        // but for one watched since or no longer in progress (a sync brought its watched mark), or another profile's.
        val pressed = repository.removeFromContinueWatching(key)
        viewModelScope.launch {
            val read = state.first { !it.isRestoring }
            val behind = withContext(computation) { UiMappers.behindCard(read, entry) }
            val now = state.value
            if (now.activeProfile.id != current.activeProfile.id) return@launch
            behind.filter { other -> now.library.progress(other)?.let { it.isResumable && it.lastWatchedAt <= pressed } == true }
                .forEach { repository.removeFromContinueWatching(it) }
        }
    }

    /**
     * A "Continue watching" card: the movie, episode or channel it stands for. A series' next episode has no entry yet
     * (its key says which); a finished one stands for its series while its seasons are not known: the next one plays.
     */
    fun resume(key: String) {
        if (afterRestoring { resume(key) }) return
        val current = state.value
        val entry = current.library.progress(key) ?: WatchEntry.ofKey(key)?.takeIf { it.kind == ItemKind.SERIES } ?: return
        when (entry.kind) {
            ItemKind.MOVIE -> playMovie(entry.itemId)
            ItemKind.CHANNEL -> current.content.channels.firstOrNull { it.id == entry.itemId }?.let { emit(repository.playRequest(it)) }
            ItemKind.SERIES -> {
                val series = current.content.series.firstOrNull { it.id == entry.itemId } ?: return
                if (entry.isFinished) return prepare(key) { nextEpisode(series)?.let { emit(repository.playRequest(series, it)) } }
                prepare(key) {
                    val details = seriesDetails(series).getOrNull() ?: return@prepare
                    details.seasons.flatMap { it.episodes }.firstOrNull { it.id == entry.episodeId }
                        ?.let { emit(repository.playRequest(series, it)) }
                }
            }
            ItemKind.PERSON -> Unit
        }
    }

    /** The page of a "Continue watching" card: the movie, or the series of the episode; none for a channel. */
    fun resumedTitle(key: String): ShowcaseItem? {
        val current = state.value
        val entry = current.library.progress(key) ?: WatchEntry.ofKey(key) ?: return null
        return when (entry.kind) {
            ItemKind.MOVIE -> current.content.movies.firstOrNull { it.id == entry.itemId }?.let { ShowcaseItem.MovieItem(it) }
            ItemKind.SERIES -> current.content.series.firstOrNull { it.id == entry.itemId }?.let { ShowcaseItem.SeriesItem(it) }
            ItemKind.CHANNEL, ItemKind.PERSON -> null
        }
    }

    /**
     * Gets a Play ready with [preparing] set to [key] meanwhile. Another tap on the same Play waits for this one (one
     * player, not two); a tap on another one replaces it.
     */
    private fun prepare(key: String, block: suspend () -> Unit) {
        if (_preparing.value == key) return
        preparingJob?.cancel()
        _preparing.value = key
        preparingJob = viewModelScope.launch {
            try {
                block()
            } finally {
                _preparing.compareAndSet(key, null)
            }
        }
    }

    /**
     * Details of the provider's series on Home's carousel and in Continue watching, fetched ahead so that their Play
     * starts at once: [PREFETCH_LIMIT] at most, one at a time. Stops when the caller is cancelled (Home left).
     */
    suspend fun prefetchSeries(home: HomeUiState) {
        // The series as the catalogue has them, once read (Home kept from the last start shows them before).
        val current = state.first { !it.isRestoring }
        val wanted = withContext(computation) {
            val resumed = home.continueWatching.mapNotNull { current.library.progress(it.key) ?: WatchEntry.ofKey(it.key) }
                .filter { it.kind == ItemKind.SERIES }
                .mapNotNull { UiMappers.series(current, it.itemId) }
            (home.hero.mapNotNull { (it.item as? ShowcaseItem.SeriesItem)?.series?.let { series -> UiMappers.series(current, series.id) } } + resumed)
                .distinctBy { it.id }
                // Without a provider's server, a series' episodes come with the playlist: nothing to fetch.
                .filter { it.xtreamSeriesId != null }
                .take(PREFETCH_LIMIT)
        }
        for (series in wanted) {
            if (series.id in state.value.seriesDetails) continue
            try {
                repository.details(series)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Play asks again, and says why if it still fails.
            } catch (_: OutOfMemoryError) {
                // A page too large for this device (the HTTP client hands the error over): not a stop of the app.
            }
        }
    }

    private suspend fun nextEpisode(series: Series): Episode? {
        val details = seriesDetails(series).getOrNull() ?: return null
        return UiMappers.nextEpisode(state.value, series, details)?.first
    }

    /**
     * A series' episodes ([OndoRepository.details]), or why they could not be had. A cancellation stays one (`runCatching`
     * would take it as a failure: an error shown for a page closed, the work after it done anyway).
     */
    private suspend fun seriesDetails(series: Series): Result<SeriesDetails> = try {
        Result.success(repository.details(series))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    } catch (error: OutOfMemoryError) {
        // A page too large for this device (the HTTP client hands the error over): not a stop of the app.
        Result.failure(error)
    }

    private fun emit(request: PlayRequest?) {
        if (request != null) _playRequests.trySend(request)
    }

    // Playlists and settings

    /** The playlist being added from the form, until it is added, refused, or the form is left ([cancelAddPlaylist]). */
    private var adding: Job? = null

    /** The playlist of [adding] is saved and in use: the add ends as it began, with its catalogue saved. */
    private var addCommitted = false
    private val _isAdding = MutableStateFlow(false)

    /** The form's Add runs: its button waits (not the background refreshes' [OndoState.isLoading]). */
    val isAdding: StateFlow<Boolean> = _isAdding.asStateFlow()

    /** The form was left once the playlist of [adding] was in: its end closes no form opened since. */
    private var addFormLeft = false
    private val _playlistAdded = MutableStateFlow(false)

    /**
     * The form's playlist is added: the form on screen closes, whichever one Add was pressed on (a rotation makes
     * another). False again once the form is left ([cancelAddPlaylist]).
     */
    val playlistAdded: StateFlow<Boolean> = _playlistAdded.asStateFlow()

    /** A form opens: nothing is added from it yet, whatever became of the one before (closed as the screen rotated). */
    fun addFormOpened() {
        _playlistAdded.value = false
    }

    /**
     * Adds the playlist of [form], once: a second Add while one runs adds nothing. Once it is added, [playlistAdded]
     * says so to the form, and [onAdded] runs (nothing of a screen in it: a rotation makes the screen again).
     */
    fun addPlaylist(form: PlaylistForm, onAdded: () -> Unit = {}) {
        if (adding?.isActive == true) return
        addCommitted = false
        addFormLeft = false
        _playlistAdded.value = false
        val committed = { addCommitted = true }
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = when (form) {
                    is PlaylistForm.Xtream -> repository.addPlaylist(form.name, form.server, form.username, form.password, committed = committed)
                    is PlaylistForm.M3u -> repository.addPlaylist(form.name, form.url, epgUrl = form.epgUrl, committed = committed)
                }
                if (result.isSuccess) {
                    _playlistAdded.value = !addFormLeft
                    onAdded()
                }
            } finally {
                if (adding === coroutineContext[Job]) {
                    adding = null
                    _isAdding.value = false
                }
            }
        }
        adding = job
        _isAdding.value = true
        job.start()
    }

    /**
     * The form was left (Back, or its page closed). Before its playlist is saved, the add stops there: nothing is added
     * and [addPlaylist]'s onAdded never runs. Once it is saved (Welcome leaves the screen for Home then), the add goes
     * on to its end: its catalogue saved, onAdded run.
     */
    fun cancelAddPlaylist() {
        addFormLeft = true
        _playlistAdded.value = false
        val job = adding ?: return
        if (addCommitted) return
        adding = null
        _isAdding.value = false
        job.cancel()
    }

    fun activate(id: String) = repository.activate(id)
    fun refresh() = repository.refresh()
    fun delete(id: String) = repository.delete(id)
    fun setShowAdultCategories(show: Boolean) = repository.setShowAdultCategories(show)

    // Profiles (docs/PROFILES.md)

    /** The profile in use, alone: the top bar's avatar follows it without the rest of the state. */
    val activeProfile: StateFlow<Profile> = repository.state.map { it.activeProfile }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, repository.state.value.activeProfile)


    fun switchProfile(id: String) = repository.switchProfile(id)
    fun checkPin(profile: Profile, pin: String) = repository.checkPin(profile, pin)
    fun unlockKidsSettings(pin: String) = repository.unlockKidsSettings(pin)
    fun addProfile(name: String, colorIndex: Int, symbol: String, isKids: Boolean, pin: String?) = repository.addProfile(name, colorIndex, symbol, isKids, pin)
    fun updateProfile(id: String, name: String, colorIndex: Int, symbol: String, isKids: Boolean, pin: String?, removePin: Boolean) =
        repository.updateProfile(id, name, colorIndex, symbol, isKids, pin, removePin)
    fun deleteProfile(id: String) = repository.deleteProfile(id)
    fun setLaunchProfile(id: String?) = repository.setLaunchProfile(id)
    fun setHideWatchedMovies(hide: Boolean) = repository.setHideWatchedMovies(hide)

    fun setGroupVersions(group: Boolean) = repository.setGroupVersions(group)

    fun setRowOrder(tab: String, arranged: List<String>, hidden: Collection<String>) = repository.setRowOrder(tab, arranged, hidden)

    fun resetRowOrder(tab: String) = repository.resetRowOrder(tab)

    /** Shows or hides Home's carousel (Settings → Row order, first under Home). */
    fun setHomeCarouselShown(shown: Boolean) = repository.setHomeCarouselShown(shown)

    /** Saves a selection (Settings → Row order → New selection); [id] null makes a new one. */
    fun saveSelection(id: String?, name: String, tags: List<String>, all: Boolean, tabs: List<String>) = repository.saveSelection(id, name, tags, all, tabs)

    fun deleteSelection(id: String) = repository.deleteSelection(id)

    /** The tags a selection can be made of, from the playlist's titles and what the device kept of them. */
    suspend fun selectionChoices(): SelectionChoices {
        val kept = repository.keptPosterFacts()
        return withContext(computation) { SelectionRows.choices(state.value, kept) }
    }

    fun setSyncOnLocalNetwork(on: Boolean) = repository.setSyncOnLocalNetwork(on)

    /** The devices sync on the local network found or heard from. */
    val syncDevices: StateFlow<List<SyncDevice>> = repository.syncDevices
    fun setPosterSort(sort: PosterSort) = repository.setPosterSort(sort)
    fun setLiveBuffer(seconds: Int) = repository.setLiveBuffer(seconds)
    fun setVodBuffer(seconds: Int) = repository.setVodBuffer(seconds)

    fun setMatchFrameRate(match: Boolean) = repository.setMatchFrameRate(match)

    fun setReserveStorage(id: String?) = repository.setReserveStorage(id)

    /** The open profile's sound language for a title nothing was chosen for; null: automatic (docs/TRACKS.md). */
    fun setAudioLanguage(code: String?) = repository.setTrackDefaults(repository.trackDefaults().copy(audio = code))

    /** The open profile's subtitle language for a title nothing was chosen for; null: off. */
    fun setSubtitleLanguage(code: String?) = repository.setTrackDefaults(repository.trackDefaults().copy(subtitles = code))

    fun setAutoRefreshHours(hours: Int) = repository.setAutoRefreshHours(hours)
    fun setCategoryHidden(categoryId: String, hidden: Boolean) = repository.setCategoryHidden(categoryId, hidden)
    fun setCategoriesHidden(categoryIds: Collection<String>, hidden: Boolean) = repository.setCategoriesHidden(categoryIds, hidden)
    fun setTagsHidden(tags: Collection<String>, hidden: Boolean) = repository.setTagsHidden(tags, hidden)
    fun setWordHidden(word: String, hidden: Boolean) = repository.setWordHidden(word, hidden)
    fun setUpdateAwards(update: Boolean) = repository.setUpdateAwards(update)

    fun setPrepareAhead(on: Boolean) = repository.setPrepareAhead(on)

    /**
     * Settings' "Prepare new titles", while Ondo is on screen (the caller stops it otherwise): what TMDb says about
     * the carousel's, the best rated, the new and the trending titles (cast and directors with their photos, backdrop,
     * rating) is fetched ahead at TMDb's pace and kept on the device, so their pages open at once. Needs the viewer's
     * TMDb token; titles already kept and recent are not asked again. Starts over with a new catalogue.
     */
    suspend fun prepareAhead() {
        // Never under the player nor just after it (docs/PLAYBACK-RECOVERY.md).
        combine(state, repository.quiet) { it, quiet -> PrepareInput(quiet && it.settings.prepareAhead && it.settings.tmdbToken != null && !it.tmdbRefused, it.content) }
            .distinctUntilChanged { old, new -> old.on == new.on && old.content === new.content }
            .collectLatest { input ->
                if (!input.on || preparedAhead.isRecent(input.content)) return@collectLatest
                // Not while the app is still starting or the catalogue is being shown.
                delay(PREPARE_START_DELAY_MS)
                val now = clock()
                val titles = withContext(computation) {
                    val current = state.value
                    // The carousel hidden: neither its titles nor those whose release it needs.
                    UiMappers.showcase(current).aheadTitles(now, PREPARE_LIMIT, carousel = !UiMappers.carouselHidden(current), day = carouselDay(current, carouselSince?.now ?: now))
                }
                try {
                    val askedBefore = repository.titlesAskedAhead.get()
                    val unansweredBefore = repository.titlesAheadUnanswered.get()
                    titles.forEachIndexed { index, item ->
                        val details = details(state.value, item)
                        val title = details?.title?.takeIf { it.isNotBlank() } ?: item.title
                        val year = item.year ?: details?.releaseDate?.take(4)?.toIntOrNull()
                        // Said on the top bar from the first title TMDb is really asked about: those the device kept
                        // are passed in a moment, and say nothing.
                        if (repository.titlesAskedAhead.get() != askedBefore) fetchingAhead.value = index + 1 to titles.size
                        repository.prepareTmdbMetadata(item.key, item is ShowcaseItem.SeriesItem, details?.tmdbId, title, year, changedAt = item.addedAt)
                    }
                    if (repository.titlesAheadUnanswered.get() == unansweredBefore) preparedAhead.done(input.content)
                } finally {
                    fetchingAhead.value = null
                }
            }
    }

    /**
     * A round over the whole catalogue ([prepareAhead], [fillCarouselReleases]) that got all its answers: the caller stops
     * and starts these each time Ondo leaves the screen and comes back (from the player, dozens of times an evening), and
     * the same round again would sort every title and read the store for nothing.
     */
    private inner class Round {
        @Volatile private var last: Triple<Known, String?, Long>? = null

        fun done(content: PlaylistContent) {
            last = Triple(Known(content), state.value.settings.tmdbToken, clock())
        }

        fun isRecent(content: PlaylistContent): Boolean =
            last.let { it != null && it.first.content === content && it.second == state.value.settings.tmdbToken && clock() - it.third in 0 until ROUND_AGAIN_MS }
    }

    private val preparedAhead = Round()
    private val carouselAsked = Round()

    /** How many times the carousel's candidates were looked for in the catalogue (the tests). */
    @VisibleForTesting internal val carouselRounds = AtomicInteger()

    private class PrepareInput(val on: Boolean, val content: PlaylistContent)

    /**
     * Home's carousel goes by release date ([com.markedoe.ondo.core.library.RecentReleases]), which TMDb gives: while Ondo
     * is on screen (the caller stops it otherwise), with the viewer's TMDb token, the titles that may have been released
     * lately ([com.markedoe.ondo.data.Showcase.releasesToAsk]) whose date the device does not know, or whose provider
     * changed them since TMDb was asked (a series' new episode), are asked in the background: [RatingFill.LIMIT] at most per
     * catalogue, two at a time at TMDb's pace (shared with the titles prepared ahead), kept on the device, and Home reads
     * them again twice ([RatingFill.run]), not at each answer. Nothing without a token; starts over with a new catalogue.
     */
    suspend fun fillCarouselReleases() {
        // Nothing while the viewer hides the carousel (Settings → Row order); shown again, it is filled at once. Never under
        // the player nor just after it.
        combine(state, repository.quiet) { it, quiet -> PrepareInput(quiet && it.settings.tmdbToken != null && !it.tmdbRefused && !UiMappers.carouselHidden(it), it.content) }
            .distinctUntilChanged { old, new -> old.on == new.on && old.content === new.content }
            .collectLatest { input ->
                if (!input.on || carouselAsked.isRecent(input.content)) return@collectLatest
                // Home draws first.
                delay(CAROUSEL_FILL_DELAY_MS)
                carouselRounds.incrementAndGet()
                val current = state.value
                val now = clock()
                val asked = withContext(computation) {
                    UiMappers.showcase(current).releasesToAsk(now).take(CAROUSEL_CANDIDATES).map { item ->
                        val details = details(current, item)
                        val title = details?.title?.takeIf { it.isNotBlank() } ?: item.title
                        val year = item.year ?: details?.releaseDate?.take(4)?.toIntOrNull()
                        item to releaseAsk(current.content, item, details?.tmdbId, title, year)
                    }
                }
                val unknown = repository.withoutReleaseDate(asked.associate { (item, a) -> item.key to (a.keys to item.addedAt) })
                val ask = RatingFill.toAsk(asked, isKnown = { it.first.key !in unknown })
                if (ask.isEmpty()) {
                    settleCarousel(current.content)
                    return@collectLatest
                }
                fillingCarousel.value = true
                val unansweredBefore = repository.titlesAheadUnanswered.get()
                try {
                    RatingFill.run(
                        ask,
                        fetch = { (item, a) -> repository.prepareTmdbRelease(item.key, a.series, a.tmdbId, a.title, a.year, item.addedAt, a.keys) },
                        resort = { carouselVersion.value += 1 },
                    )
                } finally {
                    fillingCarousel.value = false
                }
                // Only when TMDb answered for each (a title it does not know is an answer): out of reach or busy, the
                // dates are still to come, with a carousel perhaps, and a Home without one is not kept yet.
                if (repository.titlesAheadUnanswered.get() == unansweredBefore) settleCarousel(current.content)
            }
    }

    private val _ratingSortVersion = MutableStateFlow(0)

    /** Changes when a grid's fill brought TMDb ratings ([fillRatingSort]): the pages sorted by rating read them again. */
    val ratingSortVersion: StateFlow<Int> = _ratingSortVersion.asStateFlow()

    /**
     * What the device kept, read again when a grid's fill brought TMDb ratings ([fillRatingSort]): the posters' scores
     * follow, though neither Home nor the tabs are worked out again for it.
     */
    private val refilledFacts: Flow<Kept> = _ratingSortVersion.drop(1)
        .mapLatest { Kept(state.value.content, repository.keptPosterFacts()).also { kept -> latestKept = kept } }

    /**
     * TMDb's score of each title the device knows it of, by poster key, formatted ([UiMappers.posterScores]): what every
     * poster's badge shows, the same as a TV's header. Worked out off the main thread, again only when what is known
     * changes (TMDb's answers, what the device kept, the catalogue, the app's language), never as the posters scroll.
     * Until what the device kept is read at a cold start, the scores of Home kept from the last start
     * ([HomeSnapshot.scores]): its titles show theirs at once, the same as once read.
     */
    val posterScores: StateFlow<Map<String, String>> = combine(
        state.distinctUntilChanged { old, new ->
            old.content === new.content && old.tmdbRatings === new.tmdbRatings && old.trending === new.trending &&
                old.activePlaylistId == new.activePlaylistId && old.isReady == new.isReady
        },
        merge(keptFacts, refilledFacts),
        this.labels,
        savedHome,
    ) { state, kept, labels, home -> scoresOf(state, keptFor(state, kept), labels, home.snapshot) }
        .distinctUntilChanged()
        .flowOn(computation)
        .stateIn(viewModelScope, sharing, emptyMap())

    private fun scoresOf(state: OndoState, kept: Kept, labels: Labels, snapshot: HomeSnapshot?): Map<String, String> {
        val known = UiMappers.posterScores(state, kept.facts, labels.locale)
        // What the device kept was read for a catalogue (this one, or the one before it while it is read): it says it all.
        if (kept.isRead) return known
        val saved = snapshot?.takeIf { it.scores.isNotEmpty() && it.playlistId == state.activePlaylistId && it.fingerprint == HomeSnapshots.fingerprint(state, labels) }
            ?.scores ?: return known
        return if (known.isEmpty()) saved else saved + known
    }

    /**
     * A page sorted by rating shows [items] (in its order), in the caller's coroutine (cancelled when the page goes):
     * with the viewer's TMDb token, up to [RatingFill.LIMIT] of those TMDb never answered for are asked in the
     * background, two at a time at TMDb's pace (as the titles prepared ahead), kept on the device, and the page sorts
     * again twice ([RatingFill.run]), not at each answer. Nothing without a token.
     */
    suspend fun fillRatingSort(items: List<ShowcaseItem>) {
        val current = state.value
        if (current.settings.tmdbToken == null || current.tmdbRefused || items.isEmpty()) return
        val asked = withContext(computation) {
            items.associate { item ->
                val details = details(current, item)
                val title = details?.title?.takeIf { it.isNotBlank() } ?: item.title
                val year = item.year ?: details?.releaseDate?.take(4)?.toIntOrNull()
                item.key to ask(item is ShowcaseItem.SeriesItem, details?.tmdbId, title, year)
            }
        }
        val unanswered = repository.withoutTmdbAnswer(asked.mapValues { (_, a) -> a.keys })
        val ask = RatingFill.toAsk(items, isKnown = { it.key !in unanswered })
        RatingFill.run(
            ask,
            fetch = { item -> asked.getValue(item.key).let { repository.prepareTmdbRating(item.key, it.series, it.tmdbId, it.title, it.year, it.keys) } },
            resort = { _ratingSortVersion.value += 1 },
        )
    }

    /** A title TMDb is asked about, with its [keys] in the store ([MetadataKey.all]). */
    private class RatingAsk(val series: Boolean, val tmdbId: String?, val title: String, val year: Int?, val keys: List<String>)

    /** Told as a title's keys are read from its name (the tests: never on the main thread, once per title). */
    @VisibleForTesting @Volatile internal var onKeysRead: (() -> Unit)? = null

    /** Off the main thread: a title's keys are its name read with regular expressions. */
    private fun ask(series: Boolean, tmdbId: String?, title: String, year: Int?): RatingAsk {
        onKeysRead?.invoke()
        return RatingAsk(series, tmdbId, title, year, MetadataKey.all(series, tmdbId, title, year))
    }

    /** The carousel's candidates as last asked about, by poster key, for the catalogue they are of ([releaseAsk]). */
    @Volatile private var releaseAsks: Pair<PlaylistContent, java.util.concurrent.ConcurrentHashMap<String, RatingAsk>>? = null

    /** [ask], kept for the catalogue: the fill starts over each time Ondo comes back on screen (from the player too). */
    private fun releaseAsk(content: PlaylistContent, item: ShowcaseItem, tmdbId: String?, title: String, year: Int?): RatingAsk {
        val asks = releaseAsks?.takeIf { it.first === content }?.second
            ?: java.util.concurrent.ConcurrentHashMap<String, RatingAsk>().also { releaseAsks = content to it }
        asks[item.key]?.let { if (it.tmdbId == tmdbId && it.title == title && it.year == year) return it }
        return ask(item is ShowcaseItem.SeriesItem, tmdbId, title, year).also { asks[item.key] = it }
    }

    suspend fun checkAndSaveTmdbToken(token: String) = repository.checkAndSaveTmdbToken(token)
    fun removeTmdbToken() = repository.removeTmdbToken()
    fun acceptSuggestion(suggestion: TagSuggestion) = repository.setTagsHidden(suggestion.hidden, hidden = true)
    fun dismissTagSuggestion() = repository.dismissTagSuggestion()
    fun clearError() = repository.clearError()

    companion object {
        /** How long a film's page stays open before its other versions' details are asked ([loadVersionSpecs]). */
        const val VERSION_SPECS_IDLE_MS = 1_500L

        /** The device's clock moved this much more, or less, than the time that passed: it was set. */
        private const val CLOCK_SET_MS = 10 * 60_000L

        fun everyMinute(clock: () -> Long): Flow<Long> = flow {
            while (true) {
                emit(clock())
                delay(60_000)
            }
        }

        /** Series whose details Home fetches ahead, at most. */
        const val PREFETCH_LIMIT = 4

        /** The longest a tab is watched to be worked out ahead ([workOut]). */
        private const val WORK_OUT_LIMIT_MS = 60_000L

        /** How long a round over the catalogue that got its answers is not done again ([Round]). */
        const val ROUND_AGAIN_MS = 6 * 3_600_000L

        /** The carousel's candidates read at most, and the wait before asking about them (see [fillCarouselReleases]). */
        const val CAROUSEL_CANDIDATES = 2_000
        const val CAROUSEL_FILL_DELAY_MS = 2_000L

        /** How long background work must last before the top bar says it ([activity]). */
        const val ACTIVITY_SAID_AFTER_MS = 300L

        /** Details being fetched without a count to show ([fillCarouselReleases]). */
        private val NO_COUNT = 0 to 0

        /** Titles prepared ahead at most, and the wait before starting (see [prepareAhead]). */
        const val PREPARE_LIMIT = 300
        const val PREPARE_START_DELAY_MS = 10_000L

        /** TMDb is asked for people once typing pauses this long. */
        const val TMDB_PEOPLE_DEBOUNCE_MS = 400L

        /** TMDb is asked for people from three letters on ([OndoRepository.tmdbPeople]). */
        const val TMDB_PEOPLE_MIN_LENGTH = 3
    }
}
