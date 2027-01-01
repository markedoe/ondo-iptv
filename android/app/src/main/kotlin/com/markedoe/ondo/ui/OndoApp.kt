package com.markedoe.ondo.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.markedoe.ondo.BuildConfig
import com.markedoe.ondo.OndoApplication
import com.markedoe.ondo.core.model.PlaylistContent
import com.markedoe.ondo.data.RatePrompter
import com.markedoe.ondo.data.canOpenStoreListing
import com.markedoe.ondo.data.openStoreListing
import com.markedoe.ondo.R
import com.markedoe.ondo.diagnostics.LocalPageWatch
import com.markedoe.ondo.diagnostics.PageMark
import com.markedoe.ondo.diagnostics.PageState
import com.markedoe.ondo.diagnostics.rememberPageWatch
import com.markedoe.ondo.specWords
import com.markedoe.ondo.versionWords
import com.markedoe.ondo.core.library.Genres
import com.markedoe.ondo.core.library.ErrorAttribution
import com.markedoe.ondo.core.library.RowOrder
import com.markedoe.ondo.core.library.TitleMetadata
import com.markedoe.ondo.core.library.TrendingMatch
import com.markedoe.ondo.core.model.ContentType
import com.markedoe.ondo.data.ItemKind
import com.markedoe.ondo.data.LoadError
import com.markedoe.ondo.data.OndoState
import com.markedoe.ondo.data.PosterSort
import com.markedoe.ondo.data.TipsState
import com.markedoe.ondo.player.PlayerActivity
import com.markedoe.ondo.player.TitleData
import com.markedoe.ondo.player.TitleDataDialog
import com.markedoe.ondo.ui.components.LocalPosterMyList
import com.markedoe.ondo.ui.components.LocalShowsMyList
import com.markedoe.ondo.ui.components.LocalWatchedTitles
import com.markedoe.ondo.ui.components.LocalPosterScores
import com.markedoe.ondo.ui.components.posterScore
import com.markedoe.ondo.ui.components.PosterMyList
import com.markedoe.ondo.ui.components.TMDB_API_PAGE
import com.markedoe.ondo.ui.model.ShowcaseItem
import com.markedoe.ondo.ui.screens.AddPlaylistScreen
import com.markedoe.ondo.ui.screens.BrowseKind
import com.markedoe.ondo.ui.screens.BrowseScreen
import com.markedoe.ondo.ui.screens.BrowseUiState
import com.markedoe.ondo.ui.screens.CategoriesActions
import com.markedoe.ondo.ui.screens.CategoriesScreen
import com.markedoe.ondo.ui.screens.CollectionActions
import com.markedoe.ondo.ui.screens.CollectionScreen
import com.markedoe.ondo.ui.screens.CollectionUiState
import com.markedoe.ondo.ui.screens.DetailActions
import com.markedoe.ondo.ui.screens.GuideActions
import com.markedoe.ondo.ui.screens.GuideScreen
import com.markedoe.ondo.ui.screens.HelpScreen
import com.markedoe.ondo.ui.screens.HomeActions
import com.markedoe.ondo.ui.screens.HomeScreen
import com.markedoe.ondo.ui.screens.LiveActions
import com.markedoe.ondo.ui.screens.LiveScreen
import com.markedoe.ondo.ui.screens.LocalPlaylistOrderLabel
import com.markedoe.ondo.ui.screens.MovieDetailScreen
import com.markedoe.ondo.ui.screens.MovieDetailUiState
import com.markedoe.ondo.ui.screens.MyListActions
import com.markedoe.ondo.ui.screens.MyListKind
import com.markedoe.ondo.ui.screens.MyListScreen
import com.markedoe.ondo.ui.screens.ParentGate
import com.markedoe.ondo.ui.screens.PersonActions
import com.markedoe.ondo.ui.screens.PersonScreen
import com.markedoe.ondo.ui.screens.PersonUiState
import com.markedoe.ondo.ui.screens.PickedFile
import com.markedoe.ondo.ui.screens.PosterGridScreen
import com.markedoe.ondo.ui.screens.ProfileEditScreen
import com.markedoe.ondo.ui.screens.ProfilesActions
import com.markedoe.ondo.ui.screens.ProfilesScreen
import com.markedoe.ondo.ui.screens.RemindersScreen
import com.markedoe.ondo.ui.screens.SearchScreen
import com.markedoe.ondo.ui.screens.SeriesDetailScreen
import com.markedoe.ondo.ui.screens.SeriesDetailUiState
import com.markedoe.ondo.ui.screens.SettingsActions
import com.markedoe.ondo.ui.screens.SettingsScreen
import com.markedoe.ondo.ui.screens.VodActions
import com.markedoe.ondo.ui.screens.VodScreen
import com.markedoe.ondo.ui.screens.RowOrderActions
import com.markedoe.ondo.ui.screens.RowOrderScreen
import com.markedoe.ondo.ui.screens.SelectionActions
import com.markedoe.ondo.ui.screens.SelectionScreen
import com.markedoe.ondo.ui.screens.SelectionUiState
import com.markedoe.ondo.ui.screens.SelectionsActions
import com.markedoe.ondo.ui.screens.SelectionsScreen
import com.markedoe.ondo.ui.screens.SelectionsUiState
import com.markedoe.ondo.ui.tv.TvRowOrderScreen
import com.markedoe.ondo.ui.tv.TvSelectionScreen
import com.markedoe.ondo.ui.tv.TvSelectionsScreen
import com.markedoe.ondo.ui.screens.WebPageScreen
import com.markedoe.ondo.ui.screens.WelcomeScreen
import com.markedoe.ondo.ui.theme.OndoColors
import com.markedoe.ondo.ui.tv.FocusEntry
import com.markedoe.ondo.ui.tv.FocusMemory
import com.markedoe.ondo.ui.tv.LocalFocusMemory
import com.markedoe.ondo.ui.tv.LocalTitleHeaders
import com.markedoe.ondo.ui.tv.TelevisionFrame
import com.markedoe.ondo.ui.tv.TitleHeaders
import com.markedoe.ondo.ui.tv.TvCategoriesScreen
import com.markedoe.ondo.ui.tv.TvHomeScreen
import com.markedoe.ondo.ui.tv.TvMovieDetailScreen
import com.markedoe.ondo.ui.tv.TvNavigationFrame
import com.markedoe.ondo.ui.tv.TvSearchScreen
import com.markedoe.ondo.ui.tv.TvSeriesDetailScreen
import com.markedoe.ondo.ui.tv.TvSettingsScreen
import com.markedoe.ondo.ui.tv.isTelevision
import com.markedoe.ondo.ui.tv.rememberFocusMemory
import com.markedoe.ondo.ui.tv.tvSafeArea
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

const val PRIVACY_URL = "https://markedoe.github.io/ondo-iptv/privacy.html"
const val SUPPORT_URL = "https://markedoe.github.io/ondo-iptv/support.html"

private const val PAGE_FADE_MS = 220
private const val FILTER_DEBOUNCE_MS = 150L

/** How long the viewer is back on a page before the rating prompt may be asked for (a pause, not the moment they land). */
private const val RATE_PROMPT_PAUSE_MS = 2_000L

/**
 * The whole app: welcome until a playlist exists, then the tabs and their pages. [launch]: when Ondo was last opened
 * again from the launcher (0: not), which brings a TV back to Home.
 */
@Composable
fun OndoApp(viewModel: OndoViewModel, launch: Long = 0L) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viewModel, lifecycle) {
        // While Ondo is on screen only: a title that took long to start (a series' episodes still loading) after the
        // user left waits for their return, rather than opening the player over another app.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.playRequests.collect { request -> context.startActivity(PlayerActivity.intent(context, request)) }
        }
    }
    // Back on a page after a title watched to the end in the player: Google Play's own rating card, when the rating
    // prompt's rules allow it (docs/RATING.md). After a short pause on the page, never over the player, never at launch.
    val television = isTelevision()
    val activity = LocalActivity.current
    LaunchedEffect(viewModel, lifecycle, television) {
        val app = context.applicationContext as? OndoApplication ?: return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // Nothing at all unless a title was just watched to the end: no wait, no file read.
            if (!app.ratePrompt.pending) return@repeatOnLifecycle
            delay(RATE_PROMPT_PAUSE_MS)
            val ask = app.ratePrompt.take(television) {
                val now = viewModel.state.value
                RatePrompter.Situation(
                    kids = now.activeProfile.isKids,
                    playing = app.repository.isPlaying,
                    playlistLoaded = now.isReady && now.error == null && !now.content.isEmpty,
                )
            }
            if (ask) activity?.let { app.reviews.request(it) }
        }
    }
    // Settings' "Prepare new titles": only while Ondo is on screen.
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.prepareAhead() }
    }
    // The carousel's release dates (with a TMDb token): only while Ondo is on screen.
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.fillCarouselReleases() }
    }
    TelevisionFrame {
        when {
            !state.isReady -> Box(Modifier.fillMaxSize())
            state.playlists.isEmpty() -> FocusEntry(Modifier.tvSafeArea()) { Onboarding(viewModel) }
            // With several profiles, "Who's watching?" first, unless one is ticked "Always open this profile".
            state.needsProfileSelection -> ProfilesScreen(
                profiles = state.profiles,
                active = state.activeProfile,
                launchProfileId = state.settings.launchProfileId,
                whoIsWatching = true,
                actions = ProfilesActions(
                    onSwitch = { profile, alwaysOpen ->
                        if (alwaysOpen) viewModel.setLaunchProfile(profile.id)
                        viewModel.switchProfile(profile.id)
                    },
                    onCheckPin = viewModel::checkPin,
                ),
            )
            // A page of the profile left (its tabs' saved pages, the page on screen) is never reached from another
            // profile: the viewer's switch, or the profile in use deleted by sync, starts the pages anew on the Home of
            // the one that opens. A profile renamed or added by sync leaves the screen as it is. The count starts again at each launch, so the profile opened is part
            // of the key: pages saved before the process was killed come back to the profile they were left in only.
            else -> {
                val opened = remember(state.profileSwitches) { state.activeProfile.id }
                key(state.profileSwitches, opened) { MainTabs(viewModel, launch) }
            }
        }
    }
}

