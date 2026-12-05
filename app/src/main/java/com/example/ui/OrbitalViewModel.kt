package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.CelesTrakRepository
import com.example.data.WikidataRepository
import com.example.model.LiveSatelliteState
import com.example.model.OrbitTrack
import com.example.model.SatelliteRecord
import com.example.model.Sgp4FeedSnapshot
import com.example.model.SpaceAgency
import com.example.model.WikidataMissionInfo
import com.example.orbital.Sgp4Propagator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class OrbitalUiState(
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val errorMessage: String? = null,
    val utcClockText: String = "",
    val lastCatalogUpdateText: String = "",
    val activeAgencies: Set<SpaceAgency> = SpaceAgency.entries.toSet(),
    val institutionalOnly: Boolean = true,
    val searchQuery: String = "",
    val searchResults: List<SatelliteRecord> = emptyList(),
    val agencyCounts: Map<SpaceAgency, Int> = emptyMap(),
    val visibleSatellites: List<LiveSatelliteState> = emptyList(),
    val sgp4FeedSnapshot: Sgp4FeedSnapshot? = null,
    val selectedSatellite: LiveSatelliteState? = null,
    val selectedOrbitTrack: OrbitTrack? = null,
    val followSatellite: Boolean = false,
    val flyToNonce: Int = 0,
    val resetViewNonce: Int = 0,
    val wikidataInfo: WikidataMissionInfo? = null,
    val isWikidataLoading: Boolean = false,
    val isDetailOpen: Boolean = false,
)

class OrbitalViewModel(application: Application) : AndroidViewModel(application) {

    private val celestrakRepo = CelesTrakRepository(application.applicationContext)
    private val wikidataRepo = WikidataRepository()

    private val _uiState = MutableStateFlow(OrbitalUiState(utcClockText = formatUtcNow()))
    val uiState: StateFlow<OrbitalUiState> = _uiState.asStateFlow()

    private var allRecords: List<SatelliteRecord> = emptyList()
    private var satRecMap: Map<Int, Sgp4Propagator.SatRec> = emptyMap()
    private var propagationJob: Job? = null
    private var lastOrbitComputedForId: Int? = null
    private var lastOrbitComputedTimeMs: Long = 0L

    init {
        startClockAndPropagationLoop()
        loadCatalog(forceRefresh = false)
    }

