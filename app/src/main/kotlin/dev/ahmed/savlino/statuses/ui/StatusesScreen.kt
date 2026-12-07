package dev.ahmed.savlino.statuses.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import dev.ahmed.savlino.ui.theme.LocalReducedMotion
import dev.ahmed.savlino.ui.theme.Motion
import dev.ahmed.savlino.ui.theme.easeOut
import dev.ahmed.savlino.ui.theme.motionSpec
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import dev.ahmed.savlino.viewer.LocalViewerGo
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.ScrollState
import androidx.compose.ui.unit.offset
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.ahmed.savlino.ui.nav.Joined
import dev.ahmed.savlino.ui.nav.LocalTabActive
import dev.ahmed.savlino.ui.nav.ScrollOnTabReselect
import dev.ahmed.savlino.ui.nav.SharedAxisContent
import dev.ahmed.savlino.ui.nav.heldWhileLeaving
import dev.ahmed.savlino.ui.nav.rememberSharedAxis
import dev.ahmed.savlino.ui.nav.rememberTabResource
import dev.ahmed.savlino.ui.ThumbnailCache
import dev.ahmed.savlino.ui.rememberCachedThumbnail
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import dev.ahmed.savlino.LocalDockHidden
import dev.ahmed.savlino.LocalDockPadding
import kotlinx.coroutines.launch
import dev.ahmed.savlino.R
import dev.ahmed.savlino.downloads.ScreenHeader
import dev.ahmed.savlino.locale.NezzelFormat
import dev.ahmed.savlino.statuses.StatusAccess
import dev.ahmed.savlino.statuses.StatusApp
import dev.ahmed.savlino.statuses.StatusItem
import dev.ahmed.savlino.statuses.StatusLibrary
import dev.ahmed.savlino.statuses.StatusSource
import dev.ahmed.savlino.ui.theme.Space
import dev.ahmed.savlino.ui.theme.bleedGutter
import dev.ahmed.savlino.viewer.LocalMediaPictures
import dev.ahmed.savlino.viewer.MediaPictures
import dev.ahmed.savlino.viewer.MediaViewer
import dev.ahmed.savlino.viewer.ViewerIntents
import dev.ahmed.savlino.viewer.ViewerItem
import dev.ahmed.savlino.viewer.rememberViewerStart

/**
 * The Statuses tab: explainer and one folder grant, then a grid of statuses the person already opened in WhatsApp.
 * Reloads on every resume (statuses expire after about a day); saving is always an explicit tap.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatusesScreen(library: StatusLibrary?, language: String, state: StatusesState = rememberStatusesState(library)) {
    val context = LocalContext.current
    val media = LocalStatusMedia.current ?: remember(context) { SystemStatusMedia(context) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { state.picked(it.data?.data) }
    val openPicker: () -> Unit = {
        library?.let {
            try { picker.launch(it.grantIntent()) }
            catch (_: ActivityNotFoundException) {
                scope.launch {
                    snackbar.currentSnackbarData?.dismiss()
                    snackbar.showSnackbar(context.getString(R.string.statuses_no_folder_app))
                }
            }
        }
    }
    val collectionsStore = remember(context) { dev.ahmed.savlino.statuses.StatusCollections.create(context) }
    val collections = rememberCollectionsModel(collectionsStore)
    // Collections take the tab's place; Back (or the screen's own back arrow) returns to the statuses.
    var collectionsOpen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    val openCollections = { collections.refresh(); collectionsOpen = true }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val active = LocalTabActive.current
    LaunchedEffect(state, lifecycle, active) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // Every resume rescans; a quick return to the tab keeps what it shows unless the scan is a minute old.
            var resumed = true
            snapshotFlow { active.value }.collectLatest { if (it && (resumed || state.stale())) { resumed = false; state.refresh() } }
        }
    }
    // Shown/hidden edges, not disposal: a visited tab stays composed while hidden. A rotation is no edge (the state remembers).
    // A visit also ends when Nezzel leaves the screen (the owner reads statuses in WhatsApp and comes back), but not on a rotation.
    // Lifecycle state is not snapshot state: ON_START/ON_STOP come from an observer, run synchronously so the visit's
    // seen mark is committed during ON_STOP, before Android may kill the backgrounded process.
    val updateVisit = remember(state, active, lifecycle, context) {
        var activity: android.content.Context = context
        while (activity is android.content.ContextWrapper && activity !is android.app.Activity) activity = activity.baseContext
        val host = activity as? android.app.Activity
        val update: () -> Unit = { val shown = active.value && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
          if (shown || host?.isChangingConfigurations != true) state.setActive(shown) }
        update
    }
    DisposableEffect(state, active, lifecycle) {
        fun update() = updateVisit()
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START || event == Lifecycle.Event.ON_STOP) update()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(updateVisit) { snapshotFlow { active.value }.collect { updateVisit() } }
    LaunchedEffect(state) {
        state.events.collect { event ->
            snackbar.currentSnackbarData?.dismiss()
            when (event) {
                is StatusEvent.Saved -> {
                    val result = snackbar.showSnackbar(context.getString(R.string.statuses_saved), context.getString(R.string.open_file),
                        duration = SnackbarDuration.Long)
                    if (result == SnackbarResult.ActionPerformed) try {
                        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(event.uri, if (event.isVideo) "video/*" else "image/*")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    } catch (_: ActivityNotFoundException) { snackbar.showSnackbar(context.getString(R.string.saved_action_failed)) }
                    catch (_: SecurityException) { snackbar.showSnackbar(context.getString(R.string.saved_action_failed)) }
                }
                is StatusEvent.Batch -> snackbar.showSnackbar(listOfNotNull(
                    context.resources.getQuantityString(R.plurals.statuses_saved_n, event.saved, NezzelFormat.count(event.saved, language)),
                    event.notSaved.takeIf { it > 0 }?.let { context.resources.getQuantityString(R.plurals.statuses_not_saved_n, it,
                        NezzelFormat.count(it, language)) },
                    context.getString(R.string.download_space_error).takeIf { event.noSpace },
                ).joinToString(context.getString(R.string.separator)))
                is StatusEvent.Gone -> snackbar.showSnackbar(context.resources.getQuantityString(R.plurals.statuses_gone, event.count,
                    NezzelFormat.count(event.count, language)))
                StatusEvent.NoSpace -> snackbar.showSnackbar(context.getString(R.string.download_space_error))
                is StatusEvent.Failed -> if (snackbar.showSnackbar(context.getString(R.string.statuses_save_failed),
                        context.getString(R.string.try_again)) == SnackbarResult.ActionPerformed) state.save(event.items)
                StatusEvent.ReopenPicker -> openPicker()
                is StatusEvent.Collected -> snackbar.showSnackbar(context.resources.getQuantityString(R.plurals.collections_added, event.added,
                    NezzelFormat.count(event.added, language), NezzelFormat.firstStrong(event.name)))
                StatusEvent.CollectFailed -> snackbar.showSnackbar(context.getString(R.string.collections_add_failed))
            }
        }
    }
    BackHandler(state.selecting) { state.exitSelect() }
    // Select mode puts Save N where the floating tabs are: they step aside while this tab is shown and selecting.
    // Read in the effect only, so a tab switch recomposes nothing here.
    val dockHidden = LocalDockHidden.current
    LaunchedEffect(state, active, dockHidden) {
        if (dockHidden == null) return@LaunchedEffect
        try { snapshotFlow { state.selecting && active.value }.collect { dockHidden.value = it } }
        finally { dockHidden.value = false }
    }
    if (COLLECTIONS_ENABLED && collectionsOpen) {
        BackHandler { collectionsOpen = false }
        CollectionsScreen(collections, language) { collectionsOpen = false }
        return
    }
    if (COLLECTIONS_ENABLED && adding && state.selecting) AddToCollectionSheet(collections, onPick = { id ->
        adding = false
        state.addToCollection(id, state.selectedItems, collectionsStore) { collections.refresh() }
    }, onDismiss = { adding = false })
    // One account's grid sits a level below the account cards: the bar and the page move together.
    val opened = state.selectedAccount
    val pages = rememberSharedAxis(opened, backTo = null, back = if (!state.selecting && opened != null) state::closeAccount else null,
        "statuses_page")
    val accountsScroll = rememberLazyListState()
    val reduced = LocalReducedMotion.current
    // The title bar leaves on scroll down and comes back on any scroll up; select mode keeps it in place.
    val barState = rememberTopAppBarState()
    val bar = TopAppBarDefaults.enterAlwaysScrollBehavior(barState, canScroll = { !state.selecting },
        snapAnimationSpec = if (reduced) snap<Float>() else spring<Float>(stiffness = Spring.StiffnessMediumLow))
    val dock = LocalDockPadding.current
    // Lists run on under the floating tabs (padded to end above them); Save N takes that place in select mode.
    val underTabs = !state.selecting && (state.access as? StatusAccess.Ready)?.items?.isNotEmpty() == true
    LaunchedEffect(opened, state.selecting) { barState.heightOffset = 0f }
    // Nothing left to scroll (no grid, or choices that leave nothing) must not strand the bar folded away. Read in the
    // effect, not the body: a tab switch recomposes nothing here.
    LaunchedEffect(state, barState) {
        snapshotFlow { (state.access as? StatusAccess.Ready)?.items.isNullOrEmpty() || state.filteredEmpty }
            .collect { if (it) barState.heightOffset = 0f }
    }
    Scaffold(
        modifier = if (underTabs) Modifier.underDock(dock) else Modifier,
        topBar = {
            val ready = state.access as? StatusAccess.Ready
            val barColor by animateColorAsState(if (state.selecting) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
                motionSpec(reduced, tween(150)), label = "statuses_bar_color")
            // The status bar strip stays; only the bar under it folds away.
            Column(Modifier.background(barColor)) {
                Spacer(Modifier.windowInsetsTopHeight(TopAppBarDefaults.windowInsets))
                Box(Modifier.consumeWindowInsets(TopAppBarDefaults.windowInsets.only(WindowInsetsSides.Top)).collapsing(barState).clipToBounds()) {
                    pages.SharedAxisContent(AccountDepth, joined = Joined.Bottom) { page ->
                        Crossfade(state.selecting, animationSpec = motionSpec(reduced, tween(150)), label = "statuses_bar") { selecting ->
                            if (selecting) SelectionBar(state, language, if (COLLECTIONS_ENABLED) { { collections.refresh(); adding = true } } else null)
                            else if (ready != null && page != null) AccountBar(state, ready, page, media, language, openCollections)
                            // Decided by the page: the account cards' bar never shows the grid's Select, even while a back swipe peeks at it.
                            else ScreenHeader(stringResource(R.string.statuses_tab)) {
                                if (COLLECTIONS_ENABLED && ready != null) CollectionsAction(openCollections)
                                if (ready != null && ready.sources.size <= 1) { SortAction(state); SelectAction(state) }
                            }
                        }
                    }
                }
            }
        },
        bottomBar = {
            AnimatedVisibility(state.selecting,
                enter = if (reduced) EnterTransition.None else slideInVertically(tween(Motion.STATE, easing = Motion.EaseOut)) { it / 2 } +
                    fadeIn(tween(Motion.STATE, easing = Motion.EaseOut)),
                exit = if (reduced) ExitTransition.None else slideOutVertically(tween(Motion.STATE, easing = Motion.EaseOut)) { it / 2 } +
                    fadeOut(tween(Motion.FADE_OUT))) { SaveBar(state, language) }
        },
        snackbarHost = { SnackbarHost(snackbar, if (underTabs) Modifier.padding(bottom = dock.calculateBottomPadding()) else Modifier) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).nestedScroll(bar.nestedScrollConnection), contentAlignment = Alignment.TopCenter) {
            when (val access = state.access) {
                null -> if (!state.available) Explainer(emptyList(), media, onGrant = null) else LoadingGrid()
                StatusAccess.NotInstalled -> Message(stringResource(R.string.statuses_not_installed))
                is StatusAccess.NeedsGrant -> Explainer(access.apps, media, onGrant = openPicker,
                    error = if (state.wrongFolder) stringResource(R.string.statuses_wrong_folder) else null)
                is StatusAccess.AccessLost -> Explainer(access.apps, media, onGrant = openPicker,
                    error = stringResource(if (state.wrongFolder) R.string.statuses_wrong_folder else R.string.statuses_access_lost))
                is StatusAccess.Ready -> PullToRefreshBox(state.pulling, state::pull, Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    val bottom = if (underTabs) dock else null
                    if (access.items.isEmpty()) EmptyStatuses(access.apps)
                    else pages.SharedAxisContent(AccountDepth, Modifier.fillMaxSize(), Joined.Top) { page ->
                        // Decided by the page, not live state, so a leaving page never turns into the next one.
                        if (page == null && access.sources.size > 1) AccountList(state, access, media, language, accountsScroll, bottom) { barState.heightOffset = 0f }
                        else StatusGrid(state, media, language, heldWhileLeaving(state.visible), bottom) { barState.heightOffset = 0f }
                    }
                }
            }
        }
    }
    state.preview?.let { opened -> StatusViewer(state, opened, media, language, snackbar) }
}

/**
 * Collections (the bar's folder, Add to collection in select mode, the collections page) are off for 0.6.0: owner
 * decision, too basic and the need is unclear. The store and its screens stay for a later release.
 */
