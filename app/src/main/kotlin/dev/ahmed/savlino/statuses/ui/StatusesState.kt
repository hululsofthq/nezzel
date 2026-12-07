package dev.ahmed.savlino.statuses.ui

import android.net.Uri
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.ahmed.savlino.statuses.StatusAccess
import dev.ahmed.savlino.statuses.StatusGrantResult
import dev.ahmed.savlino.statuses.StatusItem
import dev.ahmed.savlino.statuses.StatusLibrary
import dev.ahmed.savlino.statuses.StatusSaveResult
import dev.ahmed.savlino.statuses.StatusSaver
import dev.ahmed.savlino.statuses.StatusSource
import dev.ahmed.savlino.statuses.addStatuses
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

enum class StatusFilter { ALL, PHOTOS, VIDEOS }

/** The opt-in archive as the tab sees it: copies after each scan, and the kept statuses whose live twin is gone. */
interface KeptStatuses {
    /** The person turned the archive on; off, the tab shows and copies nothing. */
    val on: Boolean
    suspend fun copy(items: List<StatusItem>): Int
    fun gone(live: List<StatusItem>): List<StatusItem>
    fun isArchived(live: StatusItem): Boolean = false
}

val LocalKeptStatuses = androidx.compose.runtime.staticCompositionLocalOf<KeptStatuses?> { null }

/** One account card: [preview] holds at most [PREVIEW_COUNT] items, newest first. */
/**
 * What each type chip would show with the other choices as they are: [new] follows the type and Hide done, the types
 * follow New and Hide done. Counts are statuses, so a stack of 3 copies counts 3, as in the headers.
 */
data class FilterCounts(val all: Int = 0, val photos: Int = 0, val videos: Int = 0, val new: Int = 0)

data class AccountSummary(val source: StatusSource, val total: Int, val newCount: Int, val preview: List<StatusItem>)

const val PREVIEW_COUNT = 4

/**
 * Kept on this phone only, no background work: per account folder, the newest status time shown on an earlier visit to
 * the tab ("new" means new to Nezzel, never unseen in WhatsApp), and whether the count note was read.
 */
interface StatusVisits {
    fun seenUpTo(source: StatusSource): Long?
    fun markSeen(source: StatusSource, time: Long)
    var noteDismissed: Boolean
}

class MemoryStatusVisits : StatusVisits {
    val seen = HashMap<StatusSource, Long>()
    override fun seenUpTo(source: StatusSource): Long? = seen[source]
    override fun markSeen(source: StatusSource, time: Long) { seen[source] = time }
    override var noteDismissed = false
}

/** One-shot messages for the screen's snackbar or picker; never carries names or URIs into logs. */
sealed interface StatusEvent {
    /** Exactly one file saved and nothing failed: the snackbar can open it. */
    data class Saved(val uri: Uri, val isVideo: Boolean) : StatusEvent
    /** Several saved, or some saved and some not; [notSaved] is 0 when all made it. */
    /** [noSpace]: at least one copy stopped because storage is full, so the message says why. */
    data class Batch(val saved: Int, val notSaved: Int, val noSpace: Boolean = false) : StatusEvent
    data class Gone(val count: Int) : StatusEvent
    data object NoSpace : StatusEvent
    /** Added to a collection: [added] new there (some may have been there already). */
    data class Collected(val added: Int, val name: String) : StatusEvent
    data object CollectFailed : StatusEvent
    /** Nothing saved and nothing else to blame: [items] can be tried again. */
    data class Failed(val items: List<StatusItem>) : StatusEvent
    /** The picked folder held no statuses: open the picker again. */
    data object ReopenPicker : StatusEvent
}

/**
 * Screen state over a [StatusLibrary]. A null library (not wired yet) never loads and shows the explainer only.
 * Filter, account, sort and hide-done apply to what is shown; selection holds URIs and never reaches past what is shown.
 * Confirmed copies run one at a time in [scope] and finish across tab switches and rotation.
 */