    fun loadCatalog(forceRefresh: Boolean) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = allRecords.isEmpty(),
                    isRefreshing = allRecords.isNotEmpty(),
                    errorMessage = null,
                )
            }

            runCatching {
                celestrakRepo.loadActiveCatalog(
                    forceRefresh = forceRefresh,
                    onPartialCatalog = { partialList ->
                        applyCatalogSnapshot(partialList, System.currentTimeMillis(), isPartial = true)
                    },
                )
            }.onSuccess { result ->
                applyCatalogSnapshot(result.satellites, result.lastUpdatedMillis, isPartial = false)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        errorMessage = if (allRecords.isEmpty()) {
                            err.localizedMessage ?: "Error de conexión con CelesTrak"
                        } else null,
                    )
                }
            }
        }
    }

    private suspend fun applyCatalogSnapshot(
        records: List<SatelliteRecord>,
        updatedMillis: Long,
        isPartial: Boolean,
    ) {
        val compiledRecs = withContext(Dispatchers.Default) {
            records.associate { rec -> rec.noradId to Sgp4Propagator.initSatRec(rec) }
        }
        allRecords = records
        satRecMap = compiledRecs

        val fmt = SimpleDateFormat("HH:mm 'UTC'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val updateLabel = fmt.format(Date(updatedMillis))

        _uiState.update { state ->
            state.copy(
                isLoading = false,
                isRefreshing = isPartial,
                errorMessage = null,
                lastCatalogUpdateText = updateLabel,
                agencyCounts = computeCounts(records, state.institutionalOnly),
                searchResults = filterSearch(records, state.searchQuery, state.activeAgencies, state.institutionalOnly),
            )
        }
        propagateStepNow()
    }

    private fun startClockAndPropagationLoop() {
        propagationJob?.cancel()
        propagationJob = viewModelScope.launch {
            while (isActive) {
                propagateStepNow()
                delay(1000L)
            }
        }
    }

    private suspend fun propagateStepNow() {
        val nowMs = System.currentTimeMillis()
        val clockStr = formatUtcNow(nowMs)
        val state = _uiState.value
        val recs = allRecords
        val compiled = satRecMap

        if (recs.isEmpty()) {
            _uiState.update { it.copy(utcClockText = clockStr) }
            return
        }

        val selectedId = state.selectedSatellite?.record?.noradId

        val liveList = withContext(Dispatchers.Default) {
            val filtered = ArrayList<SatelliteRecord>(recs.size)
            for (r in recs) {
                if (r.agency !in state.activeAgencies) continue
                if (state.institutionalOnly && !r.isInstitutional && r.noradId != selectedId) continue
                filtered.add(r)
            }
            val result = ArrayList<LiveSatelliteState>(filtered.size)
            for (r in filtered) {
                val sr = compiled[r.noradId] ?: continue
                val live = Sgp4Propagator.propagate(sr, nowMs) ?: continue
                result.add(live)
            }
            result
        }

        val updatedSelected = selectedId?.let { id ->
            liveList.firstOrNull { it.record.noradId == id }
                ?: compiled[id]?.let { Sgp4Propagator.propagate(it, nowMs) }
        }

        // Recompute orbit track when satellite changes or every 30s to keep track fresh
        var updatedTrack = state.selectedOrbitTrack
        if (updatedSelected != null) {
            val needOrbit = lastOrbitComputedForId != updatedSelected.record.noradId ||
                (nowMs - lastOrbitComputedTimeMs) > 30_000L
            if (needOrbit) {
                val sr = compiled[updatedSelected.record.noradId]
                if (sr != null) {
                    updatedTrack = withContext(Dispatchers.Default) {
                        Sgp4Propagator.computeOrbitTrack(sr, nowMs)
                    }
                    lastOrbitComputedForId = updatedSelected.record.noradId
                    lastOrbitComputedTimeMs = nowMs
                }
            }
        } else {
            updatedTrack = null
            lastOrbitComputedForId = null
        }

        val subsolar = Sgp4Propagator.computeSubsolarLatLon(nowMs)
        val snapshot = Sgp4FeedSnapshot(
            timestampUtcMillis = nowMs,
            subsolarLatDeg = subsolar[0],
            subsolarLonDeg = subsolar[1],
            satellites = liveList,
        )

        _uiState.update {
            it.copy(
                utcClockText = clockStr,
                visibleSatellites = liveList,
                sgp4FeedSnapshot = snapshot,
                selectedSatellite = updatedSelected,
                selectedOrbitTrack = updatedTrack,
            )
        }
    }

    fun toggleAgency(agency: SpaceAgency) {
        _uiState.update { state ->
            val next = state.activeAgencies.toMutableSet()
            if (agency in next) {
                if (next.size > 1) next.remove(agency)
            } else {
                next.add(agency)
            }
            state.copy(
                activeAgencies = next,
                searchResults = filterSearch(allRecords, state.searchQuery, next, state.institutionalOnly),
            )
        }
        viewModelScope.launch { propagateStepNow() }
    }

    fun setInstitutionalOnly(institutionalOnly: Boolean) {
        _uiState.update { state ->
            state.copy(
                institutionalOnly = institutionalOnly,
                agencyCounts = computeCounts(allRecords, institutionalOnly),
                searchResults = filterSearch(allRecords, state.searchQuery, state.activeAgencies, institutionalOnly),
            )
        }
        viewModelScope.launch { propagateStepNow() }
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { state ->
            state.copy(
                searchQuery = query,
                searchResults = filterSearch(allRecords, query, state.activeAgencies, state.institutionalOnly),
            )
        }
    }

    fun selectSatelliteByRecord(record: SatelliteRecord) {
        viewModelScope.launch {
            val sr = satRecMap[record.noradId] ?: return@launch
            val nowMs = System.currentTimeMillis()
            val live = withContext(Dispatchers.Default) { Sgp4Propagator.propagate(sr, nowMs) } ?: return@launch
            selectLiveSatellite(live)
        }
    }

    fun selectLiveSatellite(live: LiveSatelliteState) {
        val noradId = live.record.noradId
        _uiState.update {
            it.copy(
                selectedSatellite = live,
                followSatellite = true,
                flyToNonce = it.flyToNonce + 1,
                isDetailOpen = true,
                searchQuery = "",
                searchResults = emptyList(),
                wikidataInfo = null,
                isWikidataLoading = true,
            )
        }

        // Compute full orbit arc & nadir footprint immediately
        viewModelScope.launch {
            val sr = satRecMap[noradId]
            if (sr != null) {
                val track = withContext(Dispatchers.Default) {
                    Sgp4Propagator.computeOrbitTrack(sr, System.currentTimeMillis())
                }
                lastOrbitComputedForId = noradId
                lastOrbitComputedTimeMs = System.currentTimeMillis()
                _uiState.update { state ->
                    if (state.selectedSatellite?.record?.noradId == noradId) {
                        state.copy(selectedOrbitTrack = track)
                    } else state
                }
            }
        }

        // Fetch Wikidata / NASA encyclopedic mission details on demand
        viewModelScope.launch {
            val info = wikidataRepo.fetchMissionInfo(live.record)
            _uiState.update { state ->
                if (state.selectedSatellite?.record?.noradId == noradId) {
                    state.copy(wikidataInfo = info, isWikidataLoading = false)
                } else state
            }
        }
    }

    fun toggleFollowOrGlobalView() {
        _uiState.update { state ->
            if (state.followSatellite && state.selectedSatellite != null) {
                state.copy(
                    followSatellite = false,
                    resetViewNonce = state.resetViewNonce + 1,
                )
            } else if (state.selectedSatellite != null) {
                state.copy(
                    followSatellite = true,
                    flyToNonce = state.flyToNonce + 1,
                )
            } else {
                state.copy(
                    followSatellite = false,
                    resetViewNonce = state.resetViewNonce + 1,
                )
            }
        }
    }

    fun closeDetailSheet() {
        _uiState.update {
            it.copy(
                isDetailOpen = false,
                followSatellite = false,
            )
        }
    }

    fun clearSelectionAndResetView() {
        _uiState.update {
            it.copy(
                selectedSatellite = null,
                selectedOrbitTrack = null,
                followSatellite = false,
                isDetailOpen = false,
                resetViewNonce = it.resetViewNonce + 1,
            )
        }
    }

    private fun computeCounts(
        records: List<SatelliteRecord>,
        institutionalOnly: Boolean,
    ): Map<SpaceAgency, Int> {
        val counts = SpaceAgency.entries.associateWith { 0 }.toMutableMap()
        for (r in records) {
            if (!institutionalOnly || r.isInstitutional) {
                counts[r.agency] = (counts[r.agency] ?: 0) + 1
            }
        }
        return counts
    }

    private fun filterSearch(
        records: List<SatelliteRecord>,
        query: String,
        activeAgencies: Set<SpaceAgency>,
        institutionalOnly: Boolean,
    ): List<SatelliteRecord> {
        val q = query.trim().uppercase()
        if (q.isEmpty()) return emptyList()
        val matches = ArrayList<SatelliteRecord>(16)
        for (r in records) {
            if (r.agency !in activeAgencies) continue
            // Allow searching any active satellite even if commercial when explicitly typed,
            // prioritizing institutional first
            if (r.objectName.uppercase().contains(q) ||
                r.noradId.toString().contains(q) ||
                r.objectId.uppercase().contains(q)
            ) {
                matches.add(r)
                if (matches.size >= 25) break
            }
        }
        return if (institutionalOnly) {
            matches.sortedByDescending { it.isInstitutional }
        } else matches
    }

    private fun formatUtcNow(millis: Long = System.currentTimeMillis()): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return fmt.format(Date(millis))
    }
}