private const val COLLECTIONS_ENABLED = false

private val AccountDepth: (StatusSource?) -> Int = { if (it == null) 0 else 1 }

/** Folds the bar by [state]'s offset in the layout pass only: scrolling moves it without recomposing it. */
@OptIn(ExperimentalMaterial3Api::class)
private fun Modifier.collapsing(state: TopAppBarState) = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minHeight = 0))
    val limit = -placeable.height.toFloat()
    if (state.heightOffsetLimit != limit) state.heightOffsetLimit = limit
    val height = (placeable.height + state.heightOffset).roundToInt().coerceIn(0, placeable.height)
    layout(placeable.width, height) { placeable.place(0, height - placeable.height) }
}

/** Measures one dock taller than the room it was given and reports the room: the content draws on under the floating tabs. */
private fun Modifier.underDock(dock: PaddingValues) = layout { measurable, constraints ->
    val extra = dock.calculateBottomPadding().roundToPx()
    if (extra <= 0 || !constraints.hasBoundedHeight) {
        val placeable = measurable.measure(constraints)
        return@layout layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }
    val placeable = measurable.measure(constraints.copy(minHeight = constraints.minHeight + extra, maxHeight = constraints.maxHeight + extra))
    layout(placeable.width, (placeable.height - extra).coerceAtLeast(constraints.minHeight)) { placeable.place(0, 0) }
}

/** The grid gutters, and room at the bottom for the floating tabs read at layout time (they grow with the music bar). */
private class GridPadding(private val dock: PaddingValues?) : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: androidx.compose.ui.unit.LayoutDirection) = Space.gutter
    override fun calculateRightPadding(layoutDirection: androidx.compose.ui.unit.LayoutDirection) = Space.gutter
    override fun calculateTopPadding() = 0.dp
    override fun calculateBottomPadding() = Space.l + (dock?.calculateBottomPadding() ?: 0.dp)
}

/** Dashed-ring mark of the tab, larger: the same generic glyph, never a messaging app's logo. */
@Composable
private fun RingMark() {
    Surface(Modifier.size(80.dp), shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
        Box(contentAlignment = Alignment.Center) { Icon(painterResource(R.drawable.ic_status_ring), null, Modifier.size(44.dp)) }
    }
}

@Composable
private fun CenteredColumn(content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    ScrollOnTabReselect { scroll.scrollTo(0) }
    Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().fillMaxHeight().verticalScroll(scroll)
        .padding(horizontal = Space.gutter, vertical = Space.l), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.l), content = content)
}

@Composable
private fun Message(text: String, action: (@Composable () -> Unit)? = null) = CenteredColumn {
    Spacer(Modifier.height(Space.xl))
    RingMark()
    Text(text, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    action?.invoke()
}

@Composable
private fun EmptyStatuses(apps: List<StatusApp>) {
    val context = LocalContext.current
    Message(stringResource(R.string.statuses_empty)) {
        apps.firstOrNull()?.let { app ->
            OutlinedButton(onClick = {
                context.packageManager.getLaunchIntentForPackage(app.packageName)?.let {
                    try { context.startActivity(it) } catch (_: ActivityNotFoundException) { }
                }
            }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.statuses_open_whatsapp)) }
        }
    }
}

