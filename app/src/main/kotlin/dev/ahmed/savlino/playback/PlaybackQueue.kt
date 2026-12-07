package dev.ahmed.savlino.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import dev.ahmed.savlino.downloads.SavedMedia
import dev.ahmed.savlino.downloads.SavedMediaKind
import dev.ahmed.savlino.viewer.ViewerItem
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

typealias QueueEntryId = String

data class QueueEntry(val id: QueueEntryId, val uri: Uri)

enum class QueueResult { OK, EMPTY, INVALID_SOURCE, FULL, STALE_ENTRY, UNAVAILABLE, NO_AUDIO, UNSUPPORTED, START_FAILED, STORAGE_FAILED }

data class QueueIssue(val entryId: QueueEntryId?, val reason: QueueResult)

data class QueueState(
    val entries: List<QueueEntry> = emptyList(),
    val currentId: QueueEntryId? = null,
    val positionMs: Long = 0,
    val playback: PlaybackState = PlaybackState.Idle,
    val playWhenReady: Boolean = false,
    val isPlaying: Boolean = false,
    val lastIssue: QueueIssue? = null,
    /** The current file's length once the player knows it; 0 while unknown (a restored, paused queue). */
    val durationMs: Long = 0,
)

/** What the screens may ask of the queue; [PlaybackQueue] is the real one, tests pass their own. */
interface QueueCommands {
    val state: StateFlow<QueueState>
    suspend fun playAll(items: List<SavedMedia>, shuffle: Boolean = false): QueueResult
    suspend fun playNext(item: SavedMedia): QueueResult
    suspend fun addToQueue(item: SavedMedia): QueueResult
    suspend fun move(id: QueueEntryId, before: QueueEntryId?): QueueResult
    suspend fun remove(id: QueueEntryId): QueueResult
    suspend fun restore(entry: QueueEntry, index: Int): QueueResult
    suspend fun play(): QueueResult
    suspend fun pause(): QueueResult
    suspend fun next(): QueueResult
    suspend fun previous(): QueueResult
    suspend fun skipTo(id: QueueEntryId): QueueResult
}