@Composable
private fun Onboarding(viewModel: OndoViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var adding by rememberSaveable { mutableStateOf(false) }
    if (adding) {
        var picked by remember { mutableStateOf<PickedFile?>(null) }
        // System back returns to the welcome screen (without it, back closed the app).
        BackHandler { adding = false; viewModel.clearError() }
        val isAdding by viewModel.isAdding.collectAsStateWithLifecycle()
        AddPlaylistLeft(viewModel)
        AddPlaylistScreen(
            // Added, the tabs take this page's place ([OndoApp]).
            onSave = { form -> viewModel.addPlaylist(form) },
            onBack = { adding = false; viewModel.clearError() },
            isLoading = isAdding,
            error = state.error?.let { loadErrorText(it) },
            onPickFile = rememberPlaylistFilePicker { picked = it },
            pickedFile = picked,
        )
    } else {
        Box(Modifier.fillMaxSize()) {
            val syncDevices by viewModel.syncDevices.collectAsStateWithLifecycle()
            WelcomeScreen(
                onAddPlaylist = { adding = true },
                syncOn = state.settings.syncOnLocalNetwork,
                syncDevices = syncDevices,
                onSync = viewModel::setSyncOnLocalNetwork,
            )
            ErrorSnackbar(viewModel, Modifier.align(Alignment.BottomCenter), onRetry = null)
        }
    }
}

/**
 * The Add a playlist form left (Back, its page closed) stops its add: the playlist in use stays, and nothing is added
 * or closed later. Not when the activity is only made again (a rotation): the add goes on for the new one.
 */
@Composable
private fun AddPlaylistLeft(viewModel: OndoViewModel) {
    val activity = LocalActivity.current
    DisposableEffect(viewModel) {
        onDispose { if (activity?.isChangingConfigurations != true) viewModel.cancelAddPlaylist() }
    }
}

@Composable
private fun MainTabs(viewModel: OndoViewModel, launch: Long) {
    // The top bar's avatar: the profile in use only (the whole state would recompose the frame at each change).
    val activeProfile by viewModel.activeProfile.collectAsStateWithLifecycle()
    // The bar's playlist status: when it was updated, again each minute (not the whole state either).
    val playlistStatus by viewModel.playlistStatus.collectAsStateWithLifecycle()
    // What runs in the background (the playlist read or updated, its titles sorted, the guide, details): said on the bar.
    // Read where it is drawn only ([TvNavigationFrame]'s line): its count changes often, the tabs are not drawn again for it.
    val backgroundActivity = viewModel.activity.collectAsStateWithLifecycle()
    val navController = rememberNavController()
    val entry by navController.currentBackStackEntryAsState()
    var selected by rememberSaveable { mutableStateOf(TopLevel.HOME) }
    LaunchedEffect(entry) {
        val destination = entry?.destination ?: return@LaunchedEffect
        TopLevel.entries.firstOrNull { destination.hasRoute(it.route::class) }?.let { selected = it }
    }
    val television = isTelevision()
    // Opened again from the launcher on a TV: Home, whatever page was left open (Home itself back at its top).
    var handledLaunch by rememberSaveable { mutableLongStateOf(launch) }
    LaunchedEffect(launch) {
        if (launch == 0L || launch == handledLaunch) return@LaunchedEffect
        handledLaunch = launch
        if (television) navController.popBackStack(Routes.Home, inclusive = false)
    }
    val destination = entry?.destination
    // On a TV, Search is a page of its own, without the top bar: Back closes it.
    val tabPage = TopLevel.entries.any { destination?.hasRoute(it.route::class) == true }
    // A category's or a genre's titles keep the bar, on the tab they were opened from.
    val categoryPage = destination?.hasRoute(Routes.Grid::class) == true || destination?.hasRoute(Routes.Browse::class) == true
    val frame: @Composable (@Composable () -> Unit) -> Unit = if (isTelevision()) {
        { pages ->
            TvNavigationFrame(
                selected = selected,
                showBar = tabPage || categoryPage,
                tabPage = tabPage,
                onSelect = { tab -> navController.openTabFromBar(tab, reselected = tab == selected && !tabPage) },
                onSearch = { navController.openSearch(viewModel) },
                onSettings = { navController.navigate(Routes.Settings) },
                profile = activeProfile,
                onProfiles = { navController.navigate(Routes.Profiles) },
                playlist = playlistStatus,
                activity = { backgroundActivity.value },
                content = pages,
            )
        }
    } else {
        { pages -> OndoNavigationFrame(selected, onSelect = navController::openTab, content = pages) }
    }
    // On a TV, OK held on a poster adds it to My List or takes it away; those kept show a check mark.
    val myList = if (isTelevision()) rememberPosterMyList(viewModel) else null
    // On a TV, the header above the posters of Home, the Movies and Series tabs and a category's titles.
    val headers = if (isTelevision()) rememberTitleHeaders(viewModel) else null
    // On every device: the watched titles, whose thumbnails show a check mark.
    val watched = rememberWatchedTitles(viewModel)
    // On every device: TMDb's score of the titles known, on their thumbnails (worked out off the main thread).
    val scores by viewModel.posterScores.collectAsStateWithLifecycle()
    // The activity's lifecycle, not a page's: a page closing still answers Back ([PageBack]).
    val lifecycleOwner = LocalLifecycleOwner.current
    val pageStack = remember(navController, lifecycleOwner) { PageStack(navController, lifecycleOwner) }
    frame {
        CompositionLocalProvider(LocalPosterMyList provides myList, LocalTitleHeaders provides headers, LocalWatchedTitles provides watched, LocalPosterScores provides scores, LocalPageStack provides pageStack) {
            Box(Modifier.fillMaxSize()) {
                // A short fade between pages (the default crossfade lasts 700 ms).
                NavHost(
                    navController,
                    startDestination = Routes.Home,
                    enterTransition = { fadeIn(tween(PAGE_FADE_MS)) },
                    exitTransition = { fadeOut(tween(PAGE_FADE_MS)) },
                    popEnterTransition = { fadeIn(tween(PAGE_FADE_MS)) },
                    popExitTransition = { fadeOut(tween(PAGE_FADE_MS)) },
                ) {
                    page<Routes.Home>(TvMargins.NONE) { HomeDestination(viewModel, navController, launch) }
                    page<Routes.Movies>(TvMargins.HEADER) { VodDestination(viewModel, navController, series = false) }
                    page<Routes.Series>(TvMargins.HEADER) { VodDestination(viewModel, navController, series = true) }
                    page<Routes.Live>(TvMargins.TAB) { LiveDestination(viewModel, navController) }
                    page<Routes.Search> { SearchDestination(viewModel, navController) }
                    page<Routes.MyList>(TvMargins.TAB) { MyListDestination(viewModel, navController) }
                    page<Routes.MovieDetail>(TvMargins.NONE) { MovieDestination(viewModel, navController, it.toRoute<Routes.MovieDetail>().id) }
                    page<Routes.SeriesDetail>(TvMargins.NONE) { SeriesDestination(viewModel, navController, it.toRoute<Routes.SeriesDetail>().id) }
                    page<Routes.Person> { PersonDestination(viewModel, navController, it.toRoute<Routes.Person>().name) }
                    page<Routes.Browse>(TvMargins.HEADER) { BrowseDestination(viewModel, navController, it.toRoute()) }
                    page<Routes.Guide> { GuideDestination(viewModel, navController) }
                    page<Routes.Reminders> { RemindersDestination(viewModel, navController) }
                    page<Routes.Collection> { CollectionDestination(viewModel, navController, it.toRoute<Routes.Collection>().id) }
                    page<Routes.Grid>(TvMargins.HEADER) { GridDestination(viewModel, navController, it.toRoute()) }
                    page<Routes.Settings>(TvMargins.NONE) { ParentGated(viewModel, navController) { SettingsDestination(viewModel, navController) } }
                    page<Routes.Categories> { route -> ParentGated(viewModel, navController) { CategoriesDestination(viewModel, navController, route.toRoute()) } }
                    page<Routes.Profiles>(TvMargins.NONE) { ProfilesDestination(viewModel, navController) }
                    page<Routes.ProfileEdit>(TvMargins.NONE, entry = false) { route -> ParentGated(viewModel, navController) { ProfileEditDestination(viewModel, navController, route.toRoute<Routes.ProfileEdit>().id) } }
                    page<Routes.RowOrder> { ParentGated(viewModel, navController) { RowOrderDestination(viewModel, navController) } }
                    page<Routes.Selections> { ParentGated(viewModel, navController) { SelectionsDestination(viewModel, navController) } }
                    page<Routes.SelectionEdit> { route -> ParentGated(viewModel, navController) { SelectionDestination(viewModel, navController, route.toRoute()) } }
                    page<Routes.Help> {
                        val open = rememberPageOpener(navController)
                        HelpScreen(
                            onBack = { navController.leavePage() },
                            onSupport = { open(SUPPORT_URL) },
                            diagnostics = BuildConfig.DIAGNOSTICS_RELAY.isNotEmpty(),
                        )
                    }
                    page<Routes.Web> {
                        WebPageScreen(it.toRoute<Routes.Web>().url, allowed = setOf(PRIVACY_URL, SUPPORT_URL), onBack = { navController.leavePage() })
                    }
                    page<Routes.AddPlaylist> { ParentGated(viewModel, navController) {
                        val state by viewModel.state.collectAsStateWithLifecycle()
                        var picked by remember { mutableStateOf<PickedFile?>(null) }
                        // A refresh error still on screen when the form opens is not the form's.
                        var opened by rememberSaveable { mutableStateOf(false) }
                        LaunchedEffect(Unit) {
                            if (!opened) {
                                viewModel.clearError()
                                viewModel.addFormOpened()
                            }
                            opened = true
                        }
                        val isAdding by viewModel.isAdding.collectAsStateWithLifecycle()
                        // Read by the form on screen: the one made again by a rotation closes, not the one Add was pressed
                        // on. Only the form itself goes: never a page opened over it or under it meanwhile.
                        val added by viewModel.playlistAdded.collectAsStateWithLifecycle()
                        BackWhenGone(added, navController)
                        AddPlaylistLeft(viewModel)
                        AddPlaylistScreen(
                            onSave = { form -> viewModel.addPlaylist(form) },
                            onBack = { viewModel.clearError(); navController.leavePage() },
                            isLoading = isAdding || added,
                            error = state.error?.let { loadErrorText(it) },
                            onPickFile = rememberPlaylistFilePicker { picked = it },
                            pickedFile = picked,
                        )
                    } }
                }
                if (entry?.destination?.hasRoute(Routes.AddPlaylist::class) != true) {
                    ErrorSnackbar(viewModel, Modifier.align(Alignment.BottomCenter), onRetry = viewModel::refresh)
                }
            }
        }
    }
}