/** First visit and lost access: what the tab does, the apps it found, one button and the one system tap that matters. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Explainer(apps: List<StatusApp>, media: StatusMedia, onGrant: (() -> Unit)?, error: String? = null) = CenteredColumn {
    Spacer(Modifier.height(Space.l))
    RingMark()
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Text(stringResource(R.string.statuses_intro_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center)
        Text(stringResource(R.string.statuses_intro_body), style = MaterialTheme.typography.bodyLarge.copy(lineBreak = LineBreak.Heading), textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (apps.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.l, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(Space.s)) { apps.forEach { AppRow(it, media) } }
    if (error != null) Text(error, Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    if (onGrant != null) Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Button(onClick = onGrant, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.statuses_grant)) }
        Text(stringResource(R.string.statuses_grant_hint), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun AppRow(app: StatusApp, media: StatusMedia) {
    Row(Modifier.heightIn(min = 48.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        AppIcon(app.packageName, media, 28.dp)
        // The label is PackageManager's, in whatever script the app uses.
        Text(app.label, style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content))
    }
}

@Composable
private fun StatusGrid(state: StatusesState, media: StatusMedia, language: String, items: List<StatusItem>, dock: PaddingValues?,
                       onTop: () -> Unit) {
    val scroll = rememberLazyGridState()
    ScrollOnTabReselect { onTop(); scroll.scrollToItem(0) }
    // Columns follow the width only: three on a 360dp phone at any text size (the marks on a tile are icons or one short word).
    val columns = TILE_MIN
    // Sections are cut on the clock of this list; a new scan (every resume) moves "today" along.
    // Time sections only make sense in time order; by length or size the grid is flat.
    val byTime = state.sort == StatusSort.NEWEST
    val sections = remember(items, byTime) { if (byTime) statusSections(items, System.currentTimeMillis()) else emptyList() }
    val entries = remember(items, sections, byTime, state.seenMark) { if (byTime) gridEntries(sections, state.seenMark) else flatEntries(items) }
    // Headers and the pill count statuses: a stack of 3 copies counts 3, like the chips.
    val stacks = state.stacks
    val sectionCounts = remember(sections, stacks) { sections.associate { section -> section.key to section.items.sumOf { stacks[it.uri]?.size ?: 1 } } }
    // A new order starts from its top.
    LaunchedEffect(state, scroll) { snapshotFlow { state.sort }.drop(1).collect { onTop(); scroll.scrollToItem(0) } }
    val chips = state.showFilters || state.showHideDone || state.showVideoFilters || state.showNew
    val checking = state.checkingFacts
    val note = state.showCountNote
    val lead = listOf(chips, checking, note).count { it }
    val reduced = LocalReducedMotion.current
    val haptics = LocalHapticFeedback.current
    // The viewer closed on a status out of view: bring its tile in (glide when near, jump when far).
    val currentEntries by rememberUpdatedState(entries)
    val currentLead by rememberUpdatedState(lead)
    LaunchedEffect(state, scroll) {
        snapshotFlow { state.reveal }.collect { uri ->
            if (uri == null) return@collect
            state.reveal = null
            val at = currentEntries.indexOfFirst { it is GridEntry.Status && (it.item.uri == uri || state.stacks[it.item.uri]?.contains(uri) == true) }
            if (at < 0) return@collect
            val target = at + currentLead
            val info = scroll.layoutInfo
            val shown = info.visibleItemsInfo.firstOrNull { it.index == target }
            val whole = shown != null && shown.offset.y >= info.viewportStartOffset && shown.offset.y + shown.size.height <= info.viewportEndOffset
            if (whole) return@collect
            val near = kotlin.math.abs(target - scroll.firstVisibleItemIndex) <= info.visibleItemsInfo.size * 2
            if (near && !reduced) scroll.animateScrollToItem(target) else scroll.scrollToItem(target)
        }
    }
    val padding = remember(dock) { GridPadding(dock) }
    BoxWithConstraints(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
        // The cell width as GridCells.Adaptive cuts it, in steps of 32 px so a resize by a pixel never decodes again.
        val density = LocalDensity.current
        val thumbPx = remember(maxWidth, columns, density) {
            with(density) {
                val room = (maxWidth - Space.gutter * 2).toPx(); val gap = Space.xs.toPx()
                val count = ((room + gap) / (columns.toPx() + gap)).toInt().coerceAtLeast(1)
                val cell = (room - gap * (count - 1)) / count
                ((cell / THUMB_STEP).toInt() + 1) * THUMB_STEP
            }
        }
        LazyVerticalGrid(GridCells.Adaptive(columns), Modifier.fillMaxSize(), state = scroll, contentPadding = padding,
            horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            if (chips) item(key = "chips", span = { GridItemSpan(maxLineSpan) }) {
                FilterRows(state, language)
            }
            if (checking) item(key = "checking", span = { GridItemSpan(maxLineSpan) }, contentType = "checking") {
                CheckingLine(Modifier.animateItem())
            }
            if (note) item(key = "count-note", span = { GridItemSpan(maxLineSpan) }, contentType = "note") {
                CountNote(state::dismissCountNote, Modifier.animateItem())
            }
            items(entries, key = { it.key }, span = { if (it is GridEntry.Status) GridItemSpan(1) else GridItemSpan(maxLineSpan) },
                contentType = { when (it) { is GridEntry.Header -> "header"; GridEntry.SeenBefore -> "seen"; is GridEntry.Status -> "status" } }) { entry ->
                when (entry) {
                    is GridEntry.Header -> SectionHeader(entry.section, sectionCounts[entry.section.key] ?: entry.section.items.size, state, language,
                        Modifier.animateItem())
                    GridEntry.SeenBefore -> SeenBeforeLine(Modifier.animateItem())
                    is GridEntry.Status -> Box(Modifier.animateItem()) {
                        val item = entry.item
                        StatusTile(item, media, language, thumbPx, state.weight(item.uri), item.done, state.selecting, item.uri in state.selection,
                            item.uri in state.pending,
                            onClick = { if (state.selecting) state.toggle(item) else state.openPreview(item) },
                            onLongClick = {
                                // The tile that starts select mode answers under the finger.
                                if (!state.selecting) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                state.toggle(item)
                            },
                            onSave = { state.save(listOf(item)) })
                    }
                }
            }
            if (state.filteredEmpty) item(key = "filtered-empty", span = { GridItemSpan(maxLineSpan) }, contentType = "filtered-empty") {
                FilteredEmpty(state::showAll, Modifier.animateItem())
            }
        }
        if (byTime) TimePill(scroll, entries, lead, sectionCounts, language)
        FastScroller(scroll, entries, lead, language, dock?.calculateBottomPadding() ?: 0.dp)
    }
}

/** The narrowest tile: three across a 360dp phone. */
private val TILE_MIN = 104.dp

/** Decode size steps for the tiles' pictures. */
private const val THUMB_STEP = 32

/** The choices leave nothing to show: say so plainly, and one button puts every choice back. */
@Composable
private fun FilteredEmpty(onShowAll: () -> Unit, modifier: Modifier) {
    Column(modifier.fillMaxWidth().padding(vertical = Space.xl), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.m)) {
        Text(stringResource(R.string.statuses_filter_empty), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        OutlinedButton(onClick = onShowAll, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.statuses_show_all)) }
    }
}

/**
 * Once a section's header has scrolled away, a small pill over the grid's top-start corner keeps its time and count.
 * Read from the first visible row only, so scrolling inside a section changes nothing. Decorative: TalkBack has the headers.
 */
