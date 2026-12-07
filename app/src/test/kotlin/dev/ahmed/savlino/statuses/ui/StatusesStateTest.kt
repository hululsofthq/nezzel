package dev.ahmed.savlino.statuses.ui

import dev.ahmed.savlino.statuses.FakeStatusLibrary
import dev.ahmed.savlino.statuses.FakeStatusLibrary.Companion.MAIN
import dev.ahmed.savlino.statuses.FakeStatusLibrary.Companion.SECOND
import dev.ahmed.savlino.statuses.FakeStatusLibrary.Companion.item
import dev.ahmed.savlino.statuses.FakeStatusLibrary.Companion.mixed
import dev.ahmed.savlino.statuses.FakeStatusLibrary.Companion.ready
import dev.ahmed.savlino.statuses.StatusAccess
import dev.ahmed.savlino.statuses.StatusGrantResult
import dev.ahmed.savlino.statuses.StatusItem
import dev.ahmed.savlino.statuses.StatusSaveResult
import dev.ahmed.savlino.statuses.counted
import dev.ahmed.savlino.usage.UsageKeys
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StatusesStateTest {
    private fun TestScope.loaded(library: FakeStatusLibrary) = StatusesState(library, this).also { it.refresh(); advanceUntilIdle() }

    @Test fun withoutLibraryNothingLoads() = runTest {
        val state = StatusesState(null, this)
        state.refresh(); advanceUntilIdle()
        assertNull(state.access)
        assertFalse(state.available)
    }

    @Test fun filtersShowOnlyWhenBothKindsExistAndFilterTheGrid() = runTest {
        val photos = loaded(FakeStatusLibrary(ready(listOf(item(1, false), item(2, false)))))
        assertFalse(photos.showFilters)
        photos.filter = StatusFilter.VIDEOS
        assertEquals("a filter that is not shown never hides items", 2, photos.visible.size)

        val state = loaded(FakeStatusLibrary(ready()))
        assertTrue(state.showFilters)
        state.filter = StatusFilter.VIDEOS
        assertTrue(state.visible.all { it.isVideo })
        state.filter = StatusFilter.PHOTOS
        assertTrue(state.visible.none { it.isVideo })
        state.filter = StatusFilter.ALL
        state.hideDone = true
        assertEquals(6, state.visible.size)
        assertEquals(3, state.newCount)
    }

    @Test fun oneAccountSkipsTheCardsAndSeveralOpenOnCards() = runTest {
        assertFalse(loaded(FakeStatusLibrary(ready())).showAccountList)
        val state = loaded(FakeStatusLibrary(ready(mixed(MAIN) + mixed(SECOND, offset = 10).take(5))))
        assertTrue(state.showAccountList)
        assertNull(state.selectedAccount)
        assertEquals(listOf(MAIN, SECOND), state.accounts.map { it.source })
        assertEquals(listOf(9, 5), state.accounts.map { it.total })
        assertEquals(listOf(3, 3), state.accounts.map { it.newCount })
        assertEquals(PREVIEW_COUNT, state.accounts[0].preview.size)
        assertTrue(state.accounts[1].preview.all { it.source == SECOND })
        state.open(SECOND)
        assertFalse(state.showAccountList)
        assertEquals(5, state.visible.size)
        assertTrue(state.visible.all { it.source == SECOND })
    }

    @Test fun backToCardsDropsTheSelectionAndAVanishedAccountFallsBack() = runTest {
        val library = FakeStatusLibrary(ready(mixed(MAIN) + mixed(SECOND, offset = 10)))
        val state = loaded(library)
        state.open(SECOND)
        state.filter = StatusFilter.VIDEOS
        state.toggle(state.visible.first())
        state.closeAccount()
        assertTrue(state.showAccountList)
        assertTrue(state.selection.isEmpty())
        state.open(MAIN)
        assertEquals(StatusFilter.ALL, state.filter)
        // The opened account's statuses all expired: the cards come back.
        library.access = ready(mixed(SECOND, offset = 10) + mixed(FakeStatusLibrary.THIRD, offset = 20))
        state.refresh(); advanceUntilIdle()
        assertTrue(state.showAccountList)
    }

    @Test fun pullDownRescansAndShowsStatusesWhatsAppAddedMeanwhile() = runTest {
        val library = FakeStatusLibrary(ready(mixed(MAIN)))
        val state = loaded(library)
        val before = state.visible.size
        library.access = ready(mixed(MAIN) + mixed(MAIN, offset = 10))
        state.pull()
        assertTrue(state.pulling)
        advanceUntilIdle()
        assertFalse(state.pulling)
        assertEquals(2, library.loads)
        assertTrue(state.visible.size > before)
    }

    @Test fun lostAccessClosesTheAccountSoARegrantOpensOnTheCards() = runTest {
        val library = FakeStatusLibrary(ready(mixed(MAIN) + mixed(SECOND, offset = 10)))
        val state = loaded(library)
        state.open(SECOND)
        library.access = StatusAccess.NeedsGrant(listOf(FakeStatusLibrary.APP))
        state.refresh(); advanceUntilIdle()
        assertNull(state.account)
        library.access = ready(mixed(MAIN) + mixed(SECOND, offset = 10))
        state.refresh(); advanceUntilIdle()
        assertTrue(state.showAccountList)
    }

    @Test fun aRestoredAccountStaysOpenWhileItsFolderExists() = runTest {
        val library = FakeStatusLibrary(ready(mixed(MAIN) + mixed(SECOND, offset = 10)))
        val state = StatusesState(library, this, SECOND).also { it.refresh(); advanceUntilIdle() }
        assertEquals(SECOND, state.selectedAccount)
        assertTrue(state.visible.all { it.source == SECOND })
        val gone = StatusesState(FakeStatusLibrary(ready(mixed(MAIN) + mixed(FakeStatusLibrary.THIRD, offset = 20))), this, SECOND)
            .also { it.refresh(); advanceUntilIdle() }
        assertNull(gone.account)
        assertTrue(gone.showAccountList)
    }

    @Test fun aPartlyFailedBatchKeepsTheFailedPickedAndSaysBothCounts() = runTest {
        val items = mixed()
        val library = FakeStatusLibrary(ready(items))
        library.results = { if (it == items[1]) StatusSaveResult.Gone else StatusSaveResult.Saved(android.net.Uri.parse("content://media/1")) }
        val state = loaded(library)
        state.toggle(items[0]); state.toggle(items[1]); state.toggle(items[2])
        assertTrue(state.selecting)
        state.preview = items[0]
        state.save(state.selectedItems)
        advanceUntilIdle()
        assertEquals(StatusEvent.Batch(saved = 2, notSaved = 1), state.events.first())
        assertEquals(listOf(items[0], items[1], items[2]), library.saved)
        assertEquals("the one that didn't save stays picked", setOf(items[1].uri), state.selection)
        assertTrue(state.selecting)
        assertFalse(state.saving)
        assertEquals("the preview stays open", items[0].uri, state.preview?.uri)
        assertTrue("the reload shows the saved mark", (state.access as StatusAccess.Ready).items.first { it.uri == items[0].uri }.saved)
    }

    @Test fun oneSavedFileCanBeOpenedAndAFullBatchClosesSelectMode() = runTest {
        val items = mixed()
        val library = FakeStatusLibrary(ready(items))
        val state = loaded(library)
        state.save(listOf(items[0])); advanceUntilIdle()
        assertTrue(state.events.first() is StatusEvent.Saved)
        state.toggle(items[1]); state.toggle(items[4])
        state.save(state.selectedItems); advanceUntilIdle()
        assertEquals(StatusEvent.Batch(saved = 2, notSaved = 0), state.events.first())
        assertFalse(state.selecting)
    }

    @Test fun savedAndQueuedStatusesAreNeverCopiedTwice() = runTest {
        val items = mixed()
        val library = FakeStatusLibrary(ready(items)).apply { hold = kotlinx.coroutines.CompletableDeferred() }
        val state = loaded(library)
        // items[3] is already saved; items[0] is tapped three times while the first copy waits.
        state.save(listOf(items[0], items[3]))
        state.save(listOf(items[0]))
        state.save(listOf(items[0], items[0], items[4]))
        advanceUntilIdle()
        assertEquals(setOf(items[0].uri, items[4].uri), state.pending)
        assertEquals(0 to 2, state.progress)
        library.hold!!.complete(Unit); advanceUntilIdle()
        assertEquals(listOf(items[0], items[4]), library.saved)
        state.save(listOf(items[0])); advanceUntilIdle()
        assertEquals("a saved status is skipped", 2, library.saved.size)
    }

    @Test fun copiesRunOneAtATime() = runTest {
        val items = mixed()
        val library = FakeStatusLibrary(ready(items))
        var running = 0; var most = 0
        library.gate = { running++; most = maxOf(most, running); kotlinx.coroutines.yield(); running-- }
        val state = loaded(library)
        state.save(listOf(items[0], items[1])); state.save(listOf(items[2])); state.save(listOf(items[4]))
        advanceUntilIdle()
        assertEquals(1, most)
        assertEquals(listOf(items[0], items[1], items[2], items[4]), library.saved)
    }

    @Test fun aStatusWithoutALastingMarkStillShowsSavedThisSession() = runTest {
        val items = mixed().mapIndexed { i, it -> if (i == 0) it.copy(sizeBytes = null) else it }
        val library = FakeStatusLibrary(ready(items)).apply { marks = false }
        val state = loaded(library)
        state.preview = items[0]
        state.save(listOf(items[0])); advanceUntilIdle()
        state.refresh(); advanceUntilIdle()
        assertTrue(state.visible.first { it.uri == items[0].uri }.saved)
        assertTrue(state.previewItems.first { it.uri == items[0].uri }.saved)
        state.save(listOf(items[0])); advanceUntilIdle()
        assertEquals(1, library.saved.size)
    }

    @Test fun aCopyDeletedAfterSavingShowsUnsavedOnTheNextRescan() = runTest {
        val items = mixed()
        val library = FakeStatusLibrary(ready(items))
        val state = loaded(library)
        state.openPreview(items[0])
        state.save(listOf(items[0])); advanceUntilIdle()
        assertTrue(state.visible.first { it.uri == items[0].uri }.saved)
        // The saved copy was deleted from Downloads: the library's next load no longer marks it.
        library.access = ready(items)
        state.refresh(); advanceUntilIdle()
        assertFalse(state.visible.first { it.uri == items[0].uri }.saved)
        assertFalse(state.previewItems.first { it.uri == items[0].uri }.saved)
        state.save(listOf(items[0])); advanceUntilIdle()
        assertEquals("it can be saved again", 2, library.saved.size)
    }

    @Test fun aRescanThatStartedBeforeASaveFinishedKeepsItSaved() = runTest {
        val items = mixed()
        val library = FakeStatusLibrary(ready(items))
        val state = loaded(library)
        val second = kotlinx.coroutines.CompletableDeferred<Unit>()
        library.gate = { if (it.uri == items[1].uri) second.await() }
        val load = kotlinx.coroutines.CompletableDeferred<Unit>().also { library.loadGate = it }
        state.refresh(); advanceUntilIdle()
        state.save(listOf(items[0], items[1])); advanceUntilIdle()
        load.complete(Unit); advanceUntilIdle()
        assertTrue("the older scan can't know about the save", state.visible.first { it.uri == items[0].uri }.saved)
        second.complete(Unit); advanceUntilIdle()
        assertTrue(state.visible.filter { it.uri in setOf(items[0].uri, items[1].uri) }.all { it.saved })
    }

    @Test fun lostAccessKeepsTheMarksOfThisVisit() = runTest {
        val items = mixed().mapIndexed { i, it -> if (i == 0) it.copy(lastModifiedMillis = null) else it }
        val library = FakeStatusLibrary(ready(items)).apply { marks = false }
        val state = loaded(library)
        state.save(listOf(items[0])); advanceUntilIdle()
        library.access = StatusAccess.NeedsGrant(listOf(FakeStatusLibrary.APP))
        state.refresh(); advanceUntilIdle()
        library.access = ready(items)
        state.refresh(); advanceUntilIdle()
        assertTrue(state.visible.first { it.uri == items[0].uri }.saved)
    }

    @Test fun selectAllTakesOnlyWhatIsShownAndAFilterChangeDropsTheRest() = runTest {
        val items = mixed(MAIN) + mixed(SECOND, offset = 9)
        val library = FakeStatusLibrary(ready(items))
        val state = loaded(library)
        state.open(MAIN)
        state.enterSelect()
        assertTrue(state.selecting)
        assertTrue(state.selection.isEmpty())
        state.selectAll()
        // This account, not saved: 6 of its 9.
        assertEquals(items.take(9).filter { !it.saved }.map { it.uri }.toSet(), state.selection)
        assertTrue(state.allSelected)
        state.filter = StatusFilter.PHOTOS
        assertEquals(listOf(items[1], items[6]).map { it.uri }.toSet(), state.selection)
        state.save(state.selectedItems); advanceUntilIdle()
        assertEquals(listOf(items[1], items[6]), library.saved)
        state.clearSelection()
        assertTrue(state.selection.isEmpty())
    }

    @Test fun savedOrSavingStatusesCanNotBePicked() = runTest {
        val items = mixed()
        val state = loaded(FakeStatusLibrary(ready(items)))
        state.toggle(items[3])
        assertTrue(state.selection.isEmpty())
    }

    @Test fun leavingTheTabKeepsConfirmedCopiesBusyUntilTheirResult() = runTest {
        val items = mixed()
        val library = FakeStatusLibrary(ready(items))
        val stop = kotlinx.coroutines.CompletableDeferred<Unit>()
        library.gate = { if (it == items[1]) stop.await() }
        val counts = mutableListOf<String>()
        val state = StatusesState(library.counted(counts::add), this).also { it.refresh(); advanceUntilIdle() }
        state.setActive(true)
        counts.clear()
        state.toggle(items[0]); state.toggle(items[1]); state.toggle(items[2])
        state.save(state.selectedItems); advanceUntilIdle()
        assertEquals("the first file counts the moment it is saved", listOf(UsageKeys.STATUSES_SAVED), counts)
        state.setActive(false); advanceUntilIdle()
        assertTrue(state.saving)
        assertTrue(dev.ahmed.savlino.statuses.StatusSaver.busy)
        assertFalse("leaving closes select mode", state.selecting)
        assertTrue(state.selection.isEmpty())
        assertEquals(listOf(items[0]), library.saved)
        stop.complete(Unit); advanceUntilIdle()
        assertEquals(items.take(3), library.saved)
        assertFalse(state.saving)
        assertFalse(dev.ahmed.savlino.statuses.StatusSaver.busy)
        assertEquals(List(3) { UsageKeys.STATUSES_SAVED }, counts)
        assertEquals(StatusEvent.Batch(3, 0), state.events.first())
    }

    @Test fun readyCountsOncePerVisitWhenSomethingIsLeftToSave() = runTest {
        val items = mixed()
        val library = FakeStatusLibrary(ready(items))
        val state = loaded(library)
        assertEquals("not shown yet", 0, library.readyShown)
        state.setActive(true)
        assertEquals(1, library.readyShown)
        state.refresh(); advanceUntilIdle()
        state.setActive(true)
        assertEquals("a rescan or a second shown signal is the same visit", 1, library.readyShown)
        state.setActive(false); state.setActive(true); advanceUntilIdle()
        assertEquals(2, library.readyShown)
        library.access = ready(items.map { it.copy(saved = true) })
        state.refresh(); advanceUntilIdle()
        state.setActive(false); state.setActive(true)
        assertEquals("nothing left to save", 2, library.readyShown)
    }

    @Test fun noSpaceWinsOverFailed() = runTest {
        val items = mixed()
        val library = FakeStatusLibrary(ready(items)).apply { results = { if (it == items[0]) StatusSaveResult.Failed else StatusSaveResult.NoSpace } }
        val state = loaded(library)
        state.save(items.take(2)); advanceUntilIdle()
        assertEquals(StatusEvent.NoSpace, state.events.first())
    }

    @Test fun wrongFolderAsksToReopenAndGrantLoadsTheGrid() = runTest {
        val library = FakeStatusLibrary(grant = StatusGrantResult.WrongFolder)
        val state = loaded(library)
        assertTrue(state.access is StatusAccess.NeedsGrant)
        state.picked(android.net.Uri.parse("content://tree/wrong")); advanceUntilIdle()
        assertTrue(state.wrongFolder)
        assertEquals(StatusEvent.ReopenPicker, state.events.first())
        library.grant = StatusGrantResult.Granted
        library.afterGrant = ready()
        state.picked(android.net.Uri.parse("content://tree/right")); advanceUntilIdle()
        assertFalse(state.wrongFolder)
        assertTrue(state.access is StatusAccess.Ready)
    }

    @Test fun selectionsOfVanishedStatusesAreDroppedOnReload() = runTest {
        val items = mixed()
        val library = FakeStatusLibrary(ready(items))
        val state = loaded(library)
        state.toggle(items[0]); state.toggle(items[4])
        state.preview = items[4]
        library.access = ready(items.drop(1).filter { it != items[4] })
        state.refresh(); advanceUntilIdle()
        assertTrue(state.selection.isEmpty())
        assertNull(state.preview)
    }

    @Test fun aRestoredHostReopensTheAccountFilterAndHideSaved() = runTest {
        val handle = androidx.lifecycle.SavedStateHandle(mapOf("statuses" to androidx.core.os.bundleOf(
            "account" to "2/${SECOND.packageName}", "filter" to "VIDEOS", "hideDone" to true)))
        val state = StatusesHost(handle).state(null)
        assertEquals(SECOND, state.account)
        assertEquals(StatusFilter.VIDEOS, state.filter)
        assertTrue(state.hideDone)
    }

    @Test fun partialBatchSaysStorageIsFull() = runTest {
        val items = mixed().take(3)
        val library = FakeStatusLibrary(ready(items)).apply {
            results = { if (it == items[2]) StatusSaveResult.NoSpace else StatusSaveResult.Saved(android.net.Uri.parse("content://media/1")) }
        }
        val state = loaded(library)
        state.save(items); advanceUntilIdle()
        assertEquals(StatusEvent.Batch(saved = 2, notSaved = 1, noSpace = true), state.events.first())
    }

    // Sections, the new line and section select-all (owner 2026-12-06: hundreds of statuses a day).

    private fun at(n: Int, iso: String, saved: Boolean = false) =
        item(n, false, saved = saved).copy(lastModifiedMillis = java.time.Instant.parse(iso).toEpochMilli())

    @Test fun todayGoesByHourAndOlderByDayInThePhonesZone() {
        val zone = java.time.ZoneId.of("Africa/Nouakchott") // UTC+0
        val now = java.time.Instant.parse("2026-12-06T15:30:00Z").toEpochMilli()
        val items = listOf(at(1, "2026-12-07T01:00:00Z"), at(2, "2026-12-06T14:59:59Z"), at(3, "2026-12-06T14:00:00Z"),
            at(4, "2026-12-06T13:59:59Z"), at(5, "2026-12-06T00:00:00Z"), at(6, "2026-12-05T23:59:59Z"),
            at(7, "2026-12-04T10:00:00Z"), item(8, false).copy(lastModifiedMillis = null))
        val sections = statusSections(items, now, zone)
        // 14:00 and 13:00 are neighbours with few statuses: one block; 23:00 and 0:00 are too far from them.
        assertEquals(listOf(SectionTime.TodayHours(23, 24), SectionTime.TodayHours(13, 15), SectionTime.TodayHours(0, 1),
            SectionTime.Day(java.time.LocalDate.of(2026, 12, 5), yesterday = true),
            SectionTime.Day(java.time.LocalDate.of(2026, 12, 4), yesterday = false), SectionTime.Unknown), sections.map { it.time })
        assertEquals(listOf(1, 3, 1, 1, 1, 1), sections.map { it.items.size })
        assertEquals("every status lands in exactly one section", items, sections.flatMap { it.items })

        // The same instants seen from UTC+1 move across midnight: 23:59:59 yesterday becomes 00:59:59 today.
        val paris = statusSections(items, now, java.time.ZoneId.of("Europe/Paris"))
        assertEquals(SectionTime.TodayHours(0, 2), paris.first { it.items.any { item -> item.uri == items[5].uri } }.time)
        assertEquals(SectionTime.TodayHours(0, 2), paris.first { it.items.any { item -> item.uri == items[4].uri } }.time)
    }

    @Test fun todaysHoursMergeIntoBlocksUntilNineStatusesOrThreeHours() {
        val zone = java.time.ZoneId.of("UTC")
        val now = java.time.Instant.parse("2026-12-06T23:30:00Z").toEpochMilli()
        var n = 0
        fun hour(h: Int, count: Int) = List(count) { at(++n, "2026-12-06T%02d:%02d:00Z".format(h, 59 - it % 60)) }
        fun shape(items: List<StatusItem>) = statusSections(items, now, zone).map { it.time to it.items.size }
        fun hours(from: Int, until: Int) = SectionTime.TodayHours(from, until)
        assertEquals("quiet hours: three to a block", listOf(hours(19, 22) to 6, hours(16, 19) to 6),
            shape(hour(21, 2) + hour(20, 2) + hour(19, 2) + hour(18, 2) + hour(17, 2) + hour(16, 2)))
        assertEquals("a block closes once it holds nine", listOf(hours(20, 22) to 10, hours(19, 20) to 3),
            shape(hour(21, 5) + hour(20, 5) + hour(19, 3)))
        assertEquals("an empty hour still counts toward the span", listOf(hours(20, 22) to 2, hours(17, 18) to 1),
            shape(hour(21, 1) + hour(20, 1) + hour(17, 1)))
        assertEquals("a busy hour stands alone", listOf(hours(21, 22) to 1, hours(20, 21) to 31, hours(18, 20) to 2),
            shape(hour(21, 1) + hour(20, 31) + hour(19, 1) + hour(18, 1)))
        val older = listOf(at(90, "2026-12-05T10:00:00Z"), at(91, "2026-12-04T10:00:00Z"))
        assertEquals("older days stay one section each", listOf(hours(21, 22) to 1,
            SectionTime.Day(java.time.LocalDate.of(2026, 12, 5), yesterday = true) to 1,
            SectionTime.Day(java.time.LocalDate.of(2026, 12, 4), yesterday = false) to 1), shape(hour(21, 1) + older))
    }

    @Test fun hoursOutOfOrderNeverMakeAnInvertedBlock() {
        val zone = java.time.ZoneId.of("UTC")
        val now = java.time.Instant.parse("2026-12-06T20:00:00Z").toEpochMilli()
        val sections = statusSections(listOf(at(1, "2026-12-06T15:10:00Z"), at(2, "2026-12-06T17:10:00Z")), now, zone)
        assertTrue(sections.map { it.time }.filterIsInstance<SectionTime.TodayHours>().all { it.from < it.until })
    }

    @Test fun nextUnsavedWrapsAndSkipsSavedAndPending() {
        val items = listOf(item(1, false, saved = true), item(2, false), item(3, false, saved = true), item(4, false))
        assertEquals(items[1], nextUnsaved(items, items[0].uri, emptySet()))
        assertEquals(items[3], nextUnsaved(items, items[0].uri, setOf(items[1].uri)))
        assertEquals("wraps past the end", items[1], nextUnsaved(items, items[3].uri, emptySet()))
        assertNull(nextUnsaved(items, items[0].uri, setOf(items[1].uri, items[3].uri)))
    }

    @Test fun fastScrollerThumbAndDragShareOneMapping() {
        val total = 400; val visible = 12
        for (first in listOf(0, 1, 97, 200, 387)) {
            val fraction = fastScrollFraction(first, total, visible)
            assertEquals("a thumb at row $first drags back to row $first", first.coerceAtMost(total - visible),
                fastScrollIndex(fraction, total, visible))
        }
        assertEquals(0, fastScrollIndex(0f, total, visible))
        assertEquals("the bottom of the track is the last row, whatever headers do to the visible count", total - 1, fastScrollIndex(1f, total, visible))
        assertEquals(0, fastScrollIndex(.5f, 10, 12))
        assertEquals(0f, fastScrollFraction(3, 10, 12))
        val sections = statusSections(listOf(at(1, "2026-12-06T15:10:00Z"), at(2, "2026-12-05T15:00:00Z")),
            java.time.Instant.parse("2026-12-06T15:30:00Z").toEpochMilli(), java.time.ZoneId.of("UTC"))
        val entries = gridEntries(sections, java.time.Instant.parse("2026-12-05T15:00:00Z").toEpochMilli())
        assertEquals("the line takes the section under it", sections[1], entrySection(entries, entries.indexOf(GridEntry.SeenBefore)))
    }

    @Test fun seenLineSitsWhereTheNewOnesEnd() {
        val zone = java.time.ZoneId.of("UTC")
        val now = java.time.Instant.parse("2026-12-06T15:30:00Z").toEpochMilli()
        val items = listOf(at(1, "2026-12-06T15:10:00Z"), at(2, "2026-12-06T15:00:00Z"), at(3, "2026-12-06T11:30:00Z"),
            at(4, "2026-12-06T11:10:00Z"))
        val sections = statusSections(items, now, zone)
        val mark = java.time.Instant.parse("2026-12-06T11:30:00Z").toEpochMilli()
        fun shape(entries: List<GridEntry>) = entries.map { when (it) { is GridEntry.Header -> "H"; GridEntry.SeenBefore -> "|"; is GridEntry.Status -> "s" } }
        assertEquals("a section that starts at the line gets it above its header", listOf("H", "s", "s", "|", "H", "s", "s"), shape(gridEntries(sections, mark)))
        assertEquals(listOf("H", "s", "|", "s", "H", "s", "s"), shape(gridEntries(sections, java.time.Instant.parse("2026-12-06T15:05:00Z").toEpochMilli())))
        assertEquals("no mark yet: no line", listOf("H", "s", "s", "H", "s", "s"), shape(gridEntries(sections, null)))
        assertNull("all new: no line", newBoundary(items, 0L))
        assertNull("none new: no line", newBoundary(items, Long.MAX_VALUE))
    }

    @Test fun newMeansNewerThanWhatAnEarlierVisitShowed() = runTest {
        val visits = MemoryStatusVisits()
        val library = FakeStatusLibrary(ready(listOf(item(2, false), item(3, true))))
        val state = StatusesState(library, this, visits = visits)
        state.setActive(true); state.refresh(); advanceUntilIdle()
        assertEquals("a first visit marks nothing new", 0, state.newCount)
        assertNull("the mark moves only when the visit ends", visits.seen[MAIN])

        state.setActive(false)
        assertEquals(item(2, false).lastModifiedMillis, visits.seen[MAIN])
        library.access = ready(listOf(item(0, true), item(1, false), item(2, false), item(3, true)))
        state.setActive(true); state.refresh(); advanceUntilIdle()
        assertEquals(2, state.newCount)
        assertEquals(2, newBoundary(state.visible, state.seenMark))
        state.refresh(); advanceUntilIdle()
        assertEquals("a rescan in the same visit keeps them new", 2, state.newCount)

        state.selectNew()
        assertTrue(state.selecting)
        assertEquals("Select new picks the new ones that still need saving", setOf(item(0, true).uri, item(1, false).uri), state.selection)
        state.exitSelect()
        state.setActive(false); state.setActive(true)
        assertEquals("the next visit clears them", 0, state.newCount)
    }

    @Test fun aRescanWhileTheTabIsHiddenMarksNothingSeen() = runTest {
        val visits = MemoryStatusVisits().apply { seen[MAIN] = item(3, false).lastModifiedMillis!! }
        val state = StatusesState(FakeStatusLibrary(ready(listOf(item(1, false), item(5, false)))), this, visits = visits)
        state.refresh(); advanceUntilIdle()
        assertEquals(item(3, false).lastModifiedMillis, visits.seen[MAIN])
    }

    @Test fun onlyTheAccountOnScreenCountsAsSeen() = runTest {
        val visits = MemoryStatusVisits()
        val library = FakeStatusLibrary(ready(mixed(MAIN) + mixed(SECOND, offset = 10)))
        val state = StatusesState(library, this, visits = visits)
        state.setActive(true); state.refresh(); advanceUntilIdle()
        state.setActive(false)
        assertTrue("the account list shows no statuses, so nothing is seen", visits.seen.isEmpty())

        state.setActive(true)
        state.open(SECOND)
        state.setActive(false)
        assertEquals(setOf(SECOND), visits.seen.keys)
        assertNull(visits.seenUpTo(MAIN))
    }

    @Test fun selectNewMatchesTheNewCountUnderAFilter() = runTest {
        val visits = MemoryStatusVisits().apply { seen[MAIN] = 0L }
        val state = StatusesState(FakeStatusLibrary(ready()), this, visits = visits)
        state.setActive(true); state.refresh(); advanceUntilIdle()
        state.filter = StatusFilter.PHOTOS
        assertTrue(state.newCount > 0)
        state.selectNew()
        assertEquals(state.newCount, state.selection.size)
        state.filter = StatusFilter.VIDEOS
        state.exitSelect(); state.selectNew()
        assertEquals(state.newCount, state.selection.size)
    }

    @Test fun refreshLeavesSelectModeWhenThereIsNothingToSelect() = runTest {
        val library = FakeStatusLibrary(ready())
        val state = loaded(library)
        state.enterSelect(); state.toggle(state.visible.first { !it.saved })
        library.access = ready(emptyList())
        state.refresh(); advanceUntilIdle()
        assertFalse(state.selecting)
        assertTrue(state.selection.isEmpty())
    }

    @Test fun countNoteShowsUntilRead() = runTest {
        val visits = MemoryStatusVisits()
        val state = StatusesState(FakeStatusLibrary(ready()), this, visits = visits).also { it.refresh(); advanceUntilIdle() }
        assertTrue(state.showCountNote)
        state.dismissCountNote()
        assertFalse(state.showCountNote)
        assertTrue(visits.noteDismissed)
        assertFalse(StatusesState(FakeStatusLibrary(ready()), this, visits = visits).also { it.refresh(); advanceUntilIdle() }.showCountNote)
    }

    private val videos = listOf(1, 2, 3, 4, 5, 6).map { item(it, true) } + item(7, false)

    @Test fun lengthAndSoundFiltersShowOnlyWhatIsKnown() {
        val video = item(1, true)
        val photo = item(2, false)
        val cases = listOf(
            Triple(VideoFilter.SHORT, VideoFacts(29_999, false), true), Triple(VideoFilter.SHORT, VideoFacts(30_000, true), false),
            Triple(VideoFilter.LONG, VideoFacts(30_000, false), true), Triple(VideoFilter.LONG, VideoFacts(29_999, true), false),
            Triple(VideoFilter.SOUND, VideoFacts(5_000, true), true), Triple(VideoFilter.SOUND, VideoFacts(5_000, false), false),
            Triple(VideoFilter.SHORT, VideoFacts(null, true), false), Triple(VideoFilter.SOUND, VideoFacts(5_000, null), false),
            Triple(VideoFilter.LONG, null, false), Triple(VideoFilter.ANY, null, true))
        for ((filter, facts, shown) in cases) assertEquals("$filter $facts", shown, filter.matches(video, facts))
        assertFalse("a photo is never a short video", VideoFilter.SHORT.matches(photo, VideoFacts(1_000, true)))
    }

    @Test fun longestAndBiggestPutUnknownLastAndKeepNewestFirstOnTies() {
        val a = item(1, true); val b = item(2, true); val c = item(3, true); val photo = item(4, false); val d = item(5, true)
        val facts = mapOf(a.uri to VideoFacts(10_000, true), b.uri to VideoFacts(40_000, true), c.uri to VideoFacts(10_000, false),
            d.uri to VideoFacts(null, null))
        assertEquals(listOf(b, a, c, photo, d), sortStatuses(listOf(a, b, c, photo, d), StatusSort.LONGEST) { facts[it.uri] })
        val small = item(6, false).copy(sizeBytes = 10); val same = item(7, false).copy(sizeBytes = 10)
        val unknown = item(8, true).copy(sizeBytes = null); val big = item(9, true).copy(sizeBytes = 99_000_000)
        assertEquals(listOf(big, small, same, unknown), sortStatuses(listOf(small, unknown, same, big), StatusSort.BIGGEST) { null })
        assertEquals(listOf(small, unknown), sortStatuses(listOf(small, unknown), StatusSort.NEWEST) { null })
    }

    @Test fun factsAreReadTwoAtATimeForTheShownAccountAndCachedOnesSkipTheFile() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val reader = FakeStatusFacts(cache = mapOf(1 to VideoFacts(5_000, true)), unknown = setOf(6), gate = { gate.await() })
        val state = StatusesState(FakeStatusLibrary(ready(videos)), this, factsReader = reader)
        state.setActive(true)
        state.refresh(); advanceUntilIdle()
        assertEquals(2, reader.mostAtOnce)
        assertEquals(setOf(videos[0].uri), state.facts.keys)
        state.filter = StatusFilter.VIDEOS
        state.videoFilter = VideoFilter.LONG
        assertTrue("a length view says it is still checking", state.checkingFacts)
        assertTrue(state.visible.isEmpty())
        gate.complete(Unit); advanceUntilIdle()
        assertFalse(state.checkingFacts)
        assertEquals("the cached one is never opened", listOf(2, 3, 4, 5, 6), reader.reads.sorted())
        assertEquals("unreadable stays out of a length view", listOf(2, 4), state.visible.map { it.uri.lastPathSegment!!.substringAfterLast('-').toInt() })
        state.videoFilter = VideoFilter.SHORT
        assertEquals(listOf(1, 3, 5), state.visible.map { it.uri.lastPathSegment!!.substringAfterLast('-').toInt() })
        state.videoFilter = VideoFilter.SOUND
        assertEquals(listOf(1, 2, 4, 5), state.visible.map { it.uri.lastPathSegment!!.substringAfterLast('-').toInt() })
        state.filter = StatusFilter.ALL
        assertEquals("refinements live under Videos only", 7, state.visible.size)
        assertEquals(1, reader.flushes)
        state.refresh(); advanceUntilIdle()
        assertEquals("nothing is read twice", 5, reader.reads.size)
    }

    @Test fun aFileThatChangedSizeOrTimeIsReadAgain() = runTest {
        val library = FakeStatusLibrary(ready(videos))
        val reader = FakeStatusFacts()
        val state = StatusesState(library, this, factsReader = reader)
        state.setActive(true); state.refresh(); advanceUntilIdle()
        assertEquals(6, reader.reads.size)
        library.access = ready(videos.map { if (it.uri == videos[1].uri) it.copy(sizeBytes = it.sizeBytes!! + 1) else it })
        state.refresh(); advanceUntilIdle()
        assertEquals("only the changed file is opened again", listOf(2), reader.reads.drop(6))
        state.refresh(); advanceUntilIdle()
        assertEquals(7, reader.reads.size)
    }

    @Test fun aReadOvertakenByARescanPublishesNothing() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        // Reports the size it was read under as the length, and finishes even when cancelled (as a stuck file read would).
        val reader = object : StatusFactsReader {
            override suspend fun cached(items: List<StatusItem>) = emptyMap<android.net.Uri, VideoFacts>()
            override suspend fun read(item: StatusItem): VideoFacts {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { gate.await() }
                return VideoFacts(item.sizeBytes, true)
            }
        }
        val library = FakeStatusLibrary(ready(videos))
        val state = StatusesState(library, this, factsReader = reader)
        state.setActive(true); state.refresh(); advanceUntilIdle()
        val changed = videos.map { it.copy(sizeBytes = it.sizeBytes!! + 5) }
        library.access = ready(changed)
        state.refresh(); advanceUntilIdle()
        gate.complete(Unit); advanceUntilIdle()
        assertEquals(changed.filter { it.isVideo }.associate { it.uri to it.sizeBytes }, state.facts.mapValues { it.value.durationMillis })
    }

    @Test fun aHiddenTabReadsNoFiles() = runTest {
        val reader = FakeStatusFacts()
        val state = StatusesState(FakeStatusLibrary(ready(videos)), this, factsReader = reader)
        state.refresh(); advanceUntilIdle()
        assertTrue(reader.reads.isEmpty())
    }

    @Test fun longestSortsTheShownStatusesAndSelectAllStillCoversThem() = runTest {
        val state = StatusesState(FakeStatusLibrary(ready(videos)), this, factsReader = FakeStatusFacts())
        state.setActive(true); state.refresh(); advanceUntilIdle()
        state.sort = StatusSort.LONGEST
        assertEquals(listOf(6, 4, 2, 5, 3, 1, 7), state.visible.map { it.uri.lastPathSegment!!.substringAfterLast('-').toInt() })
        state.sort = StatusSort.BIGGEST
        assertEquals(7, state.visible.first().uri.lastPathSegment!!.substringAfterLast('-').toInt())
        state.selectAll()
        assertEquals(7, state.selection.size)
    }

    @Test fun openedAndSavedStatusesAreDoneAndHideDoneHidesBoth() = runTest {
        val library = object : dev.ahmed.savlino.statuses.StatusLibrary by FakeStatusLibrary(ready()) {
            val done = mutableListOf<StatusItem>()
            override fun markDone(item: StatusItem) { done += item }
        }
        val state = StatusesState(library, this)
        state.refresh(); advanceUntilIdle()
        assertEquals("saved counts as done", 3, state.visible.count { it.done })
        assertTrue(state.showHideDone)
        val opened = state.visible.first { !it.saved }
        state.markDone(opened)
        state.markDone(opened)
        assertEquals("marked once", listOf(opened), library.done)
        assertTrue(state.visible.first { it.uri == opened.uri }.done)
        state.hideDone = true
        assertEquals(5, state.visible.size)
        assertTrue(state.visible.none { it.done })
    }

    @Test fun aRestoredHostKeepsTheVideoFilterAndSort() = runTest {
        val handle = androidx.lifecycle.SavedStateHandle(mapOf("statuses" to androidx.core.os.bundleOf(
            "videoFilter" to "SOUND", "sort" to "LONGEST")))
        val state = StatusesHost(handle).state(null)
        assertEquals(VideoFilter.SOUND, state.videoFilter)
        assertEquals(StatusSort.LONGEST, state.sort)
    }

    @Test fun aStackFoundMidSelectionDropsTheHiddenCopyAndARescanLetsThePassFinish() = runTest {
        val items = mixed()
        val library = FakeStatusLibrary(ready(items))
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var passes = 0
        val finder = object : StatusDuplicateFinder {
            override suspend fun groups(items: List<dev.ahmed.savlino.statuses.StatusItem>): List<List<android.net.Uri>> {
                passes++; gate.await(); return listOf(listOf(items[4].uri, items[7].uri))
            }
        }
        val state = StatusesState(library, this, duplicates = finder)
        state.refresh(); advanceUntilIdle()
        state.toggle(state.visible.first { it.uri == items[7].uri })
        // Same files again (a save's closing rescan): the running pass is not thrown away.
        state.refresh(); advanceUntilIdle()
        assertEquals(1, passes)
        gate.complete(Unit); advanceUntilIdle()
        assertFalse("the copy went under its cover", items[7].uri in state.selection)
        assertTrue(state.selectedItems.isEmpty())
    }

    @Test fun theNewChipCountsNewCopiesUnderASavedCover() = runTest {
        val cover = item(1, false, saved = true)
        val copy = item(2, false, new = true)
        val state = StatusesState(FakeStatusLibrary(ready(listOf(cover, copy, item(3, true, new = true)))), this,
            duplicates = fixedDuplicates(listOf(listOf(cover.uri, copy.uri))))
        state.refresh(); advanceUntilIdle()
        assertEquals(2, state.counts.new)
        assertEquals(state.accounts.single().newCount, state.counts.new)
    }

    @Test fun aStackShowsItsCoverCountsEveryCopyAndSavesOnlyTheCover() = runTest {
        val items = mixed()
        val library = FakeStatusLibrary(ready(items))
        val state = StatusesState(library, this, duplicates = fixedDuplicates(listOf(listOf(items[4].uri, items[7].uri))))
        state.refresh(); advanceUntilIdle()
        assertEquals(8, state.visible.size)
        assertFalse(state.visible.any { it.uri == items[7].uri })
        assertEquals(2, state.weight(items[4].uri))
        assertEquals("chips count statuses, not tiles", FilterCounts(all = 9, photos = 4, videos = 5, new = 3), state.counts)
        state.openPreview(state.visible.first { it.uri == items[4].uri })
        val pages = state.previewItems.map { it.uri }
        assertEquals("the copy follows its cover in the viewer", pages.indexOf(items[4].uri) + 1, pages.indexOf(items[7].uri))
        state.closePreview()
        state.selectAll()
        assertTrue(items[4].uri in state.selection)
        assertFalse(items[7].uri in state.selection)
        // The cover expires: the copy stands on its own again.
        library.access = ready(items.filter { it.uri != items[4].uri })
        state.refresh(); advanceUntilIdle()
        assertTrue(state.visible.any { it.uri == items[7].uri })
        assertEquals(1, state.weight(items[7].uri))
    }

    @Test fun keptStatusStaysSavedAfterRescanAndLiveSavedStatusCarriesItsMarkWhenKept() = kotlinx.coroutines.runBlocking {
        val live = item(1, false)
        val keptOfLive = live.copy(uri = android.net.Uri.parse("file:///kept/live-1.jpg"), archived = true)
        val keptOnly = item(2, true).copy(uri = android.net.Uri.parse("file:///kept/only-2.mp4"), archived = true)
        val base = FakeStatusLibrary(ready(listOf(live)))
        val markedKept = java.util.concurrent.CopyOnWriteArraySet<android.net.Uri>()
        val carried = java.util.concurrent.CopyOnWriteArraySet<android.net.Uri>()
        val library = object : dev.ahmed.savlino.statuses.StatusLibrary by base {
            override suspend fun saveOne(item: StatusItem): StatusSaveResult = base.saveOne(item).also {
                if (it is StatusSaveResult.Saved && item.archived) markedKept += item.uri
            }
            override suspend fun applySavedMarks(items: List<StatusItem>): List<StatusItem> =
                items.map { if (it.uri in markedKept) it.copy(saved = true) else it }
            override suspend fun carrySavedMark(liveItem: StatusItem) {
                if (liveItem.uri == live.uri) { carried += liveItem.uri; markedKept += keptOfLive.uri }
            }
        }
        var goneList = listOf(keptOnly)
        val archive = object : KeptStatuses {
            override val on = true
            override suspend fun copy(items: List<StatusItem>) = items.size
            override fun gone(liveItems: List<StatusItem>) = goneList
            override fun isArchived(liveItem: StatusItem) = liveItem.uri == live.uri
        }
        val job = kotlinx.coroutines.SupervisorJob()
        val scope = kotlinx.coroutines.CoroutineScope(coroutineContext + job)
        suspend fun waitFor(check: () -> Boolean) {
            kotlinx.coroutines.withTimeout(5_000) { while (!check()) kotlinx.coroutines.delay(5) }
        }
        try {
            val state = StatusesState(library, scope, archive = archive)
            state.refresh()
            waitFor { base.loads >= 1 && state.visible.any { it.uri == keptOnly.uri } }
            assertFalse(state.visible.first { it.uri == keptOnly.uri }.saved)

            // Saving a kept status survives finishRun() -> refresh() -> withKept().
            state.save(listOf(keptOnly))
            waitFor { !state.saving && base.loads >= 2 && state.visible.firstOrNull { it.uri == keptOnly.uri }?.saved == true }
            assertTrue(state.visible.first { it.uri == keptOnly.uri }.saved)

            // Saving a live status carries its mark onto the archived twin before WhatsApp removes the live copy.
            state.save(listOf(live))
            waitFor { !state.saving && base.loads >= 3 && live.uri in carried }
            base.access = ready(emptyList())
            goneList = listOf(keptOfLive, keptOnly)
            state.refresh()
            waitFor { base.loads >= 4 && state.visible.none { it.uri == live.uri } && state.visible.any { it.uri == keptOfLive.uri } }
            assertTrue(state.visible.first { it.uri == keptOfLive.uri }.saved)
            assertTrue(state.visible.first { it.uri == keptOnly.uri }.saved)
        } finally {
            job.cancel()
        }
    }
}