/**
 * The watched titles' keys (`UiMappers.watchedKeys`): made off the main thread, and again only when the history, the
 * catalogue, the seasons known or the playlist change, so that scrolling a row or a grid never computes them.
 */
@Composable
private fun rememberWatchedTitles(viewModel: OndoViewModel): Set<String> {
    val keys = remember(viewModel) {
        viewModel.state
            .distinctUntilChanged { old, new ->
                // The library and the settings whole: a hidden category or a profile changes the versions a series' check
                // mark is taken among (`UiMappers.watchedKeys`).
                old.library === new.library && old.content === new.content && old.seriesDetails === new.seriesDetails &&
                    old.settings == new.settings && old.profiles == new.profiles
            }
            .map(UiMappers::watchedKeys)
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
    }
    val watched by keys.collectAsStateWithLifecycle(emptySet())
    return watched
}

/** My List on the posters: the titles kept, and OK held adding one or taking it away, said in a short message. */
@Composable
private fun rememberPosterMyList(viewModel: OndoViewModel): PosterMyList {
    val context = LocalContext.current
    val kept = remember(viewModel) { viewModel.state.map(UiMappers::myListKeys).distinctUntilChanged() }
    val keys by kept.collectAsStateWithLifecycle(remember(viewModel) { UiMappers.myListKeys(viewModel.state.value) })
    return remember(viewModel, keys, context) {
        PosterMyList(keys) { item ->
            val removed = UiMappers.isFavorite(viewModel.state.value, item)
            viewModel.toggleMyList(item)
            Toast.makeText(context, if (removed) R.string.my_list_removed else R.string.my_list_added, Toast.LENGTH_SHORT).show()
        }
    }
}

/**
 * The tabs around the pages: a bottom bar on phones, a rail on tablets and Chromebooks (a TV has its top bar). On
 * black, the chosen tab white on a grey pill, the others grey: no colour of its own.
 */
@Composable
fun OndoNavigationFrame(selected: TopLevel, onSelect: (TopLevel) -> Unit, content: @Composable () -> Unit) {
    val itemColors = NavigationSuiteDefaults.itemColors(
        navigationBarItemColors = NavigationBarItemDefaults.colors(
            selectedIconColor = Color.White,
            selectedTextColor = Color.White,
            indicatorColor = OndoColors.SurfaceHigh,
            unselectedIconColor = OndoColors.Secondary,
            unselectedTextColor = OndoColors.Secondary,
        ),
        navigationRailItemColors = NavigationRailItemDefaults.colors(
            selectedIconColor = Color.White,
            selectedTextColor = Color.White,
            indicatorColor = OndoColors.SurfaceHigh,
            unselectedIconColor = OndoColors.Secondary,
            unselectedTextColor = OndoColors.Secondary,
        ),
    )
    NavigationSuiteScaffold(
        navigationSuiteItems = {
            TopLevel.entries.forEach { tab ->
                item(
                    selected = tab == selected,
                    onClick = { onSelect(tab) },
                    icon = { Icon(tab.icon, contentDescription = null) },
                    // On one line, smaller where it is long ("TV en direct"), without the extra letter spacing.
                    label = {
                        Text(
                            stringResource(tab.label),
                            style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.sp),
                            maxLines = 1,
                            autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = 12.sp),
                        )
                    },
                    colors = itemColors,
                    modifier = Modifier.testTag(tab.tag),
                )
            }
        },
        navigationSuiteColors = NavigationSuiteDefaults.colors(
            navigationBarContainerColor = OndoColors.Ink,
            navigationBarContentColor = Color.White,
            navigationRailContainerColor = OndoColors.Ink,
            navigationRailContentColor = Color.White,
        ),
        containerColor = OndoColors.Ink,
        content = content,
    )
}

/** Loading failures (the cached catalogue stays on screen), with a retry when [onRetry] is given. */
@Composable
private fun ErrorSnackbar(viewModel: OndoViewModel, modifier: Modifier, onRetry: (() -> Unit)?) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val host = remember { SnackbarHostState() }
    val message = state.error?.let { stringResource(R.string.error_playlist, loadErrorText(it)) }
    val retry = stringResource(R.string.try_again)
    LaunchedEffect(message) {
        if (message == null) return@LaunchedEffect
        val result = host.showSnackbar(message, actionLabel = retry.takeIf { onRetry != null }, withDismissAction = true, duration = SnackbarDuration.Long)
        viewModel.clearError()
        if (result == SnackbarResult.ActionPerformed) onRetry?.invoke()
    }
    SnackbarHost(host, modifier.testTag("errorSnackbar"))
}

/**
 * How a page keeps clear of a TV's edges: by itself (pictures to the edges), as a tab under the top bar, or within the
 * margins. [HEADER]: a tab's margins kept by the page itself, its header running to the edges ([TvHeaderAbove]).
 */
private enum class TvMargins { NONE, TAB, SAFE_AREA, HEADER }

/** A page of the app, which keeps where the remote's focus was while another page is open (see [FocusMemory]). */
private inline fun <reified T : Any> NavGraphBuilder.page(
    margins: TvMargins = TvMargins.SAFE_AREA,
    /** False: the page gives itself the focus (the profile page, its name field), without [FocusEntry]. */
    entry: Boolean = true,
    noinline content: @Composable (NavBackStackEntry) -> Unit,
) {
    composable<T> { backStackEntry ->
        // Before the page's content: a Back of the page's own (a row being moved put back, a menu closed) comes first.
        PageBack(backStackEntry)
        val modifier = if (margins == TvMargins.NONE || margins == TvMargins.HEADER) Modifier else Modifier.tvSafeArea(tab = margins == TvMargins.TAB)
        // The page's kind only (`MovieDetail`), for Live diagnostics; null in an ordinary build.
        val watch = rememberPageWatch(T::class.java.name.substringAfterLast('$'))
        CompositionLocalProvider(LocalFocusMemory provides rememberFocusMemory(), LocalPageWatch provides watch) {
            if (entry) FocusEntry(modifier) { content(backStackEntry) } else Box(modifier) { content(backStackEntry) }
        }
    }
}

/**
 * Each tab keeps its own back stack, like the system apps. Search is no page of the tab it was opened from: a tab
 * chosen from it, or from a page it opened, leaves it behind (that tab's stack kept without it), so the tab opens on
 * its own page and not on Search again.
 */