@Composable
private fun BoxScope.TimePill(grid: LazyGridState, entries: List<GridEntry>, lead: Int, counts: Map<String, Int>, language: String) {
    val currentEntries by rememberUpdatedState(entries)
    val currentLead by rememberUpdatedState(lead)
    val section by remember(grid) { derivedStateOf {
        val index = grid.firstVisibleItemIndex - currentLead
        when (val entry = currentEntries.getOrNull(index)) {
            is GridEntry.Status -> entry.section
            GridEntry.SeenBefore -> (currentEntries.getOrNull(index + 1) as? GridEntry.Status)?.section
            else -> null
        }
    } }
    // Holds the last section while the pill fades out.
    var last by remember { mutableStateOf<StatusSection?>(null) }
    SideEffect { section?.let { last = it } }
    val reduced = LocalReducedMotion.current
    AnimatedVisibility(section != null, Modifier.align(Alignment.TopStart).padding(start = Space.gutter, top = Space.s)
        .testTag("status-time-pill").clearAndSetSemantics { },
        enter = if (reduced) EnterTransition.None else fadeIn(tween(150)),
        exit = if (reduced) ExitTransition.None else fadeOut(tween(150))) {
        val shown = section ?: last ?: return@AnimatedVisibility
        val count = NezzelFormat.isolate(NezzelFormat.count(counts[shown.key] ?: shown.items.size, language))
        val shape = CircleShape
        Text(sectionLabel(shown.time, language) + stringResource(R.string.separator) + count,
            Modifier.shadow(2.dp, shape).background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = .94f), shape)
                .padding(horizontal = Space.m, vertical = 6.dp),
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * All · Photos · Videos and the Hide done toggle on one line; under Videos a second line refines by length or sound.
 * Each line scrolls under the grid gutter instead of wrapping (Arabic, large text), like Downloads.
 */
@Composable
private fun FilterRows(state: StatusesState, language: String) {
    val reduced = LocalReducedMotion.current
    Column(Modifier.padding(bottom = Space.xs)) {
        val counts = state.counts
        if (state.showFilters || state.showHideDone || state.showNew) Row(Modifier.bleedGutter().scrollingRow(rememberScrollState()).padding(horizontal = Space.gutter),
            horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
            // New first: what changed since the last visit is the reason to open the tab, so it never scrolls out of reach.
            if (state.showNew) Chip(state.newOnly, stringResource(R.string.statuses_new), check = true, count = NezzelFormat.count(counts.new, language),
                dot = true) { state.newOnly = !state.newOnly }
            if (state.showNew && state.showFilters) VerticalDivider(Modifier.height(24.dp))
            if (state.showFilters) StatusFilter.entries.forEach { filter ->
                Chip(state.filter == filter, stringResource(when (filter) {
                    StatusFilter.ALL -> R.string.statuses_filter_all
                    StatusFilter.PHOTOS -> R.string.statuses_filter_photos
                    StatusFilter.VIDEOS -> R.string.statuses_filter_videos
                }), count = NezzelFormat.count(when (filter) {
                    StatusFilter.ALL -> counts.all
                    StatusFilter.PHOTOS -> counts.photos
                    StatusFilter.VIDEOS -> counts.videos
                }, language)) { state.filter = filter }
            }
            // Toggles, not more filters: set apart, and ticked while on.
            if (state.showFilters && state.showHideDone) VerticalDivider(Modifier.height(24.dp))
            if (state.showHideDone) Chip(state.hideDone, stringResource(R.string.statuses_hide_done), check = true) { state.hideDone = !state.hideDone }
        }
        AnimatedVisibility(state.showVideoFilters,
            enter = if (reduced) EnterTransition.None else expandVertically(tween(Motion.STATE, easing = Motion.EaseOut)) + fadeIn(tween(Motion.STATE)),
            exit = if (reduced) ExitTransition.None else shrinkVertically(tween(Motion.STATE, easing = Motion.EaseOut)) + fadeOut(tween(Motion.FADE_OUT))) {
            val seconds = NezzelFormat.count((SHORT_VIDEO_MS / 1000).toInt(), language)
            Row(Modifier.bleedGutter().scrollingRow(rememberScrollState()).padding(horizontal = Space.gutter),
                horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
                listOf(VideoFilter.SHORT to stringResource(R.string.statuses_filter_short, seconds),
                    VideoFilter.LONG to stringResource(R.string.statuses_filter_long, seconds),
                    VideoFilter.SOUND to stringResource(R.string.statuses_filter_sound)).forEach { (filter, label) ->
                    // One refinement at a time; the chosen one again goes back to every video.
                    Chip(state.videoFilter == filter, label, check = true) {
                        state.videoFilter = if (state.videoFilter == filter) VideoFilter.ANY else filter
                    }
                }
            }
        }
    }
}

/**
 * Scrolls a chip row and fades whichever edge has more chips past it (start and end follow the layout direction), so a
 * chip cut at the screen edge reads as "more this way". Read in the draw pass only: scrolling recomposes nothing.
 */
private fun Modifier.scrollingRow(scroll: ScrollState) = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val fade = ChipFade.toPx().coerceAtMost(size.width / 4)
        val rtl = layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl
        // Visual left and right: scrolling forward reveals the end, which is the left in RTL.
        val moreAfter = scroll.value < scroll.maxValue
        val moreBefore = scroll.value > 0
        val left = if (rtl) moreAfter else moreBefore
        val right = if (rtl) moreBefore else moreAfter
        if (left) drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), startX = 0f, endX = fade),
            size = androidx.compose.ui.geometry.Size(fade, size.height), blendMode = BlendMode.DstIn)
        if (right) drawRect(Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), startX = size.width - fade, endX = size.width),
            topLeft = androidx.compose.ui.geometry.Offset(size.width - fade, 0f), size = androidx.compose.ui.geometry.Size(fade, size.height),
            blendMode = BlendMode.DstIn)
    }
    .horizontalScroll(scroll)

private val ChipFade = 32.dp

