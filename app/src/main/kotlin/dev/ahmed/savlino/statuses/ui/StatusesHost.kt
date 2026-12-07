package dev.ahmed.savlino.statuses.ui

import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ahmed.savlino.statuses.StatusLibrary
import dev.ahmed.savlino.statuses.StatusSource

/**
 * Keeps the tab's state, and the copies it runs, through a rotation. The opened account, filters, sort and hide-done also
 * survive process death; the first load drops an account whose folder is gone.
 */
class StatusesHost(handle: SavedStateHandle) : ViewModel() {
    private val restored = handle.get<Bundle>(KEY)
    private var state: StatusesState? = null

    init {
        handle.setSavedStateProvider(KEY) {
            Bundle().apply {
                state?.let {
                    putString(ACCOUNT, it.account?.let { source -> "${source.accountIndex}/${source.packageName}" })
                    putString(FILTER, it.filter.name)
                    putString(VIDEO_FILTER, it.videoFilter.name)
                    putString(SORT, it.sort.name)
                    putBoolean(HIDE_DONE, it.hideDone)
                }
            }
        }
    }

    fun state(library: StatusLibrary?, visits: StatusVisits? = null, facts: StatusFactsReader? = null,
              duplicates: StatusDuplicateFinder? = null, archive: KeptStatuses? = null): StatusesState = state ?: run {
        val opened = restored?.getString(ACCOUNT)?.split('/', limit = 2)?.let { (index, pkg) ->
            index.toIntOrNull()?.let { StatusSource(pkg, it) }
        }
        StatusesState(library, viewModelScope, opened, visits, facts, duplicates, archive).apply {
            restored?.getString(FILTER)?.let { name -> StatusFilter.entries.firstOrNull { it.name == name } }?.let { filter = it }
            restored?.getString(VIDEO_FILTER)?.let { name -> VideoFilter.entries.firstOrNull { it.name == name } }?.let { videoFilter = it }
            restored?.getString(SORT)?.let { name -> StatusSort.entries.firstOrNull { it.name == name } }?.let { sort = it }
            hideDone = restored?.getBoolean(HIDE_DONE) ?: false
        }.also { state = it }
    }

    private companion object {
        const val KEY = "statuses"
        const val ACCOUNT = "account"
        const val FILTER = "filter"
        const val VIDEO_FILTER = "videoFilter"
        const val SORT = "sort"
        const val HIDE_DONE = "hideDone"
    }
}

@Composable
fun rememberStatusesState(library: StatusLibrary?): StatusesState {
    val host = viewModel<StatusesHost>()
    val context = androidx.compose.ui.platform.LocalContext.current
    val facts = LocalStatusFacts.current
    val duplicates = LocalStatusDuplicates.current
    val kept = LocalKeptStatuses.current
    return remember(host, library) {
        host.state(library, library?.let { dev.ahmed.savlino.locale.AppPreferences(context).statusVisits },
            library?.let { facts ?: SystemStatusFacts(context) }, library?.let { duplicates ?: SystemStatusDuplicates(context) },
            library?.let { kept ?: (context.applicationContext as? dev.ahmed.savlino.jobs.NezzelApplication)?.statusArchive })
    }
}