class StatusesState(private val library: StatusLibrary?, private val scope: CoroutineScope, opened: StatusSource? = null,
                    private val visits: StatusVisits? = null, private val factsReader: StatusFactsReader? = null,
                    private val duplicates: StatusDuplicateFinder? = null, private val archive: KeptStatuses? = null) {
    /**
     * With [visits], new means newer than what an earlier visit showed of that account; the mark moves only when a
     * visit ends, so it holds for the whole visit and a killed process loses nothing. No earlier visit: nothing is
     * new. Without [visits], the library's own mark stands.
     */
    private var marks by mutableStateOf<Map<StatusSource, Long?>>(emptyMap())
    /** The mark of the account the grid shows (null on the account list). */
    val seenMark: Long? get() = shownSource?.let { marks[it] }
    private val shownSource get() = selectedAccount ?: ready?.sources?.singleOrNull()
    private val shownNewest = HashMap<StatusSource, Long>()
    private var noteDismissedState by mutableStateOf(visits?.noteDismissed ?: true)
    /** The calm one-time note that WhatsApp may show more than it kept on this phone. */
    val showCountNote get() = !noteDismissedState && (ready?.items?.isNotEmpty() == true)
    fun dismissCountNote() { noteDismissedState = true; visits?.noteDismissed = true }
    /** Null until the first load ends (or forever without a library). */
    var access by mutableStateOf<StatusAccess?>(null); private set
    var wrongFolder by mutableStateOf(false); private set
    private var filterState by mutableStateOf(StatusFilter.ALL)
    var filter: StatusFilter get() = filterState
        set(value) { filterState = value; keepSelectionShown() }
    var account by mutableStateOf(opened); private set
    private var videoFilterState by mutableStateOf(VideoFilter.ANY)
    /** Under Videos: short, long or with sound. Tapping the chosen one again goes back to every video. */
    var videoFilter: VideoFilter get() = videoFilterState
        set(value) { videoFilterState = value; keepSelectionShown() }
    var sort by mutableStateOf(StatusSort.NEWEST)
    private var newOnlyState by mutableStateOf(false)
    /** The New chip: only statuses new since the last visit. Not kept across visits: what is new changes with each one. */
    var newOnly: Boolean get() = newOnlyState
        set(value) { newOnlyState = value; keepSelectionShown() }
    /** Copies of one status as [duplicates] found them, newest first; [stacks] keeps the ones still listed. */
    private var duplicateGroups by mutableStateOf<List<List<Uri>>>(emptyList())
    private var duplicatesJob: Job? = null
    private var duplicatesFor: List<Any?>? = null
    /** The list the running pass works on: a rescan with the same files lets it finish instead of starting over. */
    private var duplicatesRunning: List<Any?>? = null
    private var hideDoneState by mutableStateOf(false)
    /** Hides what is done: opened in the viewer or saved. */
    var hideDone: Boolean get() = hideDoneState
        set(value) { hideDoneState = value; keepSelectionShown() }
    /** Opened in the viewer since this state was made, before a reload carries the lasting mark. */
    private var doneNow by mutableStateOf<Set<Uri>>(emptySet())
    /** Length and sound of the videos read so far (absent: not read yet; null fields: unreadable). */
    var facts by mutableStateOf<Map<Uri, VideoFacts>>(emptyMap()); private set
    /** True while video files are still being read, so a length/sound view can say it isn't complete yet. */
    var readingFacts by mutableStateOf(false); private set
    private var factsJob: Job? = null
    /** The size and time each fact was read under: a changed file is read again, an unknown one on the next visit. */
    private val factsIdentity = HashMap<Uri, Pair<Long?, Long?>>()
    /** Bumped whenever a facts run must not publish any more (rescan, hide, other account). */
    private var factsGeneration = 0
    /** Shared by every facts run, so a hide/show burst never opens more than [FACT_READERS] files at once. */
    private val factReaders = kotlinx.coroutines.sync.Semaphore(FACT_READERS)
    var selection by mutableStateOf<Set<Uri>>(emptySet()); private set
    /** Select mode is visible on its own: it stays on with nothing selected, so Select all is one tap away. */
    var selecting by mutableStateOf(false); private set
    var preview by mutableStateOf<StatusItem?>(null)
    // The viewer's pages, fixed when it opens: saving with Hide saved on must not pull the open page away.
    private var previewOrder by mutableStateOf<List<Uri>>(emptyList())
    /** Queued or copying now; a tile in here shows Saving. */
    var pending by mutableStateOf<Set<Uri>>(emptySet()); private set
    /**
     * Saved since this state was made, with the save count at that moment: covers files whose unknown size/time can't
     * carry a lasting mark. A rescan that starts after the save answers for a marked file, so a deleted copy shows unsaved.
     */
    private var savedNow by mutableStateOf<Map<Uri, Int>>(emptyMap())
    private var savesDone = 0
    /** Files finished and in total for the copies running now; both reset when the queue empties. */
    var progress by mutableStateOf(0 to 0); private set
    val saving get() = pending.isNotEmpty()
    private val channel = Channel<StatusEvent>(Channel.BUFFERED)
    val events = channel.receiveAsFlow()
    val available get() = library != null
    private var loading: Job? = null
    private val copies = Mutex()
    private val saves = mutableSetOf<Job>()
    private var run = Run()

    private val ready get() = access as? StatusAccess.Ready
    /**
     * With several account folders the tab opens on one card per account and the grid shows only the opened one;
     * there is no mixed view. A single account skips the cards. An opened account that vanished falls back to the cards.
     */
    val selectedAccount: StatusSource? get() = ready?.sources?.takeIf { it.size > 1 }?.let { sources -> account?.takeIf { it in sources } }
    val showAccountList get() = (ready?.sources?.size ?: 0) > 1 && selectedAccount == null
    private val markedItems by derivedStateOf { ready?.items.orEmpty().map(::marked) }
    /** One card per non-empty account folder, in folder order; [preview] is the newest few, as the grid orders them. */
    val accounts: List<AccountSummary> by derivedStateOf {
        ready?.let { ready ->
            val raw = ready.items.groupBy { it.source }
            val marked = markedItems.groupBy { it.source }
            ready.sources.map { source ->
                val items = raw[source].orEmpty()
                AccountSummary(source, items.size, marked[source].orEmpty().count { it.isNew }, items.take(PREVIEW_COUNT))
            }
        }.orEmpty()
    }
    /**
     * One tile per status, or per stack of copies: cover (the newest copy still listed) to every copy, cover first.
     * The grid shows the cover with ×N; the viewer shows the copies right after it.
     */
    val stacks: Map<Uri, List<Uri>> by derivedStateOf {
        if (duplicateGroups.isEmpty()) emptyMap() else {
            val live = ready?.items.orEmpty().mapTo(HashSet()) { it.uri }
            buildMap { for (group in duplicateGroups) group.filter { it in live }.takeIf { it.size > 1 }?.let { put(it.first(), it) } }
        }
    }
    private val stacked: Set<Uri> by derivedStateOf { stacks.values.flatMapTo(HashSet()) { it.drop(1) } }
    /** How many statuses a tile stands for: 1, or the copies in its stack. */
    fun weight(uri: Uri): Int = stacks[uri]?.size ?: 1
    private val accountItems by derivedStateOf {
        val chosen = selectedAccount
        val hidden = stacked
        if (chosen == null && hidden.isEmpty()) markedItems
        else markedItems.filter { (chosen == null || it.source == chosen) && it.uri !in hidden }
    }
    /** Filters only when both kinds exist; otherwise every chip but All would be empty. */
    val showFilters by derivedStateOf { accountItems.let { items -> items.any { it.isVideo } && items.any { !it.isVideo } } }
    /** Short / Long / With sound: under Videos, or straight away when there are only videos. */
    val showVideoFilters by derivedStateOf {
        accountItems.any { it.isVideo } && (if (showFilters) filter == StatusFilter.VIDEOS else accountItems.all { it.isVideo })
    }
    val showHideDone by derivedStateOf { accountItems.any { it.done } }
    /** A view that needs lengths or sound while some videos are still being read. */
    val checkingFacts get() = readingFacts && ((showVideoFilters && videoFilter != VideoFilter.ANY) || sort == StatusSort.LONGEST)
    val visible: List<StatusItem> by derivedStateOf {
        val filters = showFilters
        val hide = hideDone && showHideDone
        val onlyNew = newOnly
        // Facts are read only when a view needs them, so reading more of them never redoes the plain views.
        val refine = videoFilter.takeIf { showVideoFilters } ?: VideoFilter.ANY
        val known = if (refine != VideoFilter.ANY || sort == StatusSort.LONGEST) facts else emptyMap()
        sortStatuses(accountItems.filter { item ->
            (!filters || when (filter) { StatusFilter.ALL -> true; StatusFilter.PHOTOS -> !item.isVideo; StatusFilter.VIDEOS -> item.isVideo }) &&
                (!hide || !item.done) && (!onlyNew || item.isNew) && refine.matches(item, known[item.uri])
        }, sort) { known[it.uri] }
    }
    /** Chip counts in one pass; see [FilterCounts]. */
    val counts: FilterCounts by derivedStateOf {
        val hide = hideDone && showHideDone
        val onlyNew = newOnly
        val type = filter.takeIf { showFilters } ?: StatusFilter.ALL
        val stacks = stacks
        // New counts the copies that are new themselves, as the account card does: a saved cover never hides a new copy.
        val newUris = if (stacks.isEmpty()) emptySet() else markedItems.filter { it.isNew }.mapTo(HashSet()) { it.uri }
        var all = 0; var photos = 0; var videos = 0; var new = 0
        for (item in accountItems) {
            if (hide && item.done) continue
            val weight = stacks[item.uri]?.size ?: 1
            val newHere = stacks[item.uri]?.count { it in newUris } ?: (if (item.isNew) 1 else 0)
            if (type == StatusFilter.ALL || item.isVideo == (type == StatusFilter.VIDEOS)) new += newHere
            if (onlyNew && !item.isNew) continue
            all += weight
            if (item.isVideo) videos += weight else photos += weight
        }
        FilterCounts(all, photos, videos, new)
    }
    /** The New chip shows while something is new, and stays while it is on so it can be turned off. */
    val showNew get() = newOnly || counts.new > 0
    /** The choices leave nothing to show, though the account has statuses: say so and offer Show all. */
    val filteredEmpty get() = visible.isEmpty() && accountItems.isNotEmpty() && !checkingFacts
    /** Show all: every choice back to its default. */
    fun showAll() {
        filterState = StatusFilter.ALL; videoFilterState = VideoFilter.ANY; hideDoneState = false; newOnlyState = false
    }
    /** What the viewer swipes through, with live saved marks; statuses that expired drop out. */
    val previewItems: List<StatusItem> get() {
        val byUri = ready?.items.orEmpty().associateBy { it.uri }
        return previewOrder.ifEmpty { pageOrder() }.mapNotNull { byUri[it]?.let(::marked) }
    }
    /** The shown tiles in order, each stack's copies right after its cover. */
    private fun pageOrder(): List<Uri> = stacks.let { stacks -> visible.flatMap { stacks[it.uri] ?: listOf(it.uri) } }
    fun openPreview(item: StatusItem) { previewOrder = pageOrder(); preview = item }
    /** The viewer showed [item]: it is done from now on (dimmed, and hidden by Hide done once the viewer closes). */
    fun markDone(item: StatusItem) {
        if (item.done || item.uri in doneNow) return
        doneNow = doneNow + item.uri
        library?.markDone(item)
    }
    fun closePreview() { preview = null; previewOrder = emptyList() }
    /** The status the viewer closed on: the grid brings it into view, then clears this. */
    var reveal by mutableStateOf<Uri?>(null)
    /** What Select all picks and Save N copies: shown, not saved, not already on its way. */
    private val selectable by derivedStateOf { visible.filter { !it.saved && it.uri !in pending } }
    /** New statuses that Select new would pick, so the count and the button agree under a filter. */
    val newCount by derivedStateOf { selectable.count { it.isNew } }
    val canSelect get() = !showAccountList && selectable.isNotEmpty()
    val allSelected get() = selectable.let { items -> items.isNotEmpty() && items.all { it.uri in selection } }
    val selectedItems get() = selectable.filter { it.uri in selection }

    private fun marked(item: StatusItem): StatusItem {
        val saved = item.saved || item.uri in savedNow
        val new = if (visits == null) item.isNew else marks[item.source].let { mark ->
            mark != null && (item.lastModifiedMillis ?: Long.MIN_VALUE) > mark
        }
        // A kept copy is from an earlier visit: never new.
        val isNew = new && !saved && !item.archived
        val done = item.done || saved || item.uri in doneNow
        return if (saved == item.saved && isNew == item.isNew && done == item.done) item else item.copy(saved = saved, isNew = isNew, done = done)
    }

    private fun loadMarks() {
        val visits = visits ?: return
        marks = ready?.sources.orEmpty().associateWith { visits.seenUpTo(it) }
    }

    /** Notes the newest status of the account on screen; it becomes the next visit's mark when this visit ends. */
    private fun recordSeen() {
        if (visits == null || !active) return
        val source = shownSource ?: return
        val newest = newestTime(ready?.items.orEmpty().filter { it.source == source }) ?: return
        if (newest > (shownNewest[source] ?: Long.MIN_VALUE)) shownNewest[source] = newest
    }

    /**
     * Reads length and sound of the shown account's videos, two files at a time, newest first; what the cache already
     * knows arrives at once. Stops when the visit ends; picks up where it left off on the next one.
     */
    private fun readFacts() {
        val reader = factsReader ?: return
        if (!active) return
        val source = shownSource ?: return
        val known = facts
        val wanted = ready?.items.orEmpty().filter { it.isVideo && it.source == source && it.uri !in known }
        if (wanted.isEmpty() || factsJob?.isActive == true) return
        val generation = factsGeneration
        val byUri = wanted.associateBy { it.uri }
        // A run that a rescan, hide or account switch overtook publishes nothing: its files may have changed or gone.
        fun publish(found: Map<Uri, VideoFacts>) {
            if (generation != factsGeneration || found.isEmpty()) return
            found.keys.forEach { uri -> byUri[uri]?.let { factsIdentity[uri] = it.sizeBytes to it.lastModifiedMillis } }
            facts = facts + found
        }
        factsJob = scope.launch {
            val cached = reader.cached(wanted)
            publish(cached)
            val todo = wanted.filter { it.uri !in cached }
            if (todo.isEmpty()) { if (generation == factsGeneration) reader.flush(ready?.items.orEmpty()); return@launch }
            readingFacts = true
            // Published a few at a time: a grid sorted by length reorders in steps, not on every file.
            val batch = HashMap<Uri, VideoFacts>()
            try {
                val queue = Channel<StatusItem>(Channel.UNLIMITED)
                todo.forEach { queue.trySend(it) }
                queue.close()
                coroutineScope {
                    repeat(FACT_READERS) { launch {
                        for (item in queue) {
                            val read = factReaders.withPermit {
                                try { reader.read(item) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
                            }
                            batch[item.uri] = read ?: VideoFacts(null, null)
                            if (batch.size >= FACT_BATCH) { publish(batch); batch.clear() }
                        }
                    } }
                }
            } finally {
                publish(batch)
                if (generation == factsGeneration) {
                    readingFacts = false
                    withContext(NonCancellable) { reader.flush(ready?.items.orEmpty()) }
                }
            }
        }
    }

    /**
     * Stacks copies of one status, off the main thread, once per new list (a rescan with the same files reuses the last
     * answer). A failure leaves every status on its own tile.
     */
    private fun findDuplicates() {
        val finder = duplicates ?: return
        // Only a real list: an empty one from lost access would also empty the fingerprint cache.
        val items = ready?.items ?: return
        val key = items.map { Triple(it.uri, it.sizeBytes, it.lastModifiedMillis) }
        if (key == duplicatesFor || (key == duplicatesRunning && duplicatesJob?.isActive == true)) return
        duplicatesJob?.cancel()
        duplicatesRunning = key
        duplicatesJob = scope.launch {
            val found = try { finder.groups(items) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
            // A failure drops the old stacks too: they may hold files that changed since.
            duplicateGroups = found?.filter { it.size > 1 }.orEmpty()
            duplicatesFor = key.takeIf { found != null }
            // Copies that just went under a cover leave the selection, so the bar and Save N agree.
            keepSelectionShown()
        }
    }

    /** Stops the running facts read; whatever it still finds is dropped. */
    private fun stopFacts() {
        factsGeneration++
        factsJob?.cancel(); factsJob = null
        readingFacts = false
    }

    /**
     * Keeps only facts read under the file's current size and time; with [unknownToo] (a new visit) facts of files whose
     * size or time is unknown go as well, so they are read again rather than trusted.
     */
    private fun dropStaleFacts(items: List<StatusItem>, unknownToo: Boolean) {
        val now = items.associate { it.uri to (it.sizeBytes to it.lastModifiedMillis) }
        val keep = facts.filterKeys { uri ->
            val id = factsIdentity[uri]
            now[uri] != null && id == now[uri] && !(unknownToo && (id?.first == null || id.second == null))
        }
        if (keep.size != facts.size) facts = keep
        factsIdentity.keys.retainAll(keep.keys)
    }

    private fun endVisit() {
        val visits = visits ?: return
        for ((source, time) in shownNewest) if (visits.seenUpTo(source).let { it == null || time > it }) visits.markSeen(source, time)
        shownNewest.clear()
    }

    /** Select new: select mode with every new status that can still be saved already picked. */
    fun selectNew() {
        selecting = true
        selection = selectable.filter { it.isNew }.mapTo(HashSet()) { it.uri }
    }

    private var loadedAt = Long.MIN_VALUE

    fun stale(now: Long = android.os.SystemClock.elapsedRealtime()) = loadedAt == Long.MIN_VALUE || now - loadedAt > STALE_MS

    /** True only while a pull-down rescan runs; the automatic rescans stay quiet. */
    var pulling by mutableStateOf(false); private set

    /** Pull down on the tab: WhatsApp may add statuses while Nezzel stays open, and nothing tells the app. */
    fun pull() {
        if (library == null) return
        pulling = true
        refresh()
    }

    fun refresh() {
        val library = library ?: return
        loading?.cancel()
        loading = scope.launch {
            val savesBefore = savesDone
            val loaded = withKept(library.load())
            loadedAt = android.os.SystemClock.elapsedRealtime()
            access = loaded
            pulling = false
            // Lost access or a vanished folder closes the account, so a later grant never reopens it untapped
            val closed = loaded !is StatusAccess.Ready || (account != null && account !in loaded.sources)
            if (loaded !is StatusAccess.Ready || account !in loaded.sources) account = null
            // Select mode's bars belong to the grid: with no grid left (access lost, nothing to show) they go too.
            if (closed || (loaded as? StatusAccess.Ready)?.items.isNullOrEmpty()) exitSelect()
            loadMarks()
            // Items can vanish at any time (statuses expire after about a day): drop selections that went with them.
            keepSelectionShown()
            val items = (loaded as? StatusAccess.Ready)?.items.orEmpty()
            if (loaded is StatusAccess.Ready) {
                val byUri = items.associateBy { it.uri }
                savedNow = savedNow.filter { (uri, at) ->
                    val item = byUri[uri] ?: return@filter false
                    at > savesBefore || item.saved || item.sizeBytes == null || item.lastModifiedMillis == null
                }
            }
            preview = preview?.let { shown -> items.firstOrNull { it.uri == shown.uri } }
            if (loaded is StatusAccess.Ready) {
                val live = items.mapTo(HashSet()) { it.uri }
                dropStaleFacts(items, unknownToo = false)
                doneNow = doneNow.filterTo(HashSet()) { it in live }
            }
            // A read started on the old list may hold facts of files that changed meanwhile: start over on the new one.
            stopFacts()
            readFacts()
            findDuplicates()
            recordSeen()
            countReady()
        }
    }

    /**
     * With the archive on: copies this scan's statuses off the main thread, and lists the kept ones WhatsApp already deleted
     * among the live ones, in time order. Off, the scan is shown as it is.
     */
    private suspend fun withKept(loaded: StatusAccess): StatusAccess {
        val archive = archive ?: return loaded
        val library = library ?: return loaded
        // The switch is a preference already in memory: read here, so an archive that is off costs the scan no thread hop.
        if (loaded !is StatusAccess.Ready || !archive.on) return loaded
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                archive.copy(loaded.items)
                for (item in loaded.items) if (item.saved && archive.isArchived(item)) library.carrySavedMark(item)
            } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { }
        }
        val rawGone = withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { archive.gone(loaded.items) }.getOrDefault(emptyList()) }
        if (rawGone.isEmpty()) return loaded
        val gone = try { library.applySavedMarks(rawGone) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { rawGone }
        val items = (loaded.items + gone).sortedByDescending { it.lastModifiedMillis ?: Long.MIN_VALUE }
        val sources = loaded.sources + gone.map { it.source }.distinct().filter { it !in loaded.sources }
        return loaded.copy(sources = sources, items = items)
    }

    // A visit is one stretch of the tab being shown. It lives here, not in the composition, so a rotation is the same visit.
    private var active = false
    private var visit = 0
    private var readyVisit = 0

    /** The tab became shown or hidden. Hiding it ends the visit and select mode; confirmed copies keep running. */
    fun setActive(shown: Boolean) {
        if (shown == active) return
        active = shown
        if (shown) {
            visit++
            // The marks for this whole visit are what earlier visits saw; what this one shows is committed when it ends.
            loadMarks()
            recordSeen()
            countReady()
            dropStaleFacts(ready?.items.orEmpty(), unknownToo = true)
            readFacts()
        } else { endVisit(); exitSelect(); stopFacts() }
    }

    /** Once per visit, when the tab shows at least one status that isn't saved. */
    private fun countReady() {
        val library = library ?: return
        if (!active || readyVisit == visit || ready?.items.orEmpty().none { !marked(it).saved }) return
        readyVisit = visit
        library.readyShown()
    }

    fun picked(tree: Uri?) {
        val library = library ?: return
        scope.launch {
            when (library.onPicked(tree)) {
                StatusGrantResult.Granted -> { wrongFolder = false; refresh() }
                StatusGrantResult.WrongFolder -> { wrongFolder = true; channel.send(StatusEvent.ReopenPicker) }
                StatusGrantResult.Cancelled -> Unit
            }
        }
    }

    fun open(source: StatusSource) {
        account = source
        filterState = StatusFilter.ALL
        videoFilterState = VideoFilter.ANY
        newOnlyState = false
        recordSeen()
        // Another account's videos: the reader moves over to them.
        stopFacts()
        readFacts()
    }
    /** Back from one account to the cards; a selection never crosses accounts. */
    fun closeAccount() {
        account = null
        exitSelect()
        stopFacts()
    }

    fun enterSelect() { selecting = true }
    fun exitSelect() { selecting = false; selection = emptySet() }
    /** Saved or saving statuses can't be picked: there is nothing left to do with them. */
    fun toggle(item: StatusItem) {
        if (item.uri !in selection && (marked(item).saved || item.uri in pending)) return
        selecting = true
        selection = if (item.uri in selection) selection - item.uri else selection + item.uri
    }
    fun selectAll() { selecting = true; selection = selectable.mapTo(HashSet()) { it.uri } }
    fun clearSelection() { selection = emptySet() }

    private fun keepSelectionShown() {
        if (selection.isEmpty()) return
        val shown = visible.filter { !it.saved }.mapTo(HashSet()) { it.uri }
        selection = selection.filterTo(HashSet()) { it in shown }
    }

    /**
     * Queues [items] for copying, one file at a time. Saved ones and ones already queued are skipped, so a repeated tap
     * never copies twice. Each finished file updates its tile and leaves the selection; files that didn't save stay
     * selected. The preview stays open. One message sums up the run when the queue empties.
     */
    fun save(items: List<StatusItem>) {
        val library = library ?: return
        val fresh = items.filter { !marked(it).saved && it.uri !in pending }.distinctBy { it.uri }
        if (fresh.isEmpty()) return
        pending = pending + fresh.map { it.uri }
        progress = progress.first to progress.second + fresh.size
        val reservation = StatusSaver.reserveSave()
        val job = scope.launch {
            copies.withLock {
                for (item in fresh) {
                    val result = try { library.saveOne(item) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { StatusSaveResult.Failed }
                    run.add(item, result)
                    if (result is StatusSaveResult.Saved) {
                        if (!item.archived && archive?.on == true) {
                            val archived = try { withContext(kotlinx.coroutines.Dispatchers.IO) { archive.isArchived(item) } }
                                catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { false }
                            if (archived) try { library.carrySavedMark(item) }
                                catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { }
                        }
                        savedNow = savedNow + (item.uri to ++savesDone); selection = selection - item.uri
                    }
                    pending = pending - item.uri
                    progress = progress.first + 1 to progress.second
                }
                if (pending.isEmpty()) finishRun()
            }
        }
        saves += job
        job.invokeOnCompletion { reservation.close(); saves -= job }
    }

    /**
     * Adds [items] to collection [id]: unsaved ones are saved first by the normal path, one run at a time with the saves.
     * The tiles show Saving meanwhile; a reload then shows them saved.
     */
    fun addToCollection(id: String, items: List<StatusItem>, store: dev.ahmed.savlino.statuses.StatusCollections, done: () -> Unit = {}) {
        val library = library ?: return
        val picked = items.distinctBy { it.uri }.filter { it.uri !in pending }
        if (picked.isEmpty()) return
        val uris = picked.map { it.uri }
        pending = pending + uris
        val reservation = StatusSaver.reserveSave()
        val job = scope.launch {
            val result = try {
                copies.withLock { store.addStatuses(id, picked, library) }
            } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
            pending = pending - uris.toSet()
            val name = withContext(kotlinx.coroutines.Dispatchers.IO) { store.get(id)?.name }
            if (result == null || name == null || (result.added == 0 && result.alreadyThere == 0)) channel.send(StatusEvent.CollectFailed)
            else {
                if (result.failed == 0) exitSelect() else selection = selection - uris.toSet()
                channel.send(StatusEvent.Collected(result.added + result.alreadyThere, name))
            }
            done()
            refresh()
        }
        saves += job
        job.invokeOnCompletion { reservation.close(); saves -= job }
    }

    private suspend fun finishRun() {
        val done = run
        run = Run()
        progress = 0 to 0
        // All picked files made it: select mode is done. Files that didn't save stay picked for another try.
        if (selecting && selection.isEmpty()) exitSelect()
        done.event()?.let { channel.send(it) }
        refresh()
    }

    /** What one run of copies did, for its closing message. */
    private class Run {
        private var lastSaved: Pair<Uri, Boolean>? = null
        private var saved = 0
        private var gone = 0
        private var noSpace = 0
        private val failed = ArrayList<StatusItem>()
        fun add(item: StatusItem, result: StatusSaveResult) {
            when (result) {
                is StatusSaveResult.Saved -> { saved++; lastSaved = result.uri to item.isVideo }
                StatusSaveResult.Gone -> gone++
                StatusSaveResult.NoSpace -> noSpace++
                StatusSaveResult.Failed -> failed += item
                StatusSaveResult.Cancelled -> Unit
            }
        }
        fun event(): StatusEvent? {
            val notSaved = gone + noSpace + failed.size
            return when {
                saved == 1 && notSaved == 0 -> lastSaved?.let { (uri, video) -> StatusEvent.Saved(uri, video) }
                saved > 0 -> StatusEvent.Batch(saved, notSaved, noSpace > 0)
                noSpace > 0 -> StatusEvent.NoSpace
                failed.isNotEmpty() -> StatusEvent.Failed(failed.toList())
                gone > 0 -> StatusEvent.Gone(gone)
                else -> null
            }
        }
    }
}

/** A quick return to the tab within this window shows the last scan instead of rescanning. */
private const val STALE_MS = 60_000L
/** Video files opened at once while reading length and sound. */
private const val FACT_READERS = 2
private const val FACT_BATCH = 8