/** While lengths and sound are still being read, a length/sound view says it may grow. Quiet, no count. */
@Composable
private fun CheckingLine(modifier: Modifier) {
    Row(modifier.fillMaxWidth().heightIn(min = 40.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        Text(stringResource(R.string.statuses_checking_videos), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The first scan: the grid's shape in plain tiles, so the tab never opens blank. No shimmer; it waits quietly. */
@Composable
private fun LoadingGrid() {
    val columns = TILE_MIN
    val description = stringResource(R.string.viewer_loading)
    // A step above the plain container so the shape reads in dark theme too.
    val tile = MaterialTheme.colorScheme.surfaceContainerHigh
    LazyVerticalGrid(GridCells.Adaptive(columns), Modifier.widthIn(max = 720.dp).fillMaxSize()
        .clearAndSetSemantics { contentDescription = description }, userScrollEnabled = false,
        contentPadding = PaddingValues(start = Space.gutter, end = Space.gutter, bottom = Space.l),
        horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Box(Modifier.padding(top = Space.s).heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                Box(Modifier.size(96.dp, 14.dp).clip(MaterialTheme.shapes.extraSmall).background(tile))
            }
        }
        items(12) { Box(Modifier.aspectRatio(3f / 4f).clip(MaterialTheme.shapes.small).background(tile)) }
    }
}

/** Once: Nezzel only sees what WhatsApp kept on the phone. Calm, inline, gone after Got it. */
@Composable
private fun CountNote(onDismiss: () -> Unit, modifier: Modifier) {
    Surface(modifier.fillMaxWidth().padding(bottom = Space.xs), shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(start = Space.l, end = Space.s, top = Space.m, bottom = Space.xs)) {
            Text(stringResource(R.string.statuses_count_note), Modifier.padding(end = Space.s),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)) {
                Text(stringResource(R.string.whats_new_ok))
            }
        }
    }
}

/** "6 – 9 PM" (today: the time alone), "Yesterday", "Dec 3": time only, never who posted. */
@Composable
private fun sectionLabel(time: SectionTime, language: String): String = when (time) {
    is SectionTime.TodayHours -> {
        val zone = java.time.ZoneId.systemDefault()
        val day = java.time.LocalDate.now(zone)
        val start = day.atTime(time.from, 0).atZone(zone).toInstant().toEpochMilli()
        // A block that runs to midnight ends at 23:59, so the range never names tomorrow; its minutes then show.
        (if (time.until >= 24) NezzelFormat.timeRange(start, day.atTime(23, 59).atZone(zone).toInstant().toEpochMilli(), language)
        else NezzelFormat.hourRange(start, day.atTime(time.until, 0).atZone(zone).toInstant().toEpochMilli(), language))
            // No-break spaces: "8 – 9 PM" wraps as one piece, never leaving "PM" alone on a line.
            .replace(' ', '\u00A0').replace('\u2009', '\u202F')
    }
    is SectionTime.Day -> if (time.yesterday) stringResource(R.string.saved_yesterday)
        else NezzelFormat.shortDate(time.date.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(), language)
    SectionTime.Unknown -> stringResource(R.string.statuses_time_unknown)
}

/** A section's time and count. Select all lives in the bar only: one place for it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SectionHeader(section: StatusSection, statuses: Int, state: StatusesState, language: String, modifier: Modifier) {
    val label = sectionLabel(section.time, language)
    val count = pluralStringResource(R.plurals.statuses_count, statuses, NezzelFormat.count(statuses, language))
    Row(modifier.fillMaxWidth().heightIn(min = HEADER_HEIGHT), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        FlowRow(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() },
            horizontalArrangement = Arrangement.spacedBy(Space.s), itemVerticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.titleSmall)
            Text(count, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private val HEADER_HEIGHT = 40.dp

/** Where the statuses new since the last visit end. */
@Composable
private fun SeenBeforeLine(modifier: Modifier) {
    Row(modifier.fillMaxWidth().padding(top = Space.m, bottom = Space.xs), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
        Text(stringResource(R.string.statuses_seen_before), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant)
    }
}

private const val FAST_SCROLL_MIN = 60
/** How far a done status fades back: a 45% veil of the page colour, so the picture still reads in light and dark. */
private const val DONE_DIM = .45f

/**
 * A thumb on the end edge for long lists: it fades in while the grid scrolls and fades out a moment after; dragging it
 * jumps through the list and a bubble names the section under it. Hidden from TalkBack, which scrolls the grid itself.
 */
@Composable
private fun BoxScope.FastScroller(grid: LazyGridState, entries: List<GridEntry>, lead: Int, language: String, bottom: Dp) {
    if (entries.size < FAST_SCROLL_MIN) return
    val scope = rememberCoroutineScope()
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(grid) {
        snapshotFlow { grid.isScrollInProgress || dragging }.collectLatest { busy ->
            if (busy) shown = true else { kotlinx.coroutines.delay(1_200); shown = false }
        }
    }
    val alpha by animateFloatAsState(if (shown) 1f else 0f, tween(if (shown) 150 else 300, easing = FastOutSlowInEasing), label = "scroller")
    if (alpha == 0f && !shown) return
    // One mapping both ways (fastScrollIndex / fastScrollFraction), so letting go never moves the thumb.
    val currentLead by rememberUpdatedState(lead)
    val currentEntries by rememberUpdatedState(entries)
    val bubble by remember(grid) { derivedStateOf {
        if (!dragging) null else entrySection(currentEntries, grid.firstVisibleItemIndex - currentLead)?.time
    } }
    val gridFraction by remember(grid) { derivedStateOf {
        val info = grid.layoutInfo
        fastScrollFraction(grid.firstVisibleItemIndex, info.totalItemsCount, info.visibleItemsInfo.size)
    } }
    val thumbHeight = 56.dp
    BoxWithConstraints(Modifier.align(Alignment.TopEnd).fillMaxHeight().padding(top = Space.s, bottom = Space.s + bottom).clearAndSetSemantics { }
        .graphicsLayer { this.alpha = alpha }) {
        val density = LocalDensity.current
        val track = with(density) { (maxHeight - thumbHeight).toPx() }.coerceAtLeast(1f)
        val currentTrack by rememberUpdatedState(track)
        Row(Modifier.align(Alignment.TopEnd).offset {
            IntOffset(0, ((if (dragging) dragFraction else gridFraction) * track).roundToInt())
        }, verticalAlignment = Alignment.CenterVertically) {
            bubble?.let { time ->
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer, shadowElevation = 3.dp) {
                    Text(sectionLabel(time, language), Modifier.padding(horizontal = Space.m, vertical = Space.s),
                        style = MaterialTheme.typography.labelLarge)
                }
            }
            // 48dp wide to grab; the visible pill is thin and hugs the edge.
            Box(Modifier.size(48.dp, thumbHeight).pointerInput(grid) {
                // Keyed on the grid alone: a rescan mid-drag must not restart the gesture and leave `dragging` stuck on.
                try {
                    detectVerticalDragGestures(
                        onDragStart = { dragFraction = gridFraction; dragging = true },
                        onDragEnd = { dragging = false }, onDragCancel = { dragging = false },
                    ) { change, dy ->
                        change.consume()
                        dragFraction = (dragFraction + dy / currentTrack).coerceIn(0f, 1f)
                        val info = grid.layoutInfo
                        val target = fastScrollIndex(dragFraction, info.totalItemsCount, info.visibleItemsInfo.size)
                        scope.launch { grid.scrollToItem(target) }
                    }
                } finally { dragging = false }
            }, contentAlignment = Alignment.CenterEnd) {
                Box(Modifier.padding(end = 2.dp).size(if (dragging) 8.dp else 6.dp, thumbHeight - Space.s).clip(CircleShape)
                    .background(if (dragging) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .7f)))
            }
        }
    }
}

/** "Account 2" when the app has several account folders or this is not its first, else null: the app's own label names it. */
@Composable
private fun accountNumber(source: StatusSource, access: StatusAccess.Ready, language: String): String? =
    if (source.accountIndex != 1 || access.sources.count { it.packageName == source.packageName } > 1)
        stringResource(R.string.statuses_account_n, NezzelFormat.count(source.accountIndex, language)) else null

/** PackageManager's label, in whatever script the app uses; the account number stands in when the app is unknown. */
@Composable
private fun appLabel(source: StatusSource, access: StatusAccess.Ready, language: String): String =
    access.apps.firstOrNull { it.packageName == source.packageName }?.label
        ?: stringResource(R.string.statuses_account_n, NezzelFormat.count(source.accountIndex, language))

@Composable
private fun AppIcon(packageName: String, media: StatusMedia, size: Dp) {
    val icon by rememberTabResource<Bitmap?>(null, packageName) { media.appIcon(packageName) }
    val loaded = icon
    if (loaded != null) Image(loaded.asImageBitmap(), null, Modifier.size(size))
    else Surface(Modifier.size(size), shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {}
}

/** The tab's first screen with several accounts: one open section each (icon, counts, newest few statuses); space alone separates them. */
@Composable
private fun AccountList(state: StatusesState, access: StatusAccess.Ready, media: StatusMedia, language: String, scroll: LazyListState,
                        dock: PaddingValues?, onTop: () -> Unit) {
    ScrollOnTabReselect { onTop(); scroll.scrollToItem(0) }
    LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxSize(), state = scroll, contentPadding = PaddingValues(bottom = Space.l +
        (dock?.calculateBottomPadding() ?: 0.dp))) {
        items(state.accounts, key = { "${it.source.packageName}/${it.source.accountIndex}" }, contentType = { "account" }) { summary ->
            AccountSection(summary, access, media, language) { state.open(summary.source) }
        }
    }
}

@Composable
private fun AccountSection(summary: AccountSummary, access: StatusAccess.Ready, media: StatusMedia, language: String, onOpen: () -> Unit) {
    val title = appLabel(summary.source, access, language)
    val count = pluralStringResource(R.plurals.statuses_count, summary.total, NezzelFormat.count(summary.total, language))
    val subtitle = listOfNotNull(accountNumber(summary.source, access, language), count).joinToString(stringResource(R.string.separator))
    val newText = if (summary.newCount > 0)
        pluralStringResource(R.plurals.statuses_new_n, summary.newCount, NezzelFormat.count(summary.newCount, language)) else null
    val description = listOfNotNull(title, subtitle, newText).joinToString(stringResource(R.string.separator))
    // Flat: no card. The whole section is one full-width touch target and one TalkBack stop that reads as a sentence.
    Column(Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.statuses_open), role = Role.Button, onClick = onOpen)
        .clearAndSetSemantics { contentDescription = description }.padding(horizontal = Space.gutter, vertical = Space.l),
        verticalArrangement = Arrangement.spacedBy(Space.m)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.l)) {
            AppIcon(summary.source.packageName, media, 40.dp)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Content),
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            newText?.let {
                Text(it, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), color = MaterialTheme.colorScheme.primary)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            val more = summary.total - (PREVIEW_COUNT - 1)
            repeat(PREVIEW_COUNT) { index ->
                val item = summary.preview.getOrNull(index)
                Box(Modifier.weight(1f).aspectRatio(1f)) {
                    if (item != null) PreviewThumb(item, media, if (index == PREVIEW_COUNT - 1 && more > 1) more else null, language)
                }
            }
        }
    }
}