/** App-internal commands. Once loaded, the session player's playlist is the live queue. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackQueue internal constructor(
    private val environment: PlaybackEnvironment,
    private val store: PlaybackQueueStore = PlaybackQueueStore(File(environment.context.noBackupFilesDir, "playback-queue.json")),
) : QueueCommands {
    private val mutableState = MutableStateFlow(QueueState())
    override val state: StateFlow<QueueState> = mutableState.asStateFlow()
    private val commands = Mutex()
    private val resumeWrites = Mutex()
    private var player: Player? = null
    private var stop: (() -> Unit)? = null
    private var connection: ListenableFuture<MediaController>? = null
    private var loadedOnPlayer = false
    private var editingPlayer = false
    private var tick: PlaybackCancellation? = null
    private var metadataJob: Job? = null
    private var metadataId: QueueEntryId? = null
    private var oldArtworkId: QueueEntryId? = null
    private var recovery: PlaybackCancellation? = null
    private var handoff: CompletableDeferred<QueueResult>? = null
    private var lastSnapshot: QueueSnapshot? = null
    private var revision = 0L
    private var latestWrite: Deferred<Boolean>? = null
    private var fileDuration = 0L
    internal val isHandingOff get() = handoff != null
    private val restored = environment.scope.async {
        val snapshot = store.read()
        lastSnapshot = snapshot
        showDormant(snapshot)
    }

    /** Clear, replace and Stop can deliver callbacks while the player is still being edited. */
    private val listener = object : Player.Listener {
        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (editingPlayer || handoff != null || !loadedOnPlayer) return
            if (oldPosition.mediaItem?.mediaId != newPosition.mediaItem?.mediaId) {
                saveFile(oldPosition.mediaItem, oldPosition.positionMs, fileDuration,
                    completed = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
                fileDuration = 0
            }
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (editingPlayer || !loadedOnPlayer) return
            val pending = handoff
            val issue = player.playerError?.let(::queueFailure)
                ?: if (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_ENDED) audioIssue(player) else null
            if (pending != null) {
                if (issue != null) pending.complete(issue)
                else if (player.playbackState == Player.STATE_READY) pending.complete(QueueResult.OK)
                else if (player.playbackState == Player.STATE_ENDED) pending.complete(QueueResult.UNAVAILABLE)
                return
            }
            if (issue != null) {
                scheduleSkip(player, issue)
                return
            }
            if (player.playbackState == Player.STATE_ENDED) {
                scheduleEnd(player)
                return
            }
            if (events.contains(Player.EVENT_IS_PLAYING_CHANGED) && !player.isPlaying) checkpointFile(player)
            publish(player, entriesChanged = events.contains(Player.EVENT_TIMELINE_CHANGED))
        }
    }

    override suspend fun playAll(items: List<SavedMedia>, shuffle: Boolean): QueueResult = command {
        val sources = items.filter { it.kind == SavedMediaKind.AUDIO || it.kind == SavedMediaKind.VIDEO }
        if (sources.isEmpty()) return@command QueueResult.EMPTY
        if (sources.size > QUEUE_LIMIT) return@command QueueResult.FULL
        if (sources.any { !validQueueUri(it.uri) }) return@command QueueResult.INVALID_SOURCE
        val ordered = if (shuffle) sources.shuffled() else sources
        val first = ordered.first()
        checkpointFile(player)?.join()
        val position = resumeWrites.withLock {
            environment.resume.position(savedItem(first.uri), first.size, first.durationMillis ?: 0)
        }
        val target = activePlayer() ?: return@command QueueResult.START_FAILED
        environment.videoOwner?.pause()
        val entries = ordered.map { entry(it.uri) }
        install(target, entries, 0, position)
        target.play()
        if (player === target) QueueResult.OK else QueueResult.START_FAILED
    }

    override suspend fun playNext(item: SavedMedia): QueueResult = insert(item, next = true)
    override suspend fun addToQueue(item: SavedMedia): QueueResult = insert(item, next = false)

    private suspend fun insert(item: SavedMedia, next: Boolean): QueueResult = command {
        if (!validQueueUri(item.uri) || (item.kind != SavedMediaKind.AUDIO && item.kind != SavedMediaKind.VIDEO))
            return@command QueueResult.INVALID_SOURCE
        val current = mutableState.value
        if (current.entries.size >= QUEUE_LIMIT) return@command QueueResult.FULL
        val index = if (next) current.entries.indexOfFirst { it.id == current.currentId } + 1 else current.entries.size
        val entry = entry(item.uri)
        val target = player?.takeIf { loadedOnPlayer }
        if (target == null) {
            val entries = current.entries.toMutableList().apply { add(index, entry) }
            updateDormant(snapshot().copy(entries = entries))
        } else {
            edit { target.addMediaItem(index, mediaItem(entry)) }
            publish(target, entriesChanged = true)
        }
        QueueResult.OK
    }

    override suspend fun move(id: QueueEntryId, before: QueueEntryId?): QueueResult = command {
        val entries = mutableState.value.entries
        val from = entries.indexOfFirst { it.id == id }
        val anchor = if (before == null) entries.size else entries.indexOfFirst { it.id == before }
        if (from == -1 || anchor == -1) return@command QueueResult.STALE_ENTRY
        val to = if (anchor > from) anchor - 1 else anchor
        if (from != to) {
            val target = player?.takeIf { loadedOnPlayer }
            if (target == null) {
                val reordered = entries.toMutableList().apply { add(to, removeAt(from)) }
                updateDormant(snapshot().copy(entries = reordered))
            } else {
                edit { target.moveMediaItem(from, to) }
                publish(target, entriesChanged = true)
            }
        }
        QueueResult.OK
    }

    override suspend fun remove(id: QueueEntryId): QueueResult = command {
        val index = mutableState.value.entries.indexOfFirst { it.id == id }
        if (index < 0) return@command QueueResult.STALE_ENTRY
        removeAt(index)
        QueueResult.OK
    }

    /**
     * Undo for [remove]: the same entry (same id) back at [index], clamped to the queue as it is now. A queue left with
     * nothing current (its last entry removed) takes it as current again, paused.
     */
    override suspend fun restore(entry: QueueEntry, index: Int): QueueResult = command {
        if (!validQueueUri(entry.uri)) return@command QueueResult.INVALID_SOURCE
        val current = mutableState.value
        if (current.entries.any { it.id == entry.id }) return@command QueueResult.STALE_ENTRY
        if (current.entries.size >= QUEUE_LIMIT) return@command QueueResult.FULL
        val at = index.coerceIn(0, current.entries.size)
        val target = player?.takeIf { loadedOnPlayer }
        if (target == null) {
            val entries = current.entries.toMutableList().apply { add(at, entry) }
            updateDormant(snapshot().copy(entries = entries, currentId = current.currentId ?: entry.id,
                positionMs = if (current.currentId == null) 0 else current.positionMs))
        } else {
            edit { target.addMediaItem(at, mediaItem(entry)) }
            publish(target, entriesChanged = true)
        }
        QueueResult.OK
    }

    suspend fun clear(): QueueResult = command {
        checkpointFile(player)
        loadedOnPlayer = false
        updateDormant(QueueSnapshot())
        stop?.invoke()
        if (latestWrite?.await() == false) QueueResult.STORAGE_FAILED else QueueResult.OK
    }

    override suspend fun play(): QueueResult = command {
        val saved = snapshot()
        if (saved.entries.isEmpty()) return@command QueueResult.EMPTY
        val target = activePlayer() ?: return@command QueueResult.START_FAILED
        environment.videoOwner?.pause()
        if (!loadedOnPlayer) {
            val index = saved.entries.indexOfFirst { it.id == saved.currentId }.coerceAtLeast(0)
            install(target, saved.entries, index, saved.positionMs)
        }
        target.play()
        if (player === target) QueueResult.OK else QueueResult.START_FAILED
    }

    override suspend fun pause(): QueueResult = command {
        pauseForVideo()
        QueueResult.OK
    }

    override suspend fun next(): QueueResult = step(1)
    override suspend fun previous(): QueueResult = step(-1)
    /** A tap on a queue row: that file from its start. */
    override suspend fun skipTo(id: QueueEntryId): QueueResult = step(0, id)

    private suspend fun step(direction: Int, id: QueueEntryId? = null): QueueResult = command {
        val current = mutableState.value
        val index = if (id != null) current.entries.indexOfFirst { it.id == id }
            else current.entries.indexOfFirst { it.id == current.currentId } + direction
        val entry = current.entries.getOrNull(index) ?: return@command if (id != null) QueueResult.STALE_ENTRY else QueueResult.EMPTY
        val target = player?.takeIf { loadedOnPlayer }
        if (target == null) {
            updateDormant(snapshot().copy(currentId = entry.id, positionMs = 0))
        } else {
            target.seekToDefaultPosition(index)
            publish(target)
        }
        QueueResult.OK
    }

    internal fun pauseForVideo() {
        if (loadedOnPlayer && handoff == null) {
            player?.let { target ->
                target.pause()
                checkpointFile(target)
                publish(target)
            }
        }
    }

    internal suspend fun listen(
        item: ViewerItem, positionMs: Long, speed: Float, play: () -> Boolean, stillCurrent: () -> Boolean,
    ): QueueResult = command {
        if (!item.isVideo || item.isAudio || item.resumePolicy != ResumePolicy.SAVED || !validQueueUri(item.uri))
            return@command QueueResult.INVALID_SOURCE
        val before = snapshot()
        val current = before.entries.indexOfFirst { it.id == before.currentId }
        val reuse = before.entries.getOrNull(current)?.uri == item.uri
        if (!reuse && before.entries.size == QUEUE_LIMIT) return@command QueueResult.FULL
        val index = if (reuse) current else current + 1
        val entries = if (reuse) before.entries else before.entries.toMutableList().apply { add(index, entry(item.uri)) }
        val target = activePlayer() ?: return@command QueueResult.START_FAILED
        if (!stillCurrent()) {
            if (!loadedOnPlayer) stop?.invoke()
            return@command QueueResult.STALE_ENTRY
        }
        val pending = CompletableDeferred<QueueResult>()
        handoff = pending
        var committed = false
        try {
            install(target, entries, index, positionMs, speed)
            val result = withTimeoutOrNull(10_000) { pending.await() } ?: QueueResult.START_FAILED
            if (result != QueueResult.OK) return@command result
            if (player !== target || !stillCurrent()) return@command QueueResult.STALE_ENTRY
            if (!environment.foreground.value) return@command QueueResult.START_FAILED
            target.playWhenReady = play()
            if (player !== target) return@command QueueResult.START_FAILED
            handoff = null
            committed = true
            publish(target, entriesChanged = true)
            QueueResult.OK
        } finally {
            if (!committed) {
                handoff = null
                loadedOnPlayer = false
                updateDormant(before)
                stop?.invoke()
            }
        }
    }

    internal fun attach(target: Player, onStop: () -> Unit) {
        check(player == null)
        player = target
        stop = onStop
        target.addListener(listener)
    }

    internal fun startFailed() {
        handoff?.complete(QueueResult.START_FAILED)
        mutableState.value = mutableState.value.copy(lastIssue = QueueIssue(snapshot().currentId, QueueResult.START_FAILED))
    }

    internal fun detach(): Job? {
        val target = player ?: return null
        val resumeWrite = if (loadedOnPlayer && handoff == null) {
            val checkpoint = checkpointFile(target)
            publish(target)
            checkpoint
        } else null
        target.removeListener(listener)
        player = null
        stop = null
        loadedOnPlayer = false
        handoff?.complete(QueueResult.START_FAILED)
        recovery?.cancel(); recovery = null
        tick?.cancel(); tick = null
        metadataJob?.cancel(); metadataJob = null; metadataId = null; oldArtworkId = null
        connection?.let(MediaController::releaseFuture); connection = null
        showDormant(snapshot(), playback = mutableState.value.playback.takeIf { it == PlaybackState.Ended })
        val write = latestWrite
        if (write == null && resumeWrite == null) return null
        val expected = revision
        return environment.scope.launch {
            // A newer edit already has its own write. Never retry an older snapshot over it.
            if (write?.await() == false && revision == expected) {
                persist()
                latestWrite?.await()
            }
            resumeWrite?.join()
        }
    }

    private suspend fun activePlayer(): Player? {
        if (!environment.foreground.value) return null
        player?.let { return it }
        val context = environment.context
        val token = SessionToken(context, ComponentName(context, AudioPlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        try {
            val connected = suspendCancellableCoroutine { continuation ->
                future.addListener({
                    val result = runCatching { future.get() }.getOrNull()
                    if (continuation.isActive) continuation.resume(result)
                }, ContextCompat.getMainExecutor(context))
            }
            if (connected == null || !environment.foreground.value) return null
            if (environment.audioService?.activateQueue() == null) return null
            connection = future
            return player
        } finally {
            if (connection !== future) MediaController.releaseFuture(future)
        }
    }

    private suspend fun command(action: suspend () -> QueueResult): QueueResult =
        withContext(Dispatchers.Main.immediate) {
            commands.withLock {
                restored.await()
                val before = latestWrite
                action().also { if (it == QueueResult.OK && latestWrite !== before) latestWrite?.await() }
            }
        }

    private fun install(target: Player, entries: List<QueueEntry>, index: Int, position: Long, speed: Float = 1f) {
        fileDuration = 0
        recovery?.cancel(); recovery = null
        metadataJob?.cancel(); metadataJob = null; metadataId = null; oldArtworkId = null
        loadedOnPlayer = true
        edit {
            target.pause()
            target.repeatMode = Player.REPEAT_MODE_OFF
            if (target.shuffleModeEnabled) target.shuffleModeEnabled = false
            target.setPlaybackSpeed(speed)
            target.setMediaItems(entries.map(::mediaItem), index, position)
            target.prepare()
        }
        if (handoff == null) publish(target, entriesChanged = true)
        // Fast players can report their initial state synchronously during prepare().
        listener.onEvents(target, EMPTY_EVENTS)
    }

    private fun removeAt(index: Int, issue: QueueResult? = null) {
        val current = mutableState.value
        val entry = current.entries[index]
        val target = player?.takeIf { loadedOnPlayer }
        val removingCurrent = entry.id == (target?.currentMediaItem?.mediaId ?: current.currentId)
        if (issue != null) mutableState.value = current.copy(lastIssue = QueueIssue(entry.id, issue))
        val successor = current.entries.getOrNull(index + 1)
        if (target != null && removingCurrent && issue == null) checkpointFile(target)
        if (target == null || (removingCurrent && successor == null)) {
            loadedOnPlayer = false
            val left = current.entries.toMutableList().apply { removeAt(index) }
            updateDormant(QueueSnapshot(left, if (removingCurrent) successor?.id else current.currentId,
                if (removingCurrent) 0 else current.positionMs))
            stop?.invoke()
        } else {
            edit {
                target.removeMediaItem(index)
                if (issue != null && target.playbackState == Player.STATE_IDLE) target.prepare()
            }
            publish(target, entriesChanged = true)
            listener.onEvents(target, EMPTY_EVENTS)
        }
    }

    private fun scheduleSkip(target: Player, issue: QueueResult) {
        val id = target.currentMediaItem?.mediaId ?: return
        recovery?.cancel()
        recovery = environment.scheduler.after(0) {
            recovery = null
            if (player === target && loadedOnPlayer && target.currentMediaItem?.mediaId == id) {
                val index = mutableState.value.entries.indexOfFirst { it.id == id }
                if (index >= 0) removeAt(index, issue)
            }
        }
    }

    private fun scheduleEnd(target: Player) {
        val id = target.currentMediaItem?.mediaId
        recovery?.cancel()
        recovery = environment.scheduler.after(0) {
            recovery = null
            if (player === target && loadedOnPlayer && target.playbackState == Player.STATE_ENDED && target.currentMediaItem?.mediaId == id) {
                saveFile(target.currentMediaItem, 0, 0, completed = true)
                loadedOnPlayer = false
                val ended = snapshot().copy(currentId = null, positionMs = 0)
                updateDormant(ended, PlaybackState.Ended)
                stop?.invoke()
            }
        }
    }

    private fun publish(target: Player, entriesChanged: Boolean = false) {
        val current = mutableState.value
        val entries = if (entriesChanged) List(target.mediaItemCount) { index ->
            val media = target.getMediaItemAt(index)
            QueueEntry(media.mediaId, checkNotNull(media.localConfiguration).uri)
        } else current.entries
        val id = target.currentMediaItem?.mediaId
        if (target.duration > 0) fileDuration = target.duration
        mutableState.value = current.copy(entries = entries, currentId = id,
            positionMs = if (id == null) 0 else target.currentPosition.coerceAtLeast(0),
            playback = when (target.playbackState) {
                Player.STATE_BUFFERING -> PlaybackState.Loading
                Player.STATE_READY -> PlaybackState.Ready
                Player.STATE_ENDED -> PlaybackState.Ended
                else -> PlaybackState.Idle
            }, playWhenReady = target.playWhenReady, isPlaying = target.isPlaying,
            durationMs = if (id == null) 0 else target.duration.coerceAtLeast(0))
        persist()
        if (target.isPlaying && tick == null) tick = environment.scheduler.after(5_000) {
            tick = null
            if (player === target && target.isPlaying && loadedOnPlayer && handoff == null) {
                checkpointFile(target)
                publish(target)
            }
        } else if (!target.isPlaying) { tick?.cancel(); tick = null }
        loadMetadata(target, id)
    }

    private fun loadMetadata(target: Player, id: QueueEntryId?) {
        if (metadataId == id) return
        metadataJob?.cancel()
        metadataId = id
        val media = target.currentMediaItem ?: return
        val uri = media.localConfiguration?.uri ?: return
        metadataJob = environment.scope.launch {
            val safe = PlaybackMetadata(environment.context).load(uri)
            if (player !== target || metadataId != id || target.currentMediaItem?.mediaId != id) return@launch
            val keep = if (oldArtworkId == null || oldArtworkId == id) -1
                else (0 until target.mediaItemCount).firstOrNull { target.getMediaItemAt(it).mediaId == oldArtworkId } ?: -1
            edit {
                if (keep >= 0) {
                    val old = target.getMediaItemAt(keep)
                    target.replaceMediaItem(keep, old.buildUpon().setMediaMetadata(MediaItem.EMPTY.mediaMetadata).build())
                }
                target.replaceMediaItem(target.currentMediaItemIndex, media.buildUpon().setMediaMetadata(safe).build())
            }
            oldArtworkId = id
        }
    }

    private fun checkpointFile(target: Player?): Job? {
        if (!loadedOnPlayer || handoff != null || target == null || target.playerError != null) return null
        return saveFile(target.currentMediaItem, target.currentPosition, fileDuration, completed = false)
    }

    private fun saveFile(media: MediaItem?, position: Long, duration: Long, completed: Boolean): Job? {
        val uri = media?.localConfiguration?.uri ?: return null
        if (!completed && position <= 0) return null
        val item = savedItem(uri)
        return environment.scope.launch {
            resumeWrites.withLock {
                val size = environment.sizeOf(item)
                if (completed) environment.resume.clear(item, size)
                else environment.resume.save(item, size, position, duration)
            }
        }
    }

    private inline fun edit(block: () -> Unit) {
        editingPlayer = true
        try { block() } finally { editingPlayer = false }
    }

    private fun snapshot(): QueueSnapshot = mutableState.value.let { QueueSnapshot(it.entries, it.currentId, it.positionMs) }

    private fun showDormant(snapshot: QueueSnapshot, playback: PlaybackState? = null) {
        mutableState.value = QueueState(snapshot.entries, snapshot.currentId, snapshot.positionMs,
            playback ?: if (snapshot.currentId == null) PlaybackState.Idle else PlaybackState.Ready,
            lastIssue = mutableState.value.lastIssue)
    }

    private fun updateDormant(snapshot: QueueSnapshot, playback: PlaybackState? = null) {
        showDormant(snapshot, playback)
        persist()
    }

    private fun persist() {
        val snapshot = snapshot()
        if (snapshot == lastSnapshot) return
        lastSnapshot = snapshot
        val expected = ++revision
        latestWrite = environment.scope.async {
            store.write(expected, snapshot).also { success ->
                if (revision == expected) {
                    if (!success) {
                        lastSnapshot = null
                        mutableState.value = mutableState.value.copy(lastIssue = QueueIssue(snapshot.currentId, QueueResult.STORAGE_FAILED))
                    } else if (mutableState.value.lastIssue?.reason == QueueResult.STORAGE_FAILED) {
                        mutableState.value = mutableState.value.copy(lastIssue = null)
                    }
                }
            }
        }
    }

    private fun entry(uri: Uri) = QueueEntry(UUID.randomUUID().toString(), uri)
    private fun mediaItem(entry: QueueEntry) = MediaItem.Builder().setMediaId(entry.id).setUri(entry.uri).build()
    private fun savedItem(uri: Uri) = ViewerItem(uri, false, "", isAudio = true, resumePolicy = ResumePolicy.SAVED)
    private fun audioIssue(target: Player): QueueResult? = when {
        target.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO) -> null
        target.currentTracks.containsType(C.TRACK_TYPE_AUDIO) -> QueueResult.UNSUPPORTED
        else -> QueueResult.NO_AUDIO
    }
    private fun queueFailure(error: PlaybackException): QueueResult = when (playbackFailure(error)) {
        PlaybackFailure.UNAVAILABLE -> QueueResult.UNAVAILABLE
        PlaybackFailure.UNSUPPORTED -> QueueResult.UNSUPPORTED
        PlaybackFailure.OTHER -> QueueResult.START_FAILED
    }

    companion object {
        fun get(context: Context): PlaybackQueue = PlaybackEnvironment.get(context).queue
        private val EMPTY_EVENTS = Player.Events(androidx.media3.common.FlagSet.Builder().build())
    }
}