private fun NavHostController.openTab(tab: TopLevel) {
    popBackStack<Routes.Search>(inclusive = true, saveState = false)
    navigate(tab.route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/**
 * A tab chosen on a TV's bar opens on the tab's own page, always: its rows, never a category's titles opened from them.
 * The tab shown, chosen from a page of its own (a category's titles), goes back to the tab's page; another tab brings
 * back its page as it was left (its scroll, its focus), without the pages opened over it, which [openTab] would restore
 * with it.
 */
private fun NavHostController.openTabFromBar(tab: TopLevel, reselected: Boolean) {
    if (reselected && popBackStack(tab.route, inclusive = false)) return
    openTab(tab)
    popBackStack(tab.route, inclusive = false)
}

/**
 * Search opened anew from a page (its magnifying glass, the TV's bar): empty, without the last search's filters. It
 * sits right above Home: Back from it goes to Home, never to a search made before (the tab's pages are kept for later).
 */
private fun NavHostController.openSearch(viewModel: OndoViewModel) {
    viewModel.newSearch()
    navigate(Routes.Search) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
    }
}

private fun NavHostController.open(item: ShowcaseItem) = when (item) {
    is ShowcaseItem.MovieItem -> navigate(Routes.MovieDetail(item.movie.id))
    is ShowcaseItem.SeriesItem -> navigate(Routes.SeriesDetail(item.series.id))
}

/** The app's pages, and the lifecycle of the activity they are in. */
private class PageStack(val navController: NavHostController, val lifecycleOwner: LifecycleOwner)

private val LocalPageStack = staticCompositionLocalOf<PageStack?> { null }

/**
 * The system's Back on [page], which closes one page however quickly it is pressed again ([leavePage]). On a TV, every
 * page that Back closes answers it from the start, so that two presses waiting behind a busy main thread close one page
 * too; the tabs' own pages leave it to the top bar ([TvNavigationFrame]). On a phone, the navigation keeps it (it draws
 * the page under it during the gesture), and only a page already closed, its fade still showing it, answers.
 * Never the start page: Back leaves the app from it.
 */
@Composable
private fun PageBack(page: NavBackStackEntry) {
    val pages = LocalPageStack.current ?: return
    val television = isTelevision()
    val current by pages.navController.currentBackStackEntryAsState()
    // Whole on screen once: from then on, not on screen means that it comes back, the page over it closed.
    LaunchedEffect(page) { page.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { page.savedStateHandle[PAGE_SHOWN] = true } }
    // A page seen under a Back gesture was not on screen yet: it is not a closed one.
    val wasCurrent = remember(page) { mutableStateOf(false) }
    val isCurrent = current?.id == page.id
    LaunchedEffect(isCurrent) { if (isCurrent) wasCurrent.value = true }
    val closed = current != null && !isCurrent && wasCurrent.value
    val destination = page.destination
    val enabled = when {
        destination.hasRoute(Routes.Home::class) -> false
        television -> TopLevel.entries.none { destination.hasRoute(it.route::class) }
        else -> closed
    }
    CompositionLocalProvider(LocalLifecycleOwner provides pages.lifecycleOwner) {
        BackHandler(enabled) { pages.navController.leavePage() }
    }
}

/** In a page's saved state: it was on screen, whole, before; not yet for a page just opened ([leavePage]). */
private const val PAGE_SHOWN = "pageShown"

/**
 * Closes the page on screen, once: a second press right after (Back pressed twice quickly) is ignored while the page
 * under it is coming back, rather than closing that one too. A page just opened closes at the first press, its fade-in
 * still running: the viewer opened the wrong one. Never the start page. Whether it closed one. The only way a page goes
 * back.
 */
private fun NavHostController.leavePage(): Boolean {
    val page = currentBackStackEntry ?: return false
    if (previousBackStackEntry == null) return false
    val comingBack = !page.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && page.savedStateHandle.get<Boolean>(PAGE_SHOWN) == true
    return !comingBack && popBackStack()
}

@Composable
private fun Loading() {
    val label = stringResource(R.string.loading)
    PageMark(PageState.LOADING)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.semantics { contentDescription = label })
    }
}

/**
 * Whether what a tab shows is [profileId]'s, the profile in use's (null: made without one). A tab keeps its last state
 * while no one watches it, and until the new one is worked out: after a profile switch, the profile left's.
 */
private fun OndoViewModel.isActive(profileId: String?): Boolean = profileId == null || profileId == state.value.activeProfile.id

@Composable
private fun HomeDestination(viewModel: OndoViewModel, navController: NavHostController, launch: Long) {
    val home by viewModel.home.collectAsStateWithLifecycle()
    val preparing by viewModel.preparing.collectAsStateWithLifecycle()
    // Play chosen on Home kept from the last start waits for the catalogue: dropped once Home is left (another page,
    // Ondo in the background), so that the player never opens over what the viewer went to.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(viewModel, lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) viewModel.cancelHeldPlay() }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            viewModel.cancelHeldPlay()
        }
    }
    // What the page keeps of itself (its place, whether the remote was used) outlives the page loading again,
    // and its profile renamed by sync; another profile taking its place builds the pages anew ([OndoApp]).
    val kept = rememberSaveableStateHolder()
    // Never the Home of the profile left, kept while the new one's is worked out.
    val state = home?.takeIf { viewModel.isActive(it.profile?.id) } ?: return Loading()
    // The series of the carousel and of Continue watching are fetched ahead while Home is shown: Play starts at once.
    LaunchedEffect(state.hero.map { it.item.key }, state.continueWatching.map { it.key }) { viewModel.prefetchSeries(state) }
    val actions = HomeActions(
            onOpen = navController::open,
            onPlay = viewModel::play,
            onToggleMyList = { viewModel.toggleMyList(it) },
            onResume = { viewModel.resume(it.key) },
            onRemoveResume = { viewModel.removeFromContinueWatching(it.key) },
            onOpenResume = { item -> viewModel.resumedTitle(item.key)?.let(navController::open) },
            onSeeAllMyList = { navController.navigate(Routes.Grid(series = false, myList = true, anyType = true)) },
            onSeeAllRow = { source, series -> navController.navigate(Routes.Grid(series = series, source = source.name)) },
            onSeeAllSelection = { id -> navController.navigate(Routes.Grid(series = false, anyType = true, selection = id, selectionTab = RowOrder.HOME)) },
            onSeeAllLive = { navController.openTab(TopLevel.LIVE) },
            onPlayChannel = viewModel::playChannel,
            onPlaylists = { navController.navigate(Routes.Settings) },
            onSettings = { navController.navigate(Routes.Settings) },
            onProfiles = { navController.navigate(Routes.Profiles) },
            onSearch = { navController.openSearch(viewModel) },
            onAcceptSuggestion = viewModel::acceptSuggestion,
            onChooseCategories = {
                viewModel.dismissTagSuggestion()
                navController.navigate(Routes.Categories())
            },
            onDismissSuggestion = viewModel::dismissTagSuggestion,
            onRowOrder = { navController.navigate(Routes.RowOrder) },
            onCarouselSeen = viewModel::carouselSeen,
            onCarouselShown = viewModel::carouselShown,
            onShowBackdrop = viewModel::wantBackdrop,
            onBackdropFailed = viewModel::backdropFailed,
        )
    kept.SaveableStateProvider("home") {
        if (isTelevision()) TvHomeScreen(state, actions, preparingKey = preparing, launch = launch) else HomeScreen(state = state, preparingKey = preparing, actions = actions)
    }
}

@Composable
private fun VodDestination(viewModel: OndoViewModel, navController: NavHostController, series: Boolean) {
    val flow = if (series) viewModel.series else viewModel.movies
    val vod by flow.collectAsStateWithLifecycle()
    // What the page keeps of itself (its place, whether the remote was used) outlives the page loading again,
    // and its profile renamed by sync; another profile taking its place builds the pages anew ([OndoApp]).
    val kept = rememberSaveableStateHolder()
    val state = vod?.takeIf { viewModel.isActive(it.profileId) } ?: return Loading()
    val title = stringResource(if (series) R.string.series else R.string.movies)
    kept.SaveableStateProvider("vod") {
        VodScreen(
            state = state.copy(title = title),
            actions = VodActions(
                onOpen = navController::open,
                onResume = { viewModel.resume(it.key) },
                onRemoveResume = { viewModel.removeFromContinueWatching(it.key) },
                onOpenResume = { item -> viewModel.resumedTitle(item.key)?.let(navController::open) },
                onCategory = { category -> navController.navigate(Routes.Grid(series = series, categoryId = category?.id)) },
                onSeeAllMyList = { navController.navigate(Routes.Grid(series = series, myList = true)) },
                onSeeAllRow = { source -> navController.navigate(Routes.Grid(series = series, source = source.name)) },
                onSeeAllSelection = { id ->
                    navController.navigate(Routes.Grid(series = series, selection = id, selectionTab = if (series) RowOrder.SERIES else RowOrder.MOVIES))
                },
                onSearch = { navController.openSearch(viewModel) },
                onCategories = { navController.navigate(Routes.Categories(if (series) "series" else "movie")) },
            ),
        )
    }
}