/** A small square of the newest statuses; the last one carries "+N" when more wait inside. */
@Composable
private fun PreviewThumb(item: StatusItem, media: StatusMedia, more: Int?, language: String) {
    val thumb = rememberCachedThumbnail(ThumbnailCache.key(item.uri, 240, item.sizeBytes, item.lastModifiedMillis)) { media.thumbnail(item, 240) }
    Surface(Modifier.fillMaxSize(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer) {
        Box(contentAlignment = Alignment.Center) {
            val loaded = thumb
            if (loaded != null) Image(loaded.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else if (item.isVideo) Icon(Icons.Default.PlayArrow, null) else Icon(painterResource(R.drawable.ic_image), null)
            if (more != null) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .5f)), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.statuses_more_n, NezzelFormat.count(more, language)), color = Color.White,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold, textDirection = TextDirection.Ltr))
            } else if (item.isVideo && loaded != null) Icon(Icons.Default.PlayArrow, null, Modifier.align(Alignment.BottomStart)
                .padding(Space.xs).size(18.dp), tint = Color.White)
        }
    }
}

/** Inside one account: back to the cards, the app's icon and name, and how many statuses (and new ones) it holds. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AccountBar(state: StatusesState, access: StatusAccess.Ready, source: StatusSource, media: StatusMedia, language: String,
                       onCollections: () -> Unit) {
    val title = listOfNotNull(appLabel(source, access, language), accountNumber(source, access, language))
        .joinToString(stringResource(R.string.separator))
    val summary = state.accounts.firstOrNull { it.source == source }
    val subtitle = summary?.let { listOfNotNull(
        pluralStringResource(R.plurals.statuses_count, it.total, NezzelFormat.count(it.total, language)),
        if (it.newCount > 0) pluralStringResource(R.plurals.statuses_new_n, it.newCount, NezzelFormat.count(it.newCount, language)) else null,
    ).joinToString(stringResource(R.string.separator)) }
    // One row at any width and text size: a small app icon, the name (WhatsApp or Business must stay apart) and the count
    // one line each, the actions as icons.
    Row(Modifier.fillMaxWidth().windowInsetsPadding(TopAppBarDefaults.windowInsets).heightIn(min = 64.dp).testTag("status-account-bar")
        .padding(horizontal = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = state::closeAccount, modifier = Modifier.size(48.dp)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
        }
        Box(Modifier.padding(start = Space.xs, end = Space.s)) { AppIcon(source.packageName, media, 28.dp) }
        Column(Modifier.weight(1f).padding(end = Space.xs).semantics(mergeDescendants = true) { heading() }) {
            // Shrinks a few steps before it cuts: "WhatsApp Business" at 360dp and large text kept only "WhatsApp Busi…".
            Text(title, Modifier.testTag("status-account-title"), style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Content),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = MaterialTheme.typography.titleMedium.fontSize))
            subtitle?.let { Text(it, Modifier.testTag("status-account-count"), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        if (COLLECTIONS_ENABLED) CollectionsAction(onCollections)
        SortAction(state)
        SelectAction(state)
    }
}

/** Into the saved collections: an icon in the bar, named for TalkBack. */
@Composable
private fun CollectionsAction(onOpen: () -> Unit) {
    IconButton(onClick = onOpen, modifier = Modifier.size(48.dp)) {
        Icon(painterResource(R.drawable.ic_ms_folder), stringResource(R.string.collections_open))
    }
}

/** Newest, Longest or Biggest: a small menu behind one icon, only while there is more than one status to order. */
@Composable
private fun SortAction(state: StatusesState) {
    if (state.showAccountList || (state.access as? StatusAccess.Ready)?.items.orEmpty().size < 2) return
    var open by remember { mutableStateOf(false) }
    fun label(value: StatusSort) = when (value) {
        StatusSort.NEWEST -> R.string.saved_sort_newest
        StatusSort.LONGEST -> R.string.statuses_sort_longest
        StatusSort.BIGGEST -> R.string.saved_sort_largest
    }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.size(48.dp)) {
            Icon(painterResource(R.drawable.ic_ms_sort), stringResource(R.string.statuses_sort_accessibility, stringResource(label(state.sort))))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            StatusSort.entries.forEach { choice ->
                DropdownMenuItem(text = { Text(stringResource(label(choice))) },
                    modifier = Modifier.heightIn(min = 48.dp).semantics { selected = choice == state.sort },
                    trailingIcon = { if (choice == state.sort) Icon(Icons.Default.Check, null) },
                    onClick = { open = false; state.sort = choice })
            }
        }
    }
}

/**
 * The visible way into select mode; long press on a tile is the shortcut. Only while something can still be saved.
 * An icon named for TalkBack, like Collections and Sort beside it: a word does not fit a small phone at large text.
 */
@Composable
private fun SelectAction(state: StatusesState) {
    // Under the New chip, Select picks every new status at once (Select new).
    val selectNew = state.newOnly && state.newCount > 0
    if (state.canSelect) IconButton(onClick = if (selectNew) state::selectNew else state::enterSelect, modifier = Modifier.size(48.dp)) {
        Icon(painterResource(R.drawable.ic_ms_checklist), stringResource(if (selectNew) R.string.statuses_select_new else R.string.statuses_select))
    }
    // Choices that leave nothing hide Select for a moment: its place stays, so Sort doesn't jump to the edge and back.
    else if (state.filteredEmpty) Spacer(Modifier.size(48.dp))
}

@Composable
private fun Chip(selected: Boolean, label: String, check: Boolean = false, count: String? = null, dot: Boolean = false, onClick: () -> Unit) {
    // A chosen chip off the end of the scrolling row (large text, Arabic) comes into view.
    val bring = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    LaunchedEffect(selected) { if (selected) bring.bringIntoView() }
    FilterChip(selected, onClick, label = {
        // One line at any text size: the row scrolls instead of a chip wrapping. The count is its own text, so digits
        // never mix into the word's direction.
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, maxLines = 1, softWrap = false)
            count?.let { Text(NezzelFormat.isolate(it), maxLines = 1, softWrap = false, color = LocalContentColor.current.copy(alpha = .72f)) }
        }
    },
        leadingIcon = if (check && selected) { { Icon(Icons.Default.Check, null, Modifier.size(FilterChipDefaults.IconSize)) } }
            else if (dot) { { Box(Modifier.size(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.tertiary)) } } else null, modifier = Modifier.bringIntoViewRequester(bring).minimumInteractiveComponentSize().heightIn(min = 40.dp), shape = CircleShape,
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer))
}

@Composable
private fun rememberDuration(item: StatusItem, media: StatusMedia): Long? =
    rememberTabResource<Long?>(null, item.uri) { if (item.isVideo) media.durationMillis(item) else null }.value

/** "Video, 0:15, saved": kind, duration when known, then the marks. */
@Composable
private fun describe(item: StatusItem, duration: Long?, saving: Boolean, copies: Int, language: String): String = listOfNotNull(
    stringResource(if (item.isVideo) R.string.statuses_video else R.string.statuses_photo),
    stringResource(R.string.statuses_kept).takeIf { item.archived },
    duration?.let { NezzelFormat.isolate(NezzelFormat.durationMillis(it)) },
    if (copies > 1) pluralStringResource(R.plurals.statuses_copies_n, copies, NezzelFormat.count(copies, language)) else null,
    stringResource(R.string.statuses_saved).takeIf { item.saved },
    stringResource(R.string.statuses_done).takeIf { item.done && !item.saved },
    stringResource(R.string.statuses_saving).takeIf { saving && !item.saved },
    stringResource(R.string.statuses_new).takeIf { item.isNew },
).joinToString(stringResource(R.string.separator))