@Composable
private fun LiveDestination(viewModel: OndoViewModel, navController: NavHostController) {
    val live by viewModel.live.collectAsStateWithLifecycle()
    val filter by viewModel.liveFilter.collectAsStateWithLifecycle()
    val state = live?.takeIf { viewModel.isActive(it.profileId) } ?: return Loading()
    LiveScreen(
        state = state,
        actions = LiveActions(
            onCategory = { viewModel.setLiveFilter(LiveFilter(categoryId = it)) },
            onFavorites = { viewModel.setLiveFilter(LiveFilter(favoritesOnly = true)) },
            onPlay = viewModel::playChannel,
            onToggleFavorite = { row ->
                // The first channel added (or the last one taken out) does not move the page from under the viewer:
                // the channels shown become the choice, until the next opening.
                if (filter == null) viewModel.setLiveFilter(LiveFilter(favoritesOnly = state.showingFavorites))
                viewModel.toggleFavorite(row)
            },
            onCategories = { navController.navigate(Routes.Categories("live")) },
            onSearch = { navController.openSearch(viewModel) },
            onGuide = { navController.navigate(Routes.Guide) },
        ),
    )
}

@Composable
private fun SearchDestination(viewModel: OndoViewModel, navController: NavHostController) {
    val results by viewModel.search.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val filters by viewModel.searchFilters.collectAsStateWithLifecycle()
    // Until the results are those of the words typed, Search says it is searching rather than "no results".
    val searching = query.isNotBlank() && (results.query != query || results.filters != filters || results.searching)
    val state = results.copy(query = query, filters = filters, searching = searching)
    val onPerson: (String) -> Unit = { navController.navigate(Routes.Person(it)) }
    if (isTelevision()) {
        TvSearchScreen(state, viewModel::setQuery, navController::open, viewModel::playChannel, viewModel::setSearchFilters, onPerson)
    } else {
        SearchScreen(
            state = state,
            onQuery = viewModel::setQuery,
            onFilters = viewModel::setSearchFilters,
            onOpen = navController::open,
            onPlayChannel = viewModel::playChannel,
            onPerson = onPerson,
        )
    }
}

@Composable
private fun MovieDestination(viewModel: OndoViewModel, navController: NavHostController, id: String) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(id) { viewModel.loadMovie(id) }
    // Once the page is open and idle: what the film's other versions are made of (their details), a few, one at a time.
    // Only while the page is in front: stopped when the player comes on top (or the page closes), asked again once back.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(id, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { viewModel.loadVersionSpecs(id) }
    }
    val locale = LocalConfiguration.current.locales[0]
    // Off the main thread: finding the movie, its similar titles, awards and hidden categories go through the whole
    // catalogue. A change (My List, details loaded) keeps the page on screen until the new one is ready.
    var gone by remember { mutableStateOf(false) }
    // The version picked on the page (a badge), else the film's default version (UiMappers.movieDetail).
    var picked by rememberSaveable(id) { mutableStateOf<String?>(null) }
    // The version whose chip OK was held on (TV): its title data shows.
    var infoFor by remember(id) { mutableStateOf<String?>(null) }
    val versionWords = remember(locale) { context.resources.versionWords() }
    val specWords = remember(locale) { context.resources.specWords() }
    // Again once its poster's score is known: the page says the same.
    val score = posterScore("m-$id")
    // What the film is about: TMDb's text kept on the device from the first drawing; changed once at most as the page opens.
    val plots = remember(id, locale) { viewModel.keptPlots() }
    // The screen read, or another one plugged in, while the page is open: the version it selects follows.
    val screen by UiMappers.screenSupport.collectAsStateWithLifecycle()
    val detail by produceKept<MovieDetailUiState?>("movie", null, state, id, locale, picked, score, screen) {
        withContext(Dispatchers.Default) { UiMappers.movie(state, id)?.let { UiMappers.movieDetail(state, it, locale, picked, versionWords, specWords, viewModel.keptFactsNow(state), plots) } }
            .also { gone = it == null && !state.isLoading && !state.isRestoring }
    }
    BackWhenGone(gone, navController)
    val ui = detail ?: return Loading()
    val movie = ui.item.movie
    LocalPageWatch.current?.title = ui.told.name
    val version = ui.version ?: movie
    val actions = DetailActions(
            onBack = { navController.leavePage() },
            onPlay = { viewModel.playMovie(version.id) },
            onPlayFromStart = { viewModel.playMovie(version.id, fromStart = true) },
            onVersion = { chosen ->
                picked = chosen
                viewModel.chooseVersion(chosen)
            },
            onToggleMyList = { viewModel.toggleMyList(ShowcaseItem.MovieItem(movie), version) },
            onOpen = navController::open,
            onPerson = { navController.navigate(Routes.Person(it)) },
            onBrowse = { kind, value -> navController.navigate(Routes.Browse(kind.name, value)) },
            onToggleCollection = { viewModel.toggleInCollection(it, ShowcaseItem.MovieItem(movie)) },
            onNewCollection = { viewModel.newCollection(it, ShowcaseItem.MovieItem(movie)) },
            onBackdropFailed = { viewModel.backdropFailed(ShowcaseItem.MovieItem(movie), it) },
            onTrailer = { context.openTrailer(it) },
            onSetWatched = { viewModel.setFilmWatched(movie, version, it) },
            onVersionInfo = { held -> infoFor = held },
        )
    if (isTelevision()) TvMovieDetailScreen(ui, actions) else MovieDetailScreen(ui, actions)
    // OK held on a version's chip: what the provider calls the film and its versions, worked out off the main thread.
    val info by produceState<TitleData?>(null, infoFor, state) {
        val held = infoFor
        value = if (held == null) null else withContext(Dispatchers.Default) {
            UiMappers.movie(state, held)?.let { TitleData.film(state, it, shownTitle = ui.told.name, words = versionWords) }
        }
    }
    info?.let { TitleDataDialog(it, onDismiss = { infoFor = null }) }
}

@Composable
private fun SeriesDestination(viewModel: OndoViewModel, navController: NavHostController, id: String) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val errors by viewModel.seriesErrors.collectAsStateWithLifecycle()
    // At once, as the page opens: the series of the card (most often the version shown); another version shown loads below.
    LaunchedEffect(id) { viewModel.loadSeries(id) }
    // Off the main thread: finding the series, its similar titles, awards and hidden categories go through the whole
    // catalogue.
    var gone by remember { mutableStateOf(false) }
    val locale = LocalConfiguration.current.locales[0]
    // The version picked on the page (a badge), else the series' default version (UiMappers.seriesDetail).
    var picked by rememberSaveable(id) { mutableStateOf<String?>(null) }
    val versionWords = remember(locale) { context.resources.versionWords() }
    // Again once its poster's score is known: the page says the same.
    val score = posterScore("s-$id")
    // What the series is about, as a film's page.
    val plots = remember(id, locale) { viewModel.keptPlots() }
    val screen by UiMappers.screenSupport.collectAsStateWithLifecycle()
    val detail by produceKept<SeriesDetailUiState?>("series", null, state, id, locale, picked, score, screen) {
        withContext(Dispatchers.Default) { UiMappers.series(state, id)?.let { UiMappers.seriesDetail(state, it, null, null, locale, picked, versionWords, viewModel.keptFactsNow(state), plots) } }
            .also { gone = it == null && !state.isLoading && !state.isRestoring }
    }
    BackWhenGone(gone, navController)
    val computed = detail ?: return Loading()
    // The version shown: its seasons, episodes, progress and marks (each version is a series of the provider's own).
    val shown = computed.item.series.id
    LocalPageWatch.current?.title = computed.item.series.name
    // The season chosen, for the version shown: another version starts from its own next episode.
    var season by rememberSaveable(shown) { mutableStateOf<Int?>(null) }
    LaunchedEffect(shown) { if (shown != id) viewModel.loadSeries(shown) }
    // The season chosen and a loading error show at once, without computing the page again.
    val ui = computed.copy(selectedSeason = season ?: computed.selectedSeason, error = errors[shown]?.let { loadErrorText(it) })
    // The season shown: TMDb's stills and names for the episodes its provider leaves without them.
    val shownSeason = ui.selectedSeason?.takeIf { number -> ui.seasons.any { it.number == number } } ?: ui.seasons.firstOrNull()?.number
    LaunchedEffect(shown, shownSeason) { shownSeason?.let { viewModel.wantSeason(shown, it) } }
    val actions = DetailActions(
            onBack = { navController.leavePage() },
            onPlay = { ui.next?.let { viewModel.playEpisode(shown, it) } },
            onToggleMyList = { viewModel.toggleMyList(ui.item, shown = ui.item.series) },
            onOpen = navController::open,
            onPerson = { navController.navigate(Routes.Person(it)) },
            onBrowse = { kind, value -> navController.navigate(Routes.Browse(kind.name, value)) },
            onSeason = { season = it },
            onPlayEpisode = { viewModel.playEpisode(shown, it) },
            onToggleCollection = { viewModel.toggleInCollection(it, ui.item) },
            onNewCollection = { viewModel.newCollection(it, ui.item) },
            onBackdropFailed = { viewModel.backdropFailed(ui.item, it) },
            onTrailer = { context.openTrailer(it) },
            onSetWatched = { viewModel.setSeriesWatched(shown, it) },
            onSetEpisodeWatched = { episode, watched -> viewModel.setEpisodesWatched(shown, listOf(episode), watched) },
            onSetSeasonWatched = { number, watched -> viewModel.setSeasonWatched(shown, number, watched) },
            onVersion = { chosen ->
                picked = chosen
                viewModel.chooseSeriesVersion(chosen)
            },
        )
    if (isTelevision()) TvSeriesDetailScreen(ui, actions) else SeriesDetailScreen(ui, actions)
}