/**
 * Pops a Saved mark from 0.8 to full size when it appears on a status that was showing (not on one scrolled in saved).
 * Read in a graphicsLayer, so it costs no recomposition; with animations off it simply appears.
 */
@Composable
private fun rememberSavedPop(saved: Boolean): Animatable<Float, AnimationVector1D> {
    val reduced = LocalReducedMotion.current
    val pop = remember { Animatable(1f) }
    var was by remember { mutableStateOf(saved) }
    LaunchedEffect(saved) {
        if (saved && !was && !reduced) { pop.snapTo(.8f); pop.animateTo(1f, tween(Motion.STATE, easing = Motion.EaseOut)) }
        was = saved
    }
    return pop
}

/**
 * One status: the picture previews on tap (picks in select mode) and Save is its own touch target on the picture's
 * corner, so saving needs no preview. Save, then Saving, then Saved. For TalkBack the tile is one stop, Save its action.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StatusTile(item: StatusItem, media: StatusMedia, language: String, thumbPx: Int, copies: Int, done: Boolean, selecting: Boolean, selected: Boolean,
                       saving: Boolean, onClick: () -> Unit, onLongClick: () -> Unit, onSave: () -> Unit) {
    val thumb = rememberCachedThumbnail(ThumbnailCache.key(item.uri, thumbPx, item.sizeBytes, item.lastModifiedMillis)) { media.thumbnail(item, thumbPx) }
    val duration = rememberDuration(item, media)
    val description = describe(item, duration, saving, copies, language)
    val shape = MaterialTheme.shapes.small
    val primary = MaterialTheme.colorScheme.primary
    val pickable = !item.saved && !saving
    val reduced = LocalReducedMotion.current
    // Picked tiles settle in a little, so the choice reads before the check does.
    val scale by animateFloatAsState(if (selected) .92f else 1f,
        motionSpec(reduced, spring(dampingRatio = Spring.DampingRatioMediumBouncy * 1.4f, stiffness = Spring.StiffnessMedium)), label = "tile")
    val pop = rememberSavedPop(item.saved)
    // Done (opened or saved): the picture fades back but stays tappable; the marks on it stay readable.
    val dim by animateFloatAsState(if (done) DONE_DIM else 0f, motionSpec(reduced, tween(Motion.STATE, easing = Motion.EaseOut)), label = "done")
    val veil = MaterialTheme.colorScheme.surface
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    val saveLabel = stringResource(R.string.statuses_save)
    val canSave = !item.saved && !saving && !selecting
    Box(Modifier.aspectRatio(3f / 4f).graphicsLayer { scaleX = scale; scaleY = scale }) {
        Box(Modifier.fillMaxSize().clip(shape)
            .then(if (selected) Modifier.border(3.dp, primary, shape) else Modifier)
            .combinedClickable(onClickLabel = stringResource(if (selecting) R.string.statuses_select else R.string.statuses_preview),
                onLongClickLabel = stringResource(R.string.statuses_select).takeIf { pickable },
                onLongClick = onLongClick.takeIf { pickable }, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = description
                if (selecting && pickable) this.selected = selected
                if (canSave) customActions = listOf(CustomAccessibilityAction(saveLabel) { onSave(); true })
            }) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.secondaryContainer) {
                val loaded = thumb
                if (loaded != null) Image(loaded.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                else Box(contentAlignment = Alignment.Center) {
                    if (item.isVideo) Icon(Icons.Default.PlayArrow, null) else Icon(painterResource(R.drawable.ic_image), null)
                }
            }
            if (dim > 0f) Box(Modifier.fillMaxSize().drawBehind { drawRect(veil, alpha = dim) })
            // Marks: new at top-start, the selection circle at top-end, duration at bottom-start.
            // The new dot: a dark ring keeps it visible on light and busy pictures alike.
            if (item.isNew && !selecting) Box(Modifier.align(Alignment.TopStart).padding(Space.s).size(14.dp).clip(CircleShape)
                .background(Color.Black.copy(alpha = .5f)).padding(1.5.dp).clip(CircleShape).background(MaterialTheme.colorScheme.tertiary))
            if (selecting && pickable) SelectCircle(selected, Modifier.align(Alignment.TopEnd).padding(Space.xs))
            // Kept by the archive after WhatsApp deleted it: a small word on the top-start corner (never new, so no dot there).
            if (item.archived) TileLabel(Modifier.align(Alignment.TopStart).testTag("status-kept")) {
                Text(stringResource(R.string.statuses_kept), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            // Copies above the duration, so neither reaches the Save corner on a narrow tile.
            if (copies > 1 || duration != null) Column(Modifier.align(Alignment.BottomStart)) {
                if (copies > 1) TileLabel(Modifier.testTag("status-copies")) {
                    Text(stringResource(R.string.statuses_copies_badge, NezzelFormat.count(copies, language)),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold, textDirection = TextDirection.Ltr), maxLines = 1)
                }
                duration?.let {
                    TileLabel(Modifier) {
                        Text(NezzelFormat.durationMillis(it), style = MaterialTheme.typography.labelSmall.copy(textDirection = TextDirection.Ltr))
                    }
                }
            }
            // A saved mark on the picture (an icon and a word, never a check circle, so it can't read as selected).
            if (item.saved) TileLabel(Modifier.align(Alignment.BottomEnd).testTag("status-saved")
                .graphicsLayer { scaleX = pop.value; scaleY = pop.value; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(if (rtl) 0f else 1f, 1f) }) {
                Icon(painterResource(R.drawable.ic_download_done), null, Modifier.size(12.dp))
                Text(stringResource(R.string.statuses_saved), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        // In select mode the whole tile picks: no second target on it.
        if (!item.saved && !selecting) CornerSave(saving, onSave, Modifier.align(Alignment.BottomEnd))
    }
}

/**
 * Save: a quiet dark circle on the picture's bottom-end corner, 48dp to touch. White on a scrim reads on any picture
 * without shouting on every tile; teal is kept for selection. Silent for TalkBack: the tile offers Save as an action.
 */
@Composable
private fun CornerSave(saving: Boolean, onSave: () -> Unit, modifier: Modifier) {
    Box(modifier.size(48.dp).testTag("status-save").clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        // The ripple stays round like the button it surrounds.
        Box(Modifier.matchParentSize().clip(CircleShape).clickable(enabled = !saving, onClick = onSave))
        Box(Modifier.size(32.dp).clip(CircleShape).background(Color.Black.copy(alpha = .45f)), contentAlignment = Alignment.Center) {
            if (saving) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
            else Icon(painterResource(R.drawable.ic_download), null, Modifier.size(18.dp), tint = Color.White)
        }
    }
}