/**
 * A title's page once the catalogue, loaded, no longer has the title (refreshed without it, or replaced by another
 * device's copy): back to the page before, as a deleted collection's page goes. Only while the page is the one shown.
 */
@Composable
private fun BackWhenGone(gone: Boolean, navController: NavHostController) {
    if (!gone) return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { navController.leavePage() } }
}

@Composable
private fun GuideDestination(viewModel: OndoViewModel, navController: NavHostController) {
    val guide by viewModel.guide.collectAsStateWithLifecycle()
    val state = guide?.takeIf { viewModel.isActive(it.profileId) } ?: return Loading()
    GuideScreen(
        state = state,
        actions = GuideActions(
            onBack = { navController.leavePage() },
            onCategory = { viewModel.setLiveFilter(LiveFilter(categoryId = it)) },
            onFavorites = { viewModel.setLiveFilter(LiveFilter(favoritesOnly = true)) },
            onPlay = { channel -> state.rows.firstOrNull { it.channel.id == channel.id }?.let { viewModel.playChannel(UiMappers.channelRow(it.channel, viewModel.state.value, state.now)) } },
            onReplay = viewModel::playReplay,
            onToggleReminder = viewModel::toggleReminder,
            onReminders = { navController.navigate(Routes.Reminders) },
        ),
    )
}

@Composable
private fun RemindersDestination(viewModel: OndoViewModel, navController: NavHostController) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val reminders = remember(state.library.reminders, state.activePlaylistId) { viewModel.upcomingReminders() }
    RemindersScreen(reminders, onRemove = viewModel::removeReminder, onBack = { navController.leavePage() })
}

@Composable
private fun CollectionDestination(viewModel: OndoViewModel, navController: NavHostController, id: String) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Its own or shared with every profile (moved from one to the other, it stays open).
    val exists = state.collections.any { it.id == id }
    // Deleted (here or by a restore): back to My List.
    BackWhenGone(!exists, navController)
    if (!exists) return
    // Off the main thread: it looks through the whole catalogue.
    val collection by produceKept<CollectionUiState?>("collection", null, state, id) {
        withContext(Dispatchers.Default) { UiMappers.collection(state, id, System.currentTimeMillis()) }
    }
    CollectionScreen(
        state = collection ?: return Loading(),
        actions = CollectionActions(
            onBack = { navController.leavePage() },
            onOpen = navController::open,
            onPlayChannel = viewModel::playChannel,
            onPerson = { navController.navigate(Routes.Person(it)) },
            onRename = { viewModel.renameCollection(id, it) },
            onDelete = { viewModel.deleteCollection(id) },
            onShare = { viewModel.setCollectionShared(id, it) },
        ),
    )
}

@Composable
private fun BrowseDestination(viewModel: OndoViewModel, navController: NavHostController, route: Routes.Browse) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val kind = BrowseKind.valueOf(route.kind)
    val locale = LocalConfiguration.current.locales[0]
    // Off the main thread: it looks through the whole catalogue.
    // A genre's titles beyond the pages opened: those whose genres the device kept, and TMDb's most popular.
    val found by produceKept<List<TrendingMatch>>("genre", emptyList(), route, state.content, state.settings.tmdbToken) {
        if (kind == BrowseKind.GENRE) viewModel.genreTitles(route.value) else emptyList()
    }
    // The category grids' order, chosen on either.
    val sort = state.settings.posterSort
    val kept by keptForRatingSort(viewModel, "browse", state, sort)
    val browse by produceKept("browse", BrowseUiState(kind, route.value), state, route, locale, found, sort, kept) {
        withContext(Dispatchers.Default) { UiMappers.browse(state, kind, route.value, locale, found, sort, kept) }
    }
    // Sorted by rating: TMDb's ratings the page lacks are fetched in the background while it shows.
    LaunchedEffect(route, sort, state.settings.tmdbToken, state.content, found) {
        if (sort != PosterSort.RATING || state.settings.tmdbToken == null) return@LaunchedEffect
        val facts = viewModel.keptPosterFacts()
        val page = withContext(Dispatchers.Default) { UiMappers.browse(viewModel.state.value, kind, route.value, locale, found, sort, facts) }
        viewModel.fillRatingSort(page.movies + page.series)
    }
    BrowseScreen(
        browse,
        onOpen = navController::open,
        onFestival = { navController.navigate(Routes.Browse(BrowseKind.FESTIVAL.name, it)) },
        onBack = { navController.leavePage() },
        sort = sort,
        onSort = viewModel::setPosterSort,
    )
}

/**
 * A person's page as it is found out: the pages opened that name them at once, then as each comes, whichever is first, the
 * titles the device kept ([kept]), the series whose list entry names them ([listed], the whole list read once) and TMDb's
 * answer ([online]). None waits for another, nor is looked for again when another comes.
 */
@Composable
internal fun personPage(
    state: OndoState,
    name: String,
    online: suspend (String) -> List<TrendingMatch>?,
    kept: suspend (String) -> List<TrendingMatch>,
    listed: suspend (PlaylistContent, String) -> Set<String> = { content, person ->
        withContext(Dispatchers.Default) { UiMappers.seriesListing(content, person) { ensureActive() } }
    },
): PersonUiState {
    // With the viewer's TMDb token, the person's credits on TMDb (asked once per name and token).
    val token = state.settings.tmdbToken
    val asked by produceKept<Pair<Boolean, List<TrendingMatch>?>>("tmdb", false to null, name, token, again = false) {
        true to (if (token == null) null else online(name))
    }
    // The titles kept on the device that credit the person, token or not.
    val local by produceKept<List<TrendingMatch>?>("kept", null, name, state.content) { kept(name) }
    val series by produceKept<Set<String>?>("listed", null, name, state.content) { listed(state.content, name) }
    // Off the main thread: it looks through the whole catalogue.
    // Searching from the first frame: the page shows it is looking, never "nothing found" before it has looked.
    val works by produceKept("works", PersonUiState(name, searching = true), state, name, asked, local, series) {
        val looking = local == null || series == null || (token != null && !asked.first)
        withContext(Dispatchers.Default) { UiMappers.person(state, name, asked.second, local.orEmpty(), series.orEmpty()).copy(searching = looking) }
    }
    return works
}

@Composable
private fun PersonDestination(viewModel: OndoViewModel, navController: NavHostController, name: String) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val works = personPage(state, name, online = viewModel::tmdbWorks, kept = viewModel::localWorks)
    // The photo kept on the device for the person (from a title that credits them), when the pages opened gave none.
    val photo by produceKept<String?>("photo", null, name) { viewModel.personPhoto(name) }
    // My List and the collections follow the library at once (the titles above take a moment to be looked up).
    val keptPerson = state.library.favorites.firstOrNull { it.kind == ItemKind.PERSON && it.itemId == name.trim() }
    val shown = works.copy(
        photoUrl = keptPerson?.imageUrl ?: works.photoUrl ?: photo,
        inMyList = keptPerson != null,
        collections = UiMappers.collectionChoices(state, ItemKind.PERSON, name.trim()),
    )
    // Kept before their photo was known: it goes with them to My List once found.
    LaunchedEffect(keptPerson?.imageUrl, shown.photoUrl) {
        val found = shown.photoUrl
        if (keptPerson != null && keptPerson.imageUrl == null && found != null) viewModel.keepPersonPhoto(name, found)
    }
    PersonScreen(
        shown,
        onOpen = navController::open,
        onBack = { navController.leavePage() },
        actions = PersonActions(
            onToggleMyList = { viewModel.togglePerson(name, shown.photoUrl) },
            onToggleCollection = { viewModel.togglePersonInCollection(it, name, shown.photoUrl) },
            onNewCollection = { viewModel.newCollectionWithPerson(it, name, shown.photoUrl) },
        ),
    )
}