/** The tile's dark corner label: duration, or the saved mark. Silent: the tile's description already says both. */
@Composable
private fun TileLabel(modifier: Modifier, content: @Composable RowScope.() -> Unit) {
    Surface(modifier.padding(Space.xs).clearAndSetSemantics { }, color = Color.Black.copy(alpha = .72f), contentColor = Color.White, shape = MaterialTheme.shapes.extraSmall) {
        Row(Modifier.padding(horizontal = Space.xs), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

@Composable
private fun SelectCircle(selected: Boolean, modifier: Modifier) {
    val primary = MaterialTheme.colorScheme.primary
    Surface(modifier.size(24.dp), shape = CircleShape, color = if (selected) primary else Color.Black.copy(alpha = .45f),
        contentColor = MaterialTheme.colorScheme.onPrimary, border = BorderStroke(2.dp, if (selected) primary else Color.White)) {
        if (selected) Icon(Icons.Default.Check, null, Modifier.padding(3.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectionBar(state: StatusesState, language: String, onAddToCollection: (() -> Unit)?) {
    // Picked ones that are copying now still count as picked.
    val count = state.selection.size
    Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(Modifier.fillMaxWidth().windowInsetsPadding(TopAppBarDefaults.windowInsets).heightIn(min = 64.dp).padding(horizontal = Space.xs),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = state::exitSelect, modifier = Modifier.size(48.dp)) { Icon(Icons.Default.Close, stringResource(R.string.saved_selection_close)) }
            Text(pluralStringResource(R.plurals.statuses_selected, count, NezzelFormat.count(count, language)),
                Modifier.weight(1f).padding(vertical = Space.s).semantics { heading(); liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                // French "3 sélectionnées" beside "Tout sélectionner" was seen cut to "3 séle…" on a phone: shrink before cutting.
                autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = MaterialTheme.typography.titleLarge.fontSize))
            // Select all covers what is shown here: this account and filter, not saved yet.
            if (state.allSelected) TextButton(onClick = state::clearSelection, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.statuses_clear_selection))
            } else if (state.canSelect) TextButton(onClick = state::selectAll, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.statuses_select_all))
            }
            if (onAddToCollection != null) IconButton(onClick = onAddToCollection, enabled = state.selectedItems.isNotEmpty(), modifier = Modifier.size(48.dp)) {
                Icon(painterResource(R.drawable.ic_ms_folder), stringResource(R.string.collections_add_title))
            }
        }
    }
}

/** Save N, with the real count done while copies run. */
@Composable
private fun SaveBar(state: StatusesState, language: String) {
    val selected = state.selectedItems
    val count = selected.size
    val bytes = if (selected.isNotEmpty() && selected.all { (it.sizeBytes ?: 0) > 0 }) {
        try { selected.fold(0L) { total, item -> Math.addExact(total, checkNotNull(item.sizeBytes)) } }
        catch (_: ArithmeticException) { null }
    } else null
    // The floating tabs step aside in select mode: the bar keeps clear of the system navigation the tabs covered.
    val nav = WindowInsets.navigationBars
    val dock = LocalDockPadding.current
    Surface(Modifier.layout { measurable, constraints ->
        val extra = (nav.getBottom(this) - dock.calculateBottomPadding().roundToPx()).coerceAtLeast(0)
        val placeable = measurable.measure(constraints.offset(vertical = -extra))
        layout(placeable.width, placeable.height + extra) { placeable.place(0, 0) }
    }, color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.s), verticalArrangement = Arrangement.spacedBy(Space.s)) {
            val (done, total) = state.progress
            if (state.saving && total > 0) {
                Text(stringResource(R.string.statuses_saving_progress, NezzelFormat.count((done + 1).coerceAtMost(total), language),
                    NezzelFormat.count(total, language)), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LinearProgressIndicator(progress = { done.toFloat() / total }, Modifier.fillMaxWidth())
            }
            // While copies run, the bar is their progress; Save N returns once more statuses are picked.
            if (!state.saving || count > 0) Button(onClick = { state.save(state.selectedItems) }, enabled = count > 0,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(when {
                    count > 0 -> pluralStringResource(R.plurals.statuses_save_n, count, NezzelFormat.count(count, language)) +
                        (bytes?.let { stringResource(R.string.separator) + NezzelFormat.isolate(NezzelFormat.size(it, language)) } ?: "")
                    !state.canSelect && !state.saving -> stringResource(R.string.statuses_all_saved)
                    else -> stringResource(R.string.statuses_save)
                })
            }
        }
    }
}

/** The shared swipe viewer over the open account's current filter; Save sits in its top bar, and the viewer stays on the page after it. */
@Composable
private fun StatusViewer(state: StatusesState, opened: StatusItem, media: StatusMedia, language: String, snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val items = state.previewItems
    val pages = remember(items) { items.map { ViewerItem(it.uri, it.isVideo, it.mimeType, timeMillis = it.lastModifiedMillis) } }
    val start = rememberViewerStart(pages, opened.uri)
    val pictures = remember(media, items) {
        val byUri = items.associateBy { it.uri }
        MediaPictures { uri, _, size -> byUri[uri]?.let { media.thumbnail(it, size) } }
    }
    suspend fun shareUri(item: ViewerItem): android.net.Uri? = if (item.uri.scheme == "file") {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            dev.ahmed.savlino.statuses.StatusArchive.shareUri(context, item.uri)
        }
    } else item.uri
    fun launch(intent: Intent) = try { context.startActivity(intent) } catch (_: ActivityNotFoundException) { } catch (_: SecurityException) { }
        catch (_: android.os.FileUriExposedException) { }
    fun launchExternal(item: ViewerItem, build: (android.net.Uri, String) -> Intent) {
        if (item.uri.scheme != "file") { launch(build(item.uri, item.mimeType)); return }
        scope.launch {
            val uri = shareUri(item)
            if (uri == null) snackbar.showSnackbar(context.getString(R.string.share_file_unavailable))
            else launch(build(uri, item.mimeType))
        }
    }
    val confirm = dev.ahmed.savlino.viewer.rememberViewerConfirm()
    CompositionLocalProvider(LocalMediaPictures provides pictures) {
        MediaViewer(pages, start, language, onClose = state::closePreview,
            onShare = { launchExternal(it) { uri, mime -> ViewerIntents.share(uri, mime) } },
            onOpenWith = { launchExternal(it) { uri, mime -> ViewerIntents.openWith(uri, mime) } },
            resolveShareUri = { shareUri(it) },
            onPageClosed = { index -> items.getOrNull(index)?.let { state.reveal = it.uri } }) { page ->
            val item = items.firstOrNull { it.uri == page.uri } ?: return@MediaViewer
            // Shown in the viewer: done from now on.
            LaunchedEffect(item.uri) { state.markDone(item) }
            val saving = item.uri in state.pending
            // On a saved page: jump ahead to the next one still to save (wrapping), so a long run needs no hunting.
            val next = if (item.saved) nextUnsaved(items, item.uri, state.pending) else null
            val go = LocalViewerGo.current
            val pop = key(item.uri) { rememberSavedPop(item.saved) }
            if (item.saved) {
                // One saved state everywhere: the check and the word, white like the bar (the viewer is always dark).
                Row(Modifier.heightIn(min = 48.dp).padding(horizontal = Space.s).semantics(mergeDescendants = true) {}
                    .graphicsLayer { scaleX = pop.value; scaleY = pop.value },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                    Icon(Icons.Default.Check, null, Modifier.size(18.dp), tint = Color.White)
                    Text(stringResource(R.string.statuses_saved), style = MaterialTheme.typography.labelLarge, color = Color.White, maxLines = 1)
                }
                // Gives way to Share and Open with on narrow screens and large text: it shortens, they keep their size.
                // Weighted well above the bar's spacer (1f) so it takes nearly all the free width before shortening.
                if (next != null) TextButton(onClick = { go(next.uri) }, modifier = Modifier.weight(8f, fill = false).heightIn(min = 48.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
                    contentPadding = ButtonDefaults.TextButtonWithIconContentPadding) {
                    // Two lines before it shortens: Arabic, French and large text keep the whole label.
                    val nextLabel = stringResource(R.string.statuses_next_unsaved_description)
                    Text(stringResource(R.string.statuses_next_unsaved), Modifier.weight(1f, fill = false).semantics { contentDescription = nextLabel }, maxLines = 2,
                        overflow = TextOverflow.Ellipsis, style = LocalTextStyle.current.copy(lineBreak = LineBreak.Heading))
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(ButtonDefaults.IconSize))
                }
            } else TextButton(onClick = { confirm(); state.save(listOf(item)) }, enabled = !saving, modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = Color.White, disabledContentColor = Color.White.copy(alpha = .8f))) {
                if (saving) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
                    Spacer(Modifier.width(Space.xs))
                }
                Text(stringResource(if (saving) R.string.statuses_saving else R.string.statuses_save))
            }
        }
    }
}

/** The next status after [from] (wrapping) that still needs saving, without copying the list. */
internal fun nextUnsaved(items: List<StatusItem>, from: android.net.Uri, pending: Set<android.net.Uri>): StatusItem? {
    val at = items.indexOfFirst { it.uri == from }
    for (step in 1 until items.size) {
        val candidate = items[(at + step).mod(items.size)]
        if (!candidate.saved && candidate.uri !in pending) return candidate
    }
    return null
}