@Composable
private fun GridDestination(viewModel: OndoViewModel, navController: NavHostController, route: Routes.Grid) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableStateOf("") }
    val source = GridSource.of(route.source)
    val selection = route.selection?.let { state.library.selection(it) }
    val title = when {
        selection != null -> selectionTitle(selection.name, selection.tags, emptyMap())
        source == GridSource.NEW -> stringResource(if (route.series) R.string.new_series else R.string.new_movies)
        source == GridSource.AWARDS -> stringResource(R.string.award_winners)
        route.myList -> stringResource(R.string.my_list)
        route.categoryId != null -> UiMappers.categoryName(state, route.series, route.categoryId).orEmpty()
        route.series -> stringResource(R.string.all_series)
        else -> stringResource(R.string.all_movies)
    }
    // A row's titles open in the row's own order, whatever the order chosen for the categories: another order chosen
    // here is this page's only.
    var rowSort by rememberSaveable { mutableStateOf(PosterSort.PLAYLIST) }
    // A selection's titles too: the day's pick, in its order.
    val rowOrder = source != null || route.selection != null
    val sort = if (rowOrder) rowSort else state.settings.posterSort
    val onSort: (PosterSort) -> Unit = if (rowOrder) ({ rowSort = it }) else viewModel::setPosterSort
    // The filter applies once typing pauses: each key no longer looks through the whole catalogue.
    val query by produceState(filter, filter) {
        if (value != filter) {
            delay(FILTER_DEBOUNCE_MS)
            value = filter
        }
    }
    val keptForSort by keptForRatingSort(viewModel, "grid", state, sort)
    // A selection's titles are found by what the device kept of them (TMDb's genres and ratings), whatever the order.
    val keptForSelection by produceKept("grid-selection", emptyMap<String, TitleMetadata>(), state.content, route.selection) {
        if (route.selection != null) viewModel.keptPosterFacts() else emptyMap()
    }
    val kept = if (route.selection != null) keptForSelection else keptForSort
    // Off the main thread: sorting a hundred thousand titles must not freeze the screen while typing.
    val items by produceKept("grid", emptyList<ShowcaseItem>(), state, route, query, sort, kept) {
        withContext(Dispatchers.Default) {
            UiMappers.grid(state, route, query, sort, kept = kept)
        }
    }
    // Sorted by rating: TMDb's ratings the grid lacks are fetched in the background while it shows.
    LaunchedEffect(route, sort, state.settings.tmdbToken, state.content) {
        if (sort != PosterSort.RATING || state.settings.tmdbToken == null) return@LaunchedEffect
        val facts = viewModel.keptPosterFacts()
        val all = withContext(Dispatchers.Default) { UiMappers.grid(viewModel.state.value, route, sort = sort, kept = facts) }
        viewModel.fillRatingSort(all)
    }
    CompositionLocalProvider(
        LocalShowsMyList provides route.myList,
        LocalPlaylistOrderLabel provides if (rowOrder) R.string.sort_default_order else R.string.sort_playlist_order,
    ) {
        PosterGridScreen(
            title = title,
            items = items,
            filter = filter,
            onFilter = { filter = it },
            onOpen = navController::open,
            onBack = { navController.leavePage() },
            sort = sort,
            onSort = onSort,
            hideWatched = state.settings.hideWatchedMovies.takeIf { !route.series && !route.myList },
            onHideWatched = viewModel::setHideWatchedMovies,
        )
    }
}

/**
 * What TMDb said and the device kept, for a page sorted by rating with the viewer's TMDb token
 * ([UiMappers.sortRatings]): read again when a fill brought more ([OndoViewModel.ratingSortVersion]), not at each
 * answer (the poster with the remote's focus would move); empty otherwise.
 */
@Composable
private fun keptForRatingSort(viewModel: OndoViewModel, page: String, state: OndoState, sort: PosterSort): State<Map<String, TitleMetadata>> {
    val version by viewModel.ratingSortVersion.collectAsStateWithLifecycle()
    val token = state.settings.tmdbToken
    return produceKept("$page-ratings", emptyMap<String, TitleMetadata>(), state.content, token, sort, version) {
        if (sort == PosterSort.RATING && token != null) viewModel.keptPosterFacts() else emptyMap()
    }
}

/**
 * On a TV, what the header above the posters shows ([TitleHeaders]): the view model's, in the app's language; nothing
 * is fetched without a network.
 */
@Composable
private fun rememberTitleHeaders(viewModel: OndoViewModel): TitleHeaders {
    val locale = LocalConfiguration.current.locales[0]
    val context = LocalContext.current.applicationContext
    return remember(viewModel, locale, context) {
        object : TitleHeaders {
            override fun header(item: ShowcaseItem) = viewModel.titleHeader(item, locale)

            override suspend fun load(item: ShowcaseItem) = viewModel.loadHeader(item, online = context.isOnline())

            override fun backdropFailed(item: ShowcaseItem, url: String) = viewModel.backdropFailed(item, url)
        }
    }
}

/** Whether the device has a network that reaches the internet. */
private fun Context.isOnline(): Boolean {
    val connectivity = getSystemService(ConnectivityManager::class.java) ?: return true
    val network = connectivity.activeNetwork ?: return false
    return connectivity.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
}

/** The app's version and its build (the version code). */
@Composable
private fun appVersion(): String {
    return "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
}

@Composable
private fun SettingsDestination(viewModel: OndoViewModel, navController: NavHostController) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val m3u = stringResource(R.string.kind_m3u)
    val xtream = stringResource(R.string.kind_xtream)
    val browse = rememberPageOpener(navController)
    val syncDevices by viewModel.syncDevices.collectAsStateWithLifecycle()
    // The tips come from Google Play, loaded when Settings opens (again after a failure).
    val tipJar = remember(context) { (context.applicationContext as? OndoApplication)?.tips }
    LaunchedEffect(tipJar) { tipJar?.start() }
    val tips by (tipJar?.state ?: remember { MutableStateFlow(TipsState(offers = emptyList())) }).collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    // Rate Ondo: on a phone Google Play's page opens in a browser at worst; on a TV only where an app opens it.
    val television = isTelevision()
    val canRate = remember(context, television) { !television || context.canOpenStoreListing() }
    val ui = UiMappers.settings(state, appVersion(), syncDevices) { isXtream -> if (isXtream) xtream else m3u }
        .copy(tips = tips, canRate = canRate, canMatchFrameRate = com.markedoe.ondo.player.FrameRateMatching.choosesMode(television), cardStorage = rememberCardStorage(state.settings.reserveStorage))
    val actions = SettingsActions(
            onBack = { navController.leavePage() },
            onAddPlaylist = { navController.navigate(Routes.AddPlaylist) },
            onActivate = viewModel::activate,
            onRefresh = viewModel::refresh,
            onDelete = viewModel::delete,
            onShowAdultCategories = viewModel::setShowAdultCategories,
            onHideWatchedMovies = viewModel::setHideWatchedMovies,
            onGroupVersions = viewModel::setGroupVersions,
            onSyncOnLocalNetwork = viewModel::setSyncOnLocalNetwork,
            onUpdateAwards = viewModel::setUpdateAwards,
            onPrepareAhead = viewModel::setPrepareAhead,
            onLiveBuffer = viewModel::setLiveBuffer,
            onAutoRefresh = viewModel::setAutoRefreshHours,
            onVodBuffer = viewModel::setVodBuffer,
            onMatchFrameRate = viewModel::setMatchFrameRate,
            onReserveStorage = viewModel::setReserveStorage,
            onAudioLanguage = viewModel::setAudioLanguage,
            onSubtitleLanguage = viewModel::setSubtitleLanguage,
            onCategories = { navController.navigate(Routes.Categories()) },
            onRowOrder = { navController.navigate(Routes.RowOrder) },
            onSelections = { navController.navigate(Routes.Selections) },
            onAppLanguage = { context.openAppLanguageSettings() },
            onHelp = { navController.navigate(Routes.Help) },
            onPrivacy = { browse(PRIVACY_URL) },
            onSupport = { browse(SUPPORT_URL) },
            onCheckTmdbToken = viewModel::checkAndSaveTmdbToken,
            onRemoveTmdbToken = viewModel::removeTmdbToken,
            onOpenTmdbApiPage = { context.browse(TMDB_API_PAGE) },
            subtitleServices = (context.applicationContext as? com.markedoe.ondo.OndoApplication)?.subtitleServices,
            liveDiagnostics = (context.applicationContext as? com.markedoe.ondo.OndoApplication)?.liveDiagnostics,
            onTip = { tip -> activity?.let { tipJar?.purchase(it, tip) } },
            onRate = { context.openStoreListing() },
        )
    if (television) {
        val canChooseLanguage = remember(context) { context.appLanguageSettings() != null }
        TvSettingsScreen(ui, actions, canChooseAppLanguage = canChooseLanguage)
    } else {
        SettingsScreen(ui, actions)
    }
}

@Composable
private fun CategoriesDestination(viewModel: OndoViewModel, navController: NavHostController, route: Routes.Categories) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var type by rememberSaveable { mutableStateOf(ContentType.fromRawValue(route.type) ?: ContentType.MOVIE) }
    var filter by rememberSaveable { mutableStateOf("") }
    val locale = LocalConfiguration.current.locales[0]
    val regions = mapOf("QC" to stringResource(R.string.region_quebec))
    // Off the main thread: each key typed in the filter counts the whole catalogue's titles by category.
    val categories by produceKept<CategoriesUiState?>("categories", null, state, type, filter, locale, regions) {
        withContext(Dispatchers.Default) { CategoryFilter.categories(state, type, filter, locale, regions) }
    }
    val ui = categories ?: return Loading()
    val actions = CategoriesActions(
        onBack = { navController.leavePage() },
        onType = { type = it },
        onFilter = { filter = it },
        onTag = { tag, hidden -> viewModel.setTagsHidden(listOf(tag), hidden) },
        onWord = viewModel::setWordHidden,
        onCategory = viewModel::setCategoryHidden,
        onAll = { hidden -> viewModel.setCategoriesHidden(ui.categories.filter { it.hiddenWith == null }.map { it.id }, hidden) },
    )
    if (isTelevision()) TvCategoriesScreen(ui, type, filter, actions) else CategoriesScreen(ui, type, filter, actions)
}

@Composable
private fun RowOrderDestination(viewModel: OndoViewModel, navController: NavHostController) {
    val rows by viewModel.rowOrder.collectAsStateWithLifecycle()
    val state = rows?.takeIf { viewModel.isActive(it.profileId) } ?: return Loading()
    val actions = RowOrderActions(
        onBack = { navController.leavePage() },
        onSave = viewModel::setRowOrder,
        onReset = viewModel::resetRowOrder,
        onCarousel = viewModel::setHomeCarouselShown,
        onNewSelection = { tab -> navController.navigate(Routes.SelectionEdit(id = null, tab = tab)) },
        onEditSelection = { id, tab -> navController.navigate(Routes.SelectionEdit(id = id, tab = tab)) },
    )
    if (isTelevision()) TvRowOrderScreen(state, actions) else RowOrderScreen(state, actions)
}

/** Settings → My selections: the open profile's selections, each opening its page; New selection makes one. */
@Composable
private fun SelectionsDestination(viewModel: OndoViewModel, navController: NavHostController) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // The names of the genres the titles give (TMDb's show in the viewer's language without them).
    val choices by produceKept("selections-names", null as SelectionChoices?, state.content, state.awards) { viewModel.selectionChoices() }
    val ui = SelectionsUiState(state.library.selections, choices?.genreNames.orEmpty())
    val actions = SelectionsActions(
        onBack = { navController.leavePage() },
        onNew = { navController.navigate(Routes.SelectionEdit(id = null, tab = RowOrder.HOME)) },
        onEdit = { id, tab -> navController.navigate(Routes.SelectionEdit(id = id, tab = tab)) },
        onDelete = viewModel::deleteSelection,
    )
    if (isTelevision()) TvSelectionsScreen(ui, actions) else SelectionsScreen(ui, actions)
}

/** A selection made of tags: a new one, or one to change or delete (Settings → My selections, or Row order). */
@Composable
private fun SelectionDestination(viewModel: OndoViewModel, navController: NavHostController, route: Routes.SelectionEdit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val choices by produceKept("selection-choices", null as SelectionChoices?, state.content, state.awards) { viewModel.selectionChoices() }
    val ready = choices ?: return Loading()
    val selection = route.id?.let { state.library.selection(it) }
    val ui = SelectionUiState(
        id = selection?.id,
        name = selection?.name.orEmpty(),
        // An earlier version's genre tags as this version's: saving keeps them so.
        tags = Genres.canonicalTags(selection?.tags.orEmpty()),
        all = selection?.matchesAll == true,
        tabs = selection?.tabs ?: listOf(route.tab),
        choices = ready,
    )
    val actions = SelectionActions(
        onBack = { navController.leavePage() },
        onSave = { name, tags, all, tabs ->
            // Once: Save pressed twice makes one selection.
            if (navController.leavePage()) viewModel.saveSelection(selection?.id, name, tags, all, tabs)
        },
        onDelete = {
            if (navController.leavePage()) selection?.let { viewModel.deleteSelection(it.id) }
        },
    )
    if (isTelevision()) TvSelectionScreen(ui, actions) else SelectionScreen(ui, actions)
}

/** Opens a web page in the browser (nothing happens on a device without one). */
/**
 * Opens one of Ondo's own pages (privacy policy, support): in the browser, or inside the app on a TV, where Google
 * wants no browser opened (TV-WB).
 */
@Composable
private fun rememberPageOpener(navController: NavHostController): (String) -> Unit {
    val context = LocalContext.current
    val television = isTelevision()
    return remember(navController, television) {
        { url -> if (television) navController.navigate(Routes.Web(url)) else context.browse(url) }
    }
}

private fun Context.browse(url: String) {
    try {
        startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
    } catch (_: ActivityNotFoundException) {
        // No browser on the device: nothing to open.
    }
}

/** The system page where Ondo's language is chosen (Android 13+), else the device's languages. */
private fun Context.openAppLanguageSettings() {
    val intent = appLanguageSettings() ?: Intent(Settings.ACTION_SETTINGS)
    try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        startActivity(Intent(Settings.ACTION_SETTINGS))
    }
}

/**
 * The system screen where Ondo's language is chosen (Android 13's per-app language, else the device's language),
 * or null where the system has none (some TVs).
 */
private fun Context.appLanguageSettings(): Intent? {
    val perApp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", packageName, null))
    } else {
        null
    }
    return listOfNotNull(perApp, Intent(Settings.ACTION_LOCALE_SETTINGS)).firstOrNull { it.resolveActivity(packageManager) != null }
}

/** The reason a playlist could not be loaded, in the viewer's language. */
@Composable
fun loadErrorText(error: LoadError): String = when {
    error.status == 401 || error.status == 403 -> stringResource(R.string.error_load_denied, error.status)
    error.kind == ErrorAttribution.PROVIDER -> stringResource(R.string.error_load_provider)
    error.kind == ErrorAttribution.NETWORK -> stringResource(R.string.error_network)
    else -> stringResource(R.string.error_load_format)
}

@Composable
private fun MyListDestination(viewModel: OndoViewModel, navController: NavHostController) {
    val myList by viewModel.myList.collectAsStateWithLifecycle()
    val state = myList?.takeIf { viewModel.isActive(it.profileId) } ?: return Loading()
    // Opens on a kind that has something, movies first.
    var kind by rememberSaveable {
        mutableStateOf(
            when {
                state.movies.isNotEmpty() -> MyListKind.MOVIES
                state.series.isNotEmpty() -> MyListKind.SERIES
                state.channels.isNotEmpty() -> MyListKind.CHANNELS
                state.people.isNotEmpty() -> MyListKind.PEOPLE
                else -> MyListKind.MOVIES
            },
        )
    }
    // The people kept without a photo get the one known on the device, as their page shows it.
    val missing = state.people.filter { it.photoUrl == null }.map { it.name }
    LaunchedEffect(missing) { if (missing.isNotEmpty()) viewModel.fillPersonPhotos(missing) }
    MyListScreen(
        state = state,
        kind = kind,
        actions = MyListActions(
            onKind = { kind = it },
            onOpen = navController::open,
            onPlayChannel = viewModel::playChannel,
            onSearch = { navController.openSearch(viewModel) },
            onOpenCollection = { navController.navigate(Routes.Collection(it)) },
            onPerson = { navController.navigate(Routes.Person(it)) },
            onNewCollection = { viewModel.newCollection(it) },
        ),
    )
}

/** In a Kids profile, [content] first asks a parent's PIN (docs/PROFILES.md, "Kids profiles"). */
@Composable
private fun ParentGated(viewModel: OndoViewModel, navController: NavHostController, content: @Composable () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    ParentGate(state.needsParentForSettings, viewModel::unlockKidsSettings, onBack = { navController.leavePage() }, content = content)
}

@Composable
private fun ProfilesDestination(viewModel: OndoViewModel, navController: NavHostController) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    ProfilesScreen(
        profiles = state.profiles,
        active = state.activeProfile,
        launchProfileId = state.settings.launchProfileId,
        whoIsWatching = false,
        actions = ProfilesActions(
            onSwitch = { profile, _ ->
                viewModel.switchProfile(profile.id)
                // The new profile's Home, its Continue Watching and My List.
                navController.navigate(Routes.Home) { popUpTo(Routes.Home) { inclusive = true } }
            },
            onCheckPin = viewModel::checkPin,
            onAdd = { navController.navigate(Routes.ProfileEdit()) },
            onEdit = { navController.navigate(Routes.ProfileEdit(it.id)) },
            onAlwaysOpen = { on -> viewModel.setLaunchProfile(if (on) state.activeProfile.id else null) },
            onBack = { navController.leavePage() },
        ),
    )
}

@Composable
private fun ProfileEditDestination(viewModel: OndoViewModel, navController: NavHostController, id: String?) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val profile = id?.let { profileId -> state.profiles.firstOrNull { it.id == profileId } }
    ProfileEditScreen(
        profile = profile,
        canDelete = profile != null && !profile.isMain && state.profiles.size > 1,
        onSave = { name, colorIndex, symbol, isKids, pin, removePin ->
            // Once: Save pressed twice adds one profile.
            if (navController.leavePage()) {
                if (profile == null) viewModel.addProfile(name, colorIndex, symbol, isKids, pin) else viewModel.updateProfile(profile.id, name, colorIndex, symbol, isKids, pin, removePin)
            }
        },
        onDelete = {
            if (navController.leavePage()) profile?.let { viewModel.deleteProfile(it.id) }
        },
        onBack = { navController.leavePage() },
    )
}
