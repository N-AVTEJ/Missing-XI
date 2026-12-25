package com.example.ui.viewmodel

import kotlin.math.roundToInt
import android.content.Context
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.db.AppDatabase
import com.example.data.firebase.FirebaseService
import com.example.data.model.LineupEntity
import com.example.data.model.PlayerEntity
import com.example.data.model.TossEntity
import com.example.data.repository.AppRepository
import com.example.util.BackupConstants
import com.example.util.BackupFormatEngine
import com.example.util.BackupRestoreCoordinator
import com.example.util.BackupUiState
import com.example.util.CandidatePairAnalysis
import com.example.util.FairnessConfig
import com.example.util.FairnessMode
import com.example.util.FairnessSettings
import com.example.util.RestoreMode
import com.example.util.GeneratedTeam
import com.example.util.MatchFairnessConfig
import com.example.util.MatchFairnessProfile
import com.example.util.PairStatistics
import com.example.util.ArrangementSignatureUtil
import com.example.util.ArrangementValidationResult
import com.example.util.LockedPlayerGroup
import com.example.util.ManualEditState
import com.example.util.ManualTeamEditManager
import com.example.util.MatchConstraints
import com.example.util.MatchDateRangeFilter
import com.example.util.MatchDetailsData
import com.example.util.MatchHistoryStore
import com.example.util.MatchHistoryUiState
import com.example.util.MatchSortOrder
import com.example.util.MatchStatus
import com.example.util.MatchStatusFilter
import com.example.util.MatchSummaryData
import com.example.util.MatchTossCoordinator
import com.example.util.MatchTossEngine
import com.example.util.MatchTossUiState
import com.example.util.Player
import com.example.util.PlayerAnalyticsService
import com.example.util.PlayerConstraintValidator
import com.example.util.PlayerDirectorySortOption
import com.example.util.PlayerDirectoryStore
import com.example.util.PlayerDirectoryUiState
import com.example.util.PlayerMatchConstraint
import com.example.util.PlayerProfileUiState
import com.example.util.PlayerStatusFilter
import com.example.util.TeamArrangement
import com.example.util.TeammatePairTracker
import com.example.util.TossChoice
import com.example.util.TossStatus
import org.json.JSONArray
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

data class PlayerSlot(
    val index: Int,
    val positionLabel: String,
    val xPercent: Float, // Relative X coordinate on pitch (0.0 to 1.0)
    val yPercent: Float, // Relative Y coordinate on pitch (0.0 to 1.0)
    var name: String = ""
)

class AppViewModel(application: Application) : AndroidViewModel(application) {

    private val database = AppDatabase.getDatabase(application)
    private val repository = AppRepository(
        database.lineupDao(),
        database.tossDao(),
        database.playerDao(),
        database.sessionDao(),
        database
    )
    val firebaseService = FirebaseService()

    // Database Flows
    val savedLineups: StateFlow<List<LineupEntity>> = repository.allLineups
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val savedTosses: StateFlow<List<TossEntity>> = repository.allTosses
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val savedSessions: StateFlow<List<com.example.data.model.SessionEntity>> = repository.allSessions
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allPlayers = repository.allPlayers
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allActivePlayers = repository.allActivePlayers
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentlyUsedPlayers = repository.recentlyUsedPlayers
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val latestSession = MutableStateFlow<com.example.data.model.SessionEntity?>(null)

    private val matchTossCoordinator = MatchTossCoordinator(repository)
    val currentMatchId: StateFlow<String?> = matchTossCoordinator.currentMatchId
    val currentMatchStatus: StateFlow<MatchStatus> = matchTossCoordinator.currentMatchStatus
    val matchTossUiState: StateFlow<MatchTossUiState> = matchTossCoordinator.tossUiState
    val reopenedMatchSummary: StateFlow<MatchSummaryData?> = matchTossCoordinator.reopenedMatchSummary
    private var activeCoinFlipJob: Job? = null

    private val matchHistoryStore = MatchHistoryStore(repository)
    val matchHistoryUiState: StateFlow<MatchHistoryUiState> = matchHistoryStore.uiState
    val selectedMatchDetails: StateFlow<MatchDetailsData?> = matchHistoryStore.selectedMatchDetails

    private val playerDirectoryStore = PlayerDirectoryStore(repository, viewModelScope)
    val playerDirectoryUiState: StateFlow<PlayerDirectoryUiState> = playerDirectoryStore.directoryUiState
    val playerProfileUiState: StateFlow<PlayerProfileUiState> = playerDirectoryStore.profileUiState

    private val backupCoordinator = BackupRestoreCoordinator(application, repository)
    private val _backupUiState = MutableStateFlow(BackupUiState())
    val backupUiState: StateFlow<BackupUiState> = _backupUiState

    private val appPrefs = application.getSharedPreferences(BackupConstants.APP_PREFS_NAME, Context.MODE_PRIVATE)

    init {
        loadLatestSession()
        runDiagnostics()
        refreshBackupState()
        loadSavedPitchTheme()
    }

    private fun runDiagnostics() {
        viewModelScope.launch {
            try {
                // Wait briefly for initial flows to emit
                kotlinx.coroutines.delay(1000)
                
                val playerCount = allActivePlayers.value.size
                val tossCount = savedTosses.value.size
                val lineupCount = savedLineups.value.size
                val hasSession = if (latestSession.value != null) 1 else 0
                
                android.util.Log.d("PersistenceDiagnostics", "Database opened successfully")
                android.util.Log.d("PersistenceDiagnostics", "Existing player count: $playerCount")
                android.util.Log.d("PersistenceDiagnostics", "Existing match history (lineups) count: $lineupCount")
                android.util.Log.d("PersistenceDiagnostics", "Existing match history (tosses) count: $tossCount")
                android.util.Log.d("PersistenceDiagnostics", "Existing session count: $hasSession")
                
                if (playerCount == 0 && lineupCount == 0) {
                    android.util.Log.d("PersistenceDiagnostics", "Zero records found. This is normal if it is a fresh install or if the app's data was cleared by Android (e.g. uninstallation). Data is stored in private internal storage which is wiped on uninstall.")
                }
            } catch (e: Exception) {
                android.util.Log.e("PersistenceDiagnostics", "Error running diagnostics: ${e.message}")
            }
        }
    }

    private fun loadLatestSession() {
        viewModelScope.launch {
            val session = repository.getLatestSession()
            latestSession.value = session
        }
    }

    // Active Builder Draft State
    val teamName = MutableStateFlow("My Dream XI")
    val selectedFormation = MutableStateFlow("4-3-3")
    val selectedSport = MutableStateFlow("Football") // "Football" or "Cricket"
    val playerSlots = MutableStateFlow<List<PlayerSlot>>(emptyList())

    // UI Status
    val saveMessage = MutableStateFlow("")

    // Active Toss State
    val isCoinFlipping = MutableStateFlow(false)
    val selectedTossChoice = MutableStateFlow("Heads") // Heads or Tails
    val tossResult = MutableStateFlow<String?>(null) // Heads or Tails
    val tossStatusMessage = MutableStateFlow("Choose Heads or Tails to start the toss")

    // Theme Config state
    val pitchThemeColor = MutableStateFlow("Neon Green") // "Neon Green", "Neon Blue", "Crimson Hot"

    private fun loadSavedPitchTheme() {
        pitchThemeColor.value = appPrefs.getString(BackupConstants.KEY_PITCH_THEME_COLOR, "Neon Green") ?: "Neon Green"
    }

    fun updatePitchThemeColor(colorName: String) {
        pitchThemeColor.value = colorName
        appPrefs.edit().putString(BackupConstants.KEY_PITCH_THEME_COLOR, colorName).apply()
    }

    // Match Setup State
    val matchTeamAName = MutableStateFlow("Team Alpha")
    val matchTeamBName = MutableStateFlow("Team Beta")
    val matchTeamAPlayers = MutableStateFlow(listOf("Player A1", "Player A2", "Player A3", "Player A4"))
    val matchTeamBPlayers = MutableStateFlow(listOf("Player B1", "Player B2", "Player B3", "Player B4"))

    fun updateMatchTeamName(isTeamA: Boolean, name: String) {
        if (isTeamA) matchTeamAName.value = name else matchTeamBName.value = name
    }

    fun addMatchPlayer(isTeamA: Boolean) {
        val playersFlow = if (isTeamA) matchTeamAPlayers else matchTeamBPlayers
        val currentList = playersFlow.value.toMutableList()
        currentList.add("New Player")
        playersFlow.value = currentList
    }

    fun removeMatchPlayer(isTeamA: Boolean, index: Int) {
        val playersFlow = if (isTeamA) matchTeamAPlayers else matchTeamBPlayers
        val currentList = playersFlow.value.toMutableList()
        if (currentList.size > 1 && index in currentList.indices) { // Minimum 1 player validation
            currentList.removeAt(index)
            playersFlow.value = currentList
        }
    }

    fun updateMatchPlayerName(isTeamA: Boolean, index: Int, newName: String) {
        val playersFlow = if (isTeamA) matchTeamAPlayers else matchTeamBPlayers
        val currentList = playersFlow.value.toMutableList()
        if (index in currentList.indices) {
            currentList[index] = newName
            playersFlow.value = currentList
        }
    }

    // Dynamic Build Screen State
    val buildTotalPlayersInput = MutableStateFlow("11")
    val buildPlayersList = MutableStateFlow<List<String>>(List(11) { "Player ${it + 1}" })
    val buildSearchQuery = MutableStateFlow("")
    val buildDuplicateError = MutableStateFlow<String?>(null)
    val buildEmptyFieldError = MutableStateFlow<String?>(null)
    val hasStartedBuilding = MutableStateFlow(false)

    fun startBuildingFresh() {
        hasStartedBuilding.value = true
        // Keep the default 11 players
    }

    fun continueWithLastSession() {
        viewModelScope.launch {
            val session = latestSession.value ?: return@launch
            try {
                val archivedNames = repository.getAllPlayersSync()
                    .filter { it.isArchived }
                    .map { it.displayName.trim().lowercase() }
                    .toSet()

                val jsonArray = org.json.JSONArray(session.playerIdsJson)
                val players = mutableListOf<String>()
                for (i in 0 until jsonArray.length()) {
                    val name = jsonArray.getString(i)
                    // Archived players are excluded from new team generation by default
                    if (name.trim().lowercase() !in archivedNames) {
                        players.add(name)
                    }
                }
                if (players.isNotEmpty()) {
                    buildPlayersList.value = players
                    buildTotalPlayersInput.value = players.size.toString()
                    hasStartedBuilding.value = true
                    validateDuplicates(players)
                }
            } catch (e: Exception) { e.printStackTrace() }
        }
    }

    fun addPlayersFromLibrary(players: List<String>) {
        if (players.isNotEmpty()) {
            val archivedNames = allPlayers.value
                .filter { it.isArchived }
                .map { it.displayName.trim().lowercase() }
                .toSet()
            val activeOnly = players.filter { it.trim().lowercase() !in archivedNames }
            if (activeOnly.isNotEmpty()) {
                buildPlayersList.value = activeOnly
                buildTotalPlayersInput.value = activeOnly.size.toString()
                hasStartedBuilding.value = true
                validateDuplicates(activeOnly)
            }
        }
    }

    fun togglePlayerFavorite(player: com.example.data.model.PlayerEntity) {
        viewModelScope.launch {
            repository.updatePlayer(player.copy(isFavorite = !player.isFavorite, updatedAt = System.currentTimeMillis()))
        }
    }

    fun archivePlayer(player: com.example.data.model.PlayerEntity) {
        archivePlayerById(player.id)
    }

    fun restorePlayer(player: com.example.data.model.PlayerEntity) {
        restorePlayerById(player.id)
    }

    fun archivePlayerById(playerId: String) {
        viewModelScope.launch {
            playerDirectoryStore.archivePlayer(playerId)
        }
    }

    fun restorePlayerById(playerId: String) {
        viewModelScope.launch {
            playerDirectoryStore.restorePlayer(playerId)
        }
    }

    fun deletePlayer(player: com.example.data.model.PlayerEntity) {
        viewModelScope.launch {
            playerDirectoryStore.removePlayerSafely(player.id)
        }
    }

    // Player Directory & Profile Analytics Actions
    fun setPlayerDirectorySearch(query: String) {
        playerDirectoryStore.setSearchQuery(query)
    }

    fun setPlayerDirectoryStatusFilter(filter: PlayerStatusFilter) {
        playerDirectoryStore.setStatusFilter(filter)
    }

    fun setPlayerDirectorySortOption(option: PlayerDirectorySortOption) {
        playerDirectoryStore.setSortOption(option)
    }

    fun clearPlayerDirectoryFilters() {
        playerDirectoryStore.clearDirectoryFilters()
    }

    fun selectPlayerProfile(playerId: String) {
        playerDirectoryStore.selectPlayerProfile(playerId)
    }

    fun clearPlayerProfileStatusBanner() {
        playerDirectoryStore.clearStatusBanner()
    }

    fun updatePlayerSkillRatingById(playerId: String, rating: Int) {
        viewModelScope.launch {
            playerDirectoryStore.updatePlayerSkillRating(playerId, rating)
        }
    }

    fun createLibraryPlayer(
        displayName: String,
        skillRating: Int = PlayerAnalyticsService.DEFAULT_SKILL_RATING,
        nickname: String? = null,
        onResult: (Result<PlayerEntity>) -> Unit = {}
    ) {
        viewModelScope.launch {
            val res = playerDirectoryStore.createPlayer(displayName, skillRating, nickname)
            onResult(res)
        }
    }

    fun updateBuildTotalPlayers(total: String) {
        buildTotalPlayersInput.value = total
        val count = total.toIntOrNull() ?: return
        if (count > 0 && count <= 100) {
            val currentList = buildPlayersList.value
            if (count > currentList.size) {
                val newList = currentList.toMutableList()
                for (i in currentList.size until count) {
                    newList.add("Player ${i + 1}")
                }
                buildPlayersList.value = newList
            } else if (count < currentList.size) {
                buildPlayersList.value = currentList.take(count)
            }
            validateDuplicates(buildPlayersList.value)
        }
    }

    fun addBuildPlayer() {
        val currentList = buildPlayersList.value.toMutableList()
        currentList.add("New Player ${currentList.size + 1}")
        buildPlayersList.value = currentList
        buildTotalPlayersInput.value = currentList.size.toString()
        validateDuplicates(currentList)
    }

    fun removeBuildPlayer(index: Int) {
        val currentList = buildPlayersList.value.toMutableList()
        if (index in currentList.indices) {
            currentList.removeAt(index)
            buildPlayersList.value = currentList
            buildTotalPlayersInput.value = currentList.size.toString()
            validateDuplicates(currentList)
        }
    }

    fun updateBuildPlayerName(index: Int, name: String) {
        val currentList = buildPlayersList.value.toMutableList()
        if (index in currentList.indices) {
            currentList[index] = name
            buildPlayersList.value = currentList
            validateDuplicates(currentList)
        }
    }

    fun updateBuildSearchQuery(query: String) {
        buildSearchQuery.value = query
    }

    private fun validateDuplicates(list: List<String>) {
        val nonBlank = list.filter { it.isNotBlank() }
        val duplicates = nonBlank.groupingBy { it.trim().lowercase() }.eachCount().filter { it.value > 1 }
        if (duplicates.isNotEmpty()) {
            buildDuplicateError.value = "Warning: Duplicate names found!"
        } else {
            buildDuplicateError.value = null
        }
        
        if (list.any { it.isBlank() }) {
            buildEmptyFieldError.value = "Warning: Player name cannot be empty!"
        } else {
            buildEmptyFieldError.value = null
        }
    }

    // Team Configuration State
    val configNumberOfTeams = MutableStateFlow("2")

    fun updateConfigNumberOfTeams(numTeamsStr: String) {
        configNumberOfTeams.value = numTeamsStr
    }
    
    
    data class GenerationDiagnostics(
        val candidatesGenerated: Int,
        val candidatesRejected: Int,
        val retryCount: Int,
        val generationTimeMs: Long,
        val averageCandidatePenalty: Double,
        val bestCandidateRank: Int = 1,
        val lowestPenaltyFound: Int = 0,
        val highestPenaltyFound: Int = 0,
        val winningCandidatePenalty: Int = 0,
        val winningCandidateFairnessScore: Int = 0,
        val fairnessTarget: Int = com.example.util.FairnessConfig.MINIMUM_OVERALL_FAIRNESS_SCORE.toInt(),
        val qualityGateStatus: String = "",
        val additionalAttempts: Int = 0,
        val failedCriteria: List<String> = emptyList(),
        val fairnessMode: String = FairnessMode.BALANCED.name,
        val activeSettings: FairnessSettings = FairnessConfig.DEFAULT_FAIRNESS_SETTINGS
    )

    data class GeneratedCandidate(
        val candidateId: String,
        val teams: List<GeneratedTeam>,
        val joker: String?,
        val signature: String,
        val pairAnalysis: com.example.util.CandidatePairAnalysis,
        val penaltyAnalysis: com.example.util.CandidatePenaltyResult,
        val opponentAnalysis: com.example.util.OpponentPairAnalysis,
        val strengthAnalysis: com.example.util.CandidateStrengthAnalysis = com.example.util.CandidateStrengthAnalysis(),
        val updatedCycle: List<String>,
        val updatedHistory: List<String>,
        val generatedAt: Long = System.currentTimeMillis(),
        val fairnessScore: Int = 0,
        val fairnessRating: String = "",
        val fairnessEvaluation: com.example.util.FairnessEvaluation = com.example.util.FairnessEvaluation(),
        val qualityResult: com.example.util.FairnessQualityResult = com.example.util.FairnessQualityResult(),
        val excludedPlayers: List<Player> = emptyList(),
        val lockedPlayerIds: List<String> = emptyList(),
        val fixedGroups: List<LockedPlayerGroup> = emptyList()
    )

    val isGeneratingCandidates = MutableStateFlow(false)
    val candidateGenerationProgress = MutableStateFlow(0)
    val candidateGenerationTarget = MutableStateFlow(0)
    val candidatesGeneratedList = MutableStateFlow<List<GeneratedCandidate>>(emptyList())
    val generationDiagnostics = MutableStateFlow<GenerationDiagnostics?>(null)
    val currentStrengthAnalysis = MutableStateFlow<com.example.util.CandidateStrengthAnalysis?>(null)

    val playerSortOption = MutableStateFlow(com.example.util.PlayerSortOption.FAVORITES_FIRST)

    fun setPlayerSortOption(option: com.example.util.PlayerSortOption) {
        playerSortOption.value = option
    }

    val sortedActivePlayers: StateFlow<List<PlayerEntity>> = combine(
        allActivePlayers,
        playerSortOption
    ) { players, sortOpt ->
        com.example.util.PlayerChemistryEngine.sortPlayers(players, sortOpt)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val dashboardStats: StateFlow<com.example.util.DashboardStats> = combine(
        allActivePlayers,
        repository.sessionCount
    ) { players, sessionCount ->
        com.example.util.PlayerChemistryEngine.calculateDashboardStats(players, sessionCount)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), com.example.util.DashboardStats())

    val highestRatedPlayer: StateFlow<PlayerEntity?> = allActivePlayers.map { players ->
        players.maxByOrNull { it.skillRating }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val averagePlayerSkill: StateFlow<Double> = allActivePlayers.map { players ->
        if (players.isNotEmpty()) players.map { it.skillRating }.average() else 0.0
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0.0)

    val teamStrengthDistribution: StateFlow<Map<String, Int>> = currentStrengthAnalysis.map { analysis ->
        if (analysis != null) {
            val dist = mutableMapOf<String, Int>()
            analysis.teamStrengths.forEachIndexed { idx, str ->
                dist["Team " + (('A' + idx).toString())] = str
            }
            dist
        } else emptyMap()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    fun updatePlayerSkill(player: PlayerEntity, rating: Int) {
        val clamped = rating.coerceIn(
            PlayerAnalyticsService.MIN_SKILL_RATING,
            PlayerAnalyticsService.MAX_SKILL_RATING
        )
        viewModelScope.launch {
            playerDirectoryStore.updatePlayerSkillRating(player.id, clamped)
        }
    }

    data class TeamConfigState(val playersPerTeam: Int = 0, val remainingPlayers: Int = 0, val error: String? = null)

    data class ShuffleSession(
        val shuffleNumber: Int,
        val timestamp: Long,
        val teams: List<GeneratedTeam>,
        val players: List<String>,
        val joker: String?,
        val fairnessProfile: String = "Legacy Result",
        val qualityGateOutcome: String = "Passed",
        val fairnessScore: Int = 0,
        val targetScore: Int = 70,
        val lockedPlayerNames: List<String> = emptyList(),
        val fixedGroupSummaries: List<String> = emptyList(),
        val excludedPlayerNames: List<String> = emptyList(),
        val wasManuallyEdited: Boolean = false,
        val originalArrangementSummary: String = "",
        val matchId: String = "",
        val matchStatus: MatchStatus = MatchStatus.TEAMS_GENERATED,
        val latestTossChoice: String = "",
        val latestTossResult: String = "",
        val latestTossWon: Boolean = false
    )

    // Match-Level Fairness Profile State
    val matchFairnessConfig = MutableStateFlow(MatchFairnessConfig())
    val appliedMatchProfile = MutableStateFlow(MatchFairnessProfile.GLOBAL_DEFAULT)
    val appliedSettingsSnapshot = MutableStateFlow(FairnessConfig.DEFAULT_FAIRNESS_SETTINGS)

    fun setMatchFairnessProfile(profile: MatchFairnessProfile) {
        if (isGeneratingCandidates.value) return
        val current = matchFairnessConfig.value
        val updated = if (profile == MatchFairnessProfile.CUSTOM && current.profile != MatchFairnessProfile.CUSTOM) {
            val baseline = current.resolveSettings(fairnessSettings.value)
            current.copy(
                profile = profile,
                customSettings = baseline.copy(fairnessMode = FairnessMode.CUSTOM)
            )
        } else {
            current.copy(profile = profile)
        }
        matchFairnessConfig.value = updated
    }

    fun updateMatchCustomMinScore(score: Double) {
        if (isGeneratingCandidates.value) return
        val current = matchFairnessConfig.value
        val updatedCustom = current.customSettings.copy(
            minimumOverallFairnessScore = score.coerceIn(0.0, 100.0),
            fairnessMode = FairnessMode.CUSTOM
        )
        matchFairnessConfig.value = current.copy(
            profile = MatchFairnessProfile.CUSTOM,
            customSettings = updatedCustom
        )
    }

    fun updateMatchCustomMaxStrengthDiff(diff: Int) {
        if (isGeneratingCandidates.value) return
        val current = matchFairnessConfig.value
        val updatedCustom = current.customSettings.copy(
            maximumTeamStrengthDifference = diff.coerceAtLeast(0),
            fairnessMode = FairnessMode.CUSTOM
        )
        matchFairnessConfig.value = current.copy(
            profile = MatchFairnessProfile.CUSTOM,
            customSettings = updatedCustom
        )
    }

    fun updateMatchCustomMaxTeammatePenalty(penalty: Int) {
        if (isGeneratingCandidates.value) return
        val current = matchFairnessConfig.value
        val updatedCustom = current.customSettings.copy(
            maximumTeammatePenalty = penalty.coerceAtLeast(0),
            fairnessMode = FairnessMode.CUSTOM
        )
        matchFairnessConfig.value = current.copy(
            profile = MatchFairnessProfile.CUSTOM,
            customSettings = updatedCustom
        )
    }

    fun updateMatchCustomMaxOpponentPenalty(penalty: Int) {
        if (isGeneratingCandidates.value) return
        val current = matchFairnessConfig.value
        val updatedCustom = current.customSettings.copy(
            maximumOpponentPenalty = penalty.coerceAtLeast(0),
            fairnessMode = FairnessMode.CUSTOM
        )
        matchFairnessConfig.value = current.copy(
            profile = MatchFairnessProfile.CUSTOM,
            customSettings = updatedCustom
        )
    }

    fun updateMatchCustomMaxRetries(attempts: Int) {
        if (isGeneratingCandidates.value) return
        val current = matchFairnessConfig.value
        val updatedCustom = current.customSettings.copy(
            maxAdditionalGenerationAttempts = attempts.coerceIn(0, 20),
            fairnessMode = FairnessMode.CUSTOM
        )
        matchFairnessConfig.value = current.copy(
            profile = MatchFairnessProfile.CUSTOM,
            customSettings = updatedCustom
        )
    }

    val generatedTeams = MutableStateFlow<List<GeneratedTeam>>(emptyList())
    private var nextShuffleNumber = 1
    val sessionHistory = MutableStateFlow<List<ShuffleSession>>(emptyList())

    val teammatePairCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val pairStatistics: StateFlow<PairStatistics> = teammatePairCounts.map { counts ->
        TeammatePairTracker.calculatePairStatistics(counts)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), PairStatistics())

    val candidatePairAnalysis = MutableStateFlow<CandidatePairAnalysis?>(null)
    val currentFairnessScore = MutableStateFlow(0)
    val currentFairnessRating = MutableStateFlow("")
    val candidateFairnessEvaluation = MutableStateFlow<com.example.util.FairnessEvaluation?>(null)
    val candidateQualityResult = MutableStateFlow<com.example.util.FairnessQualityResult?>(null)
    val additionalGenerationAttempts = MutableStateFlow(0)
    val candidatesEvaluatedCount = MutableStateFlow(0)
    val bestFairnessScore = MutableStateFlow(0.0)
    
    val opponentPairCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val opponentStatistics: StateFlow<PairStatistics> = opponentPairCounts.map { counts ->
        com.example.util.OpponentPairTracker.getOpponentStatistics(counts)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), PairStatistics())

    val candidateOpponentAnalysis = MutableStateFlow<com.example.util.OpponentPairAnalysis?>(null)

    // Player Match Constraints State
    val playerMatchConstraints = MutableStateFlow<Map<String, PlayerMatchConstraint>>(emptyMap())
    val lockedPlayerGroups = MutableStateFlow<List<LockedPlayerGroup>>(emptyList())
    val constraintValidationError = MutableStateFlow<String?>(null)
    val excludedPlayersList = MutableStateFlow<List<Player>>(emptyList())

    fun setPlayerConstraint(constraint: PlayerMatchConstraint) {
        val updated = playerMatchConstraints.value.toMutableMap()
        updated[constraint.playerId] = constraint
        playerMatchConstraints.value = updated
        constraintValidationError.value = null
    }

    fun setPlayerLock(playerId: String, teamIndex: Int?) {
        val current = playerMatchConstraints.value[playerId] ?: PlayerMatchConstraint(playerId = playerId)
        val updated = playerMatchConstraints.value.toMutableMap()
        if (teamIndex != null) {
            updated[playerId] = current.copy(isLocked = true, lockedTeamIndex = teamIndex, isExcluded = false)
        } else {
            updated[playerId] = current.copy(isLocked = false, lockedTeamIndex = null)
        }
        playerMatchConstraints.value = updated
        constraintValidationError.value = null
    }

    fun togglePlayerExclusion(playerId: String) {
        val current = playerMatchConstraints.value[playerId] ?: PlayerMatchConstraint(playerId = playerId)
        val updated = playerMatchConstraints.value.toMutableMap()
        val willExclude = !current.isExcluded
        if (willExclude) {
            lockedPlayerGroups.value = lockedPlayerGroups.value.map { g ->
                if (playerId in g.playerIds) g.copy(playerIds = g.playerIds - playerId) else g
            }.filter { it.playerIds.size >= 2 }
            updated[playerId] = current.copy(isExcluded = true, isLocked = false, lockedTeamIndex = null)
        } else {
            updated[playerId] = current.copy(isExcluded = false)
        }
        playerMatchConstraints.value = updated
        constraintValidationError.value = null
    }

    fun assignPlayerToGroup(playerId: String, targetGroupId: String?) {
        val updatedGroups = lockedPlayerGroups.value.map { g ->
            if (playerId in g.playerIds) g.copy(playerIds = g.playerIds - playerId) else g
        }.toMutableList()

        if (targetGroupId != null) {
            val targetIndex = updatedGroups.indexOfFirst { it.id == targetGroupId }
            if (targetIndex >= 0) {
                val g = updatedGroups[targetIndex]
                updatedGroups[targetIndex] = g.copy(playerIds = (g.playerIds + playerId).distinct())
            }
        }
        lockedPlayerGroups.value = updatedGroups.filter { it.playerIds.isNotEmpty() }
        constraintValidationError.value = null
    }

    fun createFixedGroup(name: String, playerIds: List<String>) {
        val cleanName = name.trim().ifEmpty { "Group ${lockedPlayerGroups.value.size + 1}" }
        val updatedExisting = lockedPlayerGroups.value.map { g ->
            g.copy(playerIds = g.playerIds.filter { it !in playerIds })
        }.filter { it.playerIds.size >= 2 }

        val newGroup = LockedPlayerGroup(
            name = cleanName,
            playerIds = playerIds.distinct()
        )
        lockedPlayerGroups.value = updatedExisting + newGroup
        constraintValidationError.value = null
    }

    fun deleteFixedGroup(groupId: String) {
        lockedPlayerGroups.value = lockedPlayerGroups.value.filter { it.id != groupId }
        constraintValidationError.value = null
    }

    fun clearMatchConstraints() {
        playerMatchConstraints.value = emptyMap()
        lockedPlayerGroups.value = emptyList()
        constraintValidationError.value = null
    }

    fun clearConstraintValidationError() {
        constraintValidationError.value = null
    }

    val generatedSignaturesSet = MutableStateFlow<Set<String>>(emptySet())
    val duplicatesPrevented = MutableStateFlow(0)
    val currentShuffleNumber = MutableStateFlow(0)
    val uniqueTeamsGenerated = MutableStateFlow(0)

    fun generateArrangementSignature(teams: List<GeneratedTeam>, joker: String?): String {
        return ArrangementSignatureUtil.generateSignature(teams, joker)
    }
    
    private val jokerPrefs = application.getSharedPreferences("joker_rotation_prefs", Context.MODE_PRIVATE)

    val previousJokersHistory = MutableStateFlow<List<String>>(emptyList())
    val currentCycleJokers = MutableStateFlow<List<String>>(emptyList())
    val jokerPlayer = MutableStateFlow<String?>(null)

    val remainingJokerCandidates: StateFlow<List<String>> = combine(buildPlayersList, currentCycleJokers) { players, cycle ->
        val active = players.map { it.trim() }.filter { it.isNotBlank() }
        val cycleSet = cycle.toSet()
        val remaining = active.filter { it !in cycleSet }
        if (remaining.isEmpty() && active.isNotEmpty()) {
            active
        } else {
            remaining
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private fun loadJokerHistory() {
        val jsonHistoryStr = jokerPrefs.getString("previous_jokers_history", "[]") ?: "[]"
        val jsonCycleStr = jokerPrefs.getString("current_cycle_jokers", "[]") ?: "[]"
        val curJoker = jokerPrefs.getString("current_joker", null)

        val historyList = mutableListOf<String>()
        try {
            val arr = JSONArray(jsonHistoryStr)
            for (i in 0 until arr.length()) historyList.add(arr.getString(i))
        } catch (e: Exception) { e.printStackTrace() }

        val cycleList = mutableListOf<String>()
        try {
            val arr = JSONArray(jsonCycleStr)
            for (i in 0 until arr.length()) cycleList.add(arr.getString(i))
        } catch (e: Exception) { e.printStackTrace() }

        previousJokersHistory.value = historyList
        currentCycleJokers.value = cycleList
        jokerPlayer.value = curJoker
    }

    private fun saveJokerHistory() {
        val jsonHistory = JSONArray(previousJokersHistory.value).toString()
        val jsonCycle = JSONArray(currentCycleJokers.value).toString()
        jokerPrefs.edit()
            .putString("previous_jokers_history", jsonHistory)
            .putString("current_cycle_jokers", jsonCycle)
            .putString("current_joker", jokerPlayer.value)
            .apply()
    }

    fun clearJokerHistory() {
        previousJokersHistory.value = emptyList()
        currentCycleJokers.value = emptyList()
        jokerPlayer.value = null
        jokerPrefs.edit().clear().apply()
    }

    // Fairness Settings Persistence & State
    private val fairnessPrefs = application.getSharedPreferences("fairness_settings_prefs", Context.MODE_PRIVATE)

    private fun loadFairnessSettings(): FairnessSettings {
        val modeStr = fairnessPrefs.getString("fairness_mode", FairnessMode.BALANCED.name) ?: FairnessMode.BALANCED.name
        val mode = try {
            FairnessMode.valueOf(modeStr)
        } catch (e: Exception) {
            FairnessMode.BALANCED
        }

        val minScore = fairnessPrefs.getFloat(
            "min_fairness_score",
            FairnessConfig.DEFAULT_FAIRNESS_SETTINGS.minimumOverallFairnessScore.toFloat()
        ).toDouble()
        val maxDiff = fairnessPrefs.getInt(
            "max_strength_diff",
            FairnessConfig.DEFAULT_FAIRNESS_SETTINGS.maximumTeamStrengthDifference
        )
        val maxTmPenalty = fairnessPrefs.getInt(
            "max_teammate_penalty",
            FairnessConfig.DEFAULT_FAIRNESS_SETTINGS.maximumTeammatePenalty
        )
        val maxOppPenalty = fairnessPrefs.getInt(
            "max_opponent_penalty",
            FairnessConfig.DEFAULT_FAIRNESS_SETTINGS.maximumOpponentPenalty
        )
        val maxAttempts = fairnessPrefs.getInt(
            "max_additional_attempts",
            FairnessConfig.DEFAULT_FAIRNESS_SETTINGS.maxAdditionalGenerationAttempts
        )

        return FairnessSettings(
            minimumOverallFairnessScore = minScore,
            maximumTeamStrengthDifference = maxDiff,
            maximumTeammatePenalty = maxTmPenalty,
            maximumOpponentPenalty = maxOppPenalty,
            maxAdditionalGenerationAttempts = maxAttempts,
            fairnessMode = mode
        )
    }

    private fun saveFairnessSettings(settings: FairnessSettings) {
        fairnessPrefs.edit()
            .putString("fairness_mode", settings.fairnessMode.name)
            .putFloat("min_fairness_score", settings.minimumOverallFairnessScore.toFloat())
            .putInt("max_strength_diff", settings.maximumTeamStrengthDifference)
            .putInt("max_teammate_penalty", settings.maximumTeammatePenalty)
            .putInt("max_opponent_penalty", settings.maximumOpponentPenalty)
            .putInt("max_additional_attempts", settings.maxAdditionalGenerationAttempts)
            .apply()
    }

    val fairnessSettings = MutableStateFlow(loadFairnessSettings())

    fun selectFairnessMode(mode: FairnessMode) {
        val newSettings = FairnessConfig.getPreset(mode)
        fairnessSettings.value = newSettings
        saveFairnessSettings(newSettings)
    }

    fun updateMinimumFairnessScore(score: Double) {
        val clamped = score.coerceIn(0.0, 100.0)
        val cur = fairnessSettings.value
        val detected = FairnessConfig.detectMode(
            minScore = clamped,
            maxStrengthDiff = cur.maximumTeamStrengthDifference,
            maxTeammatePenalty = cur.maximumTeammatePenalty,
            maxOpponentPenalty = cur.maximumOpponentPenalty,
            maxAttempts = cur.maxAdditionalGenerationAttempts
        )
        val updated = cur.copy(minimumOverallFairnessScore = clamped, fairnessMode = detected)
        fairnessSettings.value = updated
        saveFairnessSettings(updated)
    }

    fun updateMaximumTeamStrengthDifference(diff: Int) {
        val validDiff = diff.coerceAtLeast(0)
        val cur = fairnessSettings.value
        val detected = FairnessConfig.detectMode(
            minScore = cur.minimumOverallFairnessScore,
            maxStrengthDiff = validDiff,
            maxTeammatePenalty = cur.maximumTeammatePenalty,
            maxOpponentPenalty = cur.maximumOpponentPenalty,
            maxAttempts = cur.maxAdditionalGenerationAttempts
        )
        val updated = cur.copy(maximumTeamStrengthDifference = validDiff, fairnessMode = detected)
        fairnessSettings.value = updated
        saveFairnessSettings(updated)
    }

    fun updateMaximumTeammatePenalty(penalty: Int) {
        val validPenalty = penalty.coerceAtLeast(0)
        val cur = fairnessSettings.value
        val detected = FairnessConfig.detectMode(
            minScore = cur.minimumOverallFairnessScore,
            maxStrengthDiff = cur.maximumTeamStrengthDifference,
            maxTeammatePenalty = validPenalty,
            maxOpponentPenalty = cur.maximumOpponentPenalty,
            maxAttempts = cur.maxAdditionalGenerationAttempts
        )
        val updated = cur.copy(maximumTeammatePenalty = validPenalty, fairnessMode = detected)
        fairnessSettings.value = updated
        saveFairnessSettings(updated)
    }

    fun updateMaximumOpponentPenalty(penalty: Int) {
        val validPenalty = penalty.coerceAtLeast(0)
        val cur = fairnessSettings.value
        val detected = FairnessConfig.detectMode(
            minScore = cur.minimumOverallFairnessScore,
            maxStrengthDiff = cur.maximumTeamStrengthDifference,
            maxTeammatePenalty = cur.maximumTeammatePenalty,
            maxOpponentPenalty = validPenalty,
            maxAttempts = cur.maxAdditionalGenerationAttempts
        )
        val updated = cur.copy(maximumOpponentPenalty = validPenalty, fairnessMode = detected)
        fairnessSettings.value = updated
        saveFairnessSettings(updated)
    }

    fun updateMaxAdditionalGenerationAttempts(attempts: Int) {
        val validAttempts = attempts.coerceIn(0, 20)
        val cur = fairnessSettings.value
        val detected = FairnessConfig.detectMode(
            minScore = cur.minimumOverallFairnessScore,
            maxStrengthDiff = cur.maximumTeamStrengthDifference,
            maxTeammatePenalty = cur.maximumTeammatePenalty,
            maxOpponentPenalty = cur.maximumOpponentPenalty,
            maxAttempts = validAttempts
        )
        val updated = cur.copy(maxAdditionalGenerationAttempts = validAttempts, fairnessMode = detected)
        fairnessSettings.value = updated
        saveFairnessSettings(updated)
    }

    fun resetFairnessSettingsToDefault() {
        val defaults = FairnessConfig.DEFAULT_FAIRNESS_SETTINGS
        fairnessSettings.value = defaults
        saveFairnessSettings(defaults)
    }

    val teamConfigState = combine(configNumberOfTeams, buildPlayersList) { numTeamsStr, players ->
        val numTeams = numTeamsStr.toIntOrNull() ?: 0
        val totalPlayers = players.size
        
        if (numTeams <= 1) {
            TeamConfigState(0, 0, "Number of teams must be at least 2.")
        } else if (numTeams > totalPlayers) {
            TeamConfigState(0, 0, "Number of teams cannot exceed total active players.")
        } else {
            TeamConfigState(totalPlayers / numTeams, totalPlayers % numTeams, null)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), TeamConfigState(0,0,null))

    fun shuffleTeams() {
        if (isGeneratingCandidates.value) return
        if (manualEditState.value != null) {
            exitManualEditMode()
        }
        val numTeams = configNumberOfTeams.value.toIntOrNull() ?: 0
        val activePlayersMap = allActivePlayers.value.associateBy { it.displayName.trim().lowercase() }
        val activePlayerObjects = buildPlayersList.value.map { name ->
            val cleanName = name.trim()
            val dbPlayer = activePlayersMap[cleanName.lowercase()]
            Player(
                id = dbPlayer?.id ?: java.util.UUID.randomUUID().toString(),
                name = cleanName,
                skillRating = dbPlayer?.skillRating ?: PlayerAnalyticsService.DEFAULT_SKILL_RATING
            )
        }.filter { it.name.isNotBlank() }
        val activePlayerNames = activePlayerObjects.map { it.name }
        if (numTeams < 2 || activePlayerObjects.size < numTeams) return

        // 1. Validate match constraints
        val validation = com.example.util.PlayerConstraintValidator.validate(
            activePlayers = activePlayerObjects,
            numTeams = numTeams,
            constraints = playerMatchConstraints.value,
            groups = lockedPlayerGroups.value
        )
        if (!validation.isValid) {
            constraintValidationError.value = validation.errorMessage
            return
        }
        constraintValidationError.value = null

        val currentConstraints = playerMatchConstraints.value
        val currentGroups = lockedPlayerGroups.value

        val excludedPlayerObjects = activePlayerObjects.filter { currentConstraints[it.id]?.isExcluded == true }
        val eligiblePlayerObjects = activePlayerObjects.filter { currentConstraints[it.id]?.isExcluded != true }
        val eligiblePlayerNames = eligiblePlayerObjects.map { it.name }

        val candidateTarget = when {
            eligiblePlayerObjects.size <= 10 -> 25
            eligiblePlayerObjects.size in 11..16 -> 50
            eligiblePlayerObjects.size in 17..24 -> 100
            else -> 150
        }
        val maxRetries = candidateTarget * 10
        candidateGenerationTarget.value = candidateTarget
        candidateGenerationProgress.value = 0
        isGeneratingCandidates.value = true

        val existingSigs = generatedSignaturesSet.value.toMutableSet()
        val generatedCandidates = mutableListOf<GeneratedCandidate>()
        
        // Capture immutable snapshot of match configuration & global settings
        val activeMatchConfig = matchFairnessConfig.value
        val globalSettingsSnapshot = fairnessSettings.value
        val effectiveSettings = activeMatchConfig.resolveSettings(globalSettingsSnapshot)
        val selectedProfile = activeMatchConfig.profile
        val profileDisplayName = selectedProfile.displayName

        viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            val startTime = System.currentTimeMillis()
            val currentPairCounts = teammatePairCounts.value
            val currentOpponentCounts = opponentPairCounts.value

            val generatedCandidates = mutableListOf<GeneratedCandidate>()
            var totalCandidatesRejected = 0
            var totalRetryCount = 0
            var attemptsMade = 0
            var qualityGatePassed = false
            var winningCandidate: GeneratedCandidate? = null

            android.util.Log.d("FAIRNESS", "[FAIRNESS] Initial candidates target: $candidateTarget, Profile: $profileDisplayName, Mode: ${effectiveSettings.fairnessMode.name}, Max Retries: ${effectiveSettings.maxAdditionalGenerationAttempts}")

            for (attempt in 0..effectiveSettings.maxAdditionalGenerationAttempts) {
                attemptsMade = attempt
                if (attempt > 0) {
                    android.util.Log.d("FAIRNESS", "[FAIRNESS] Quality gate FAILED. Generating additional candidates (Attempt $attempt/${effectiveSettings.maxAdditionalGenerationAttempts})")
                }

                var batchRetryCount = 0
                val batchCandidatesCount = generatedCandidates.size

                while (generatedCandidates.size < batchCandidatesCount + candidateTarget && batchRetryCount < maxRetries) {
                    var tempJoker: String? = null
                    var tempCycle = currentCycleJokers.value.toMutableList()
                    var tempHistory = previousJokersHistory.value.toMutableList()
                    val tempPool: List<Player>

                    // Joker Assignment: only when eligiblePlayerObjects.size % numTeams != 0
                    if (eligiblePlayerObjects.size % numTeams != 0) {
                        // Joker CANNOT be an excluded player, CANNOT be locked to a team, and CANNOT be part of a fixed group
                        val jokerEligible = eligiblePlayerObjects.filter { player ->
                            val c = currentConstraints[player.id]
                            val isLocked = c?.isLocked == true && c.lockedTeamIndex != null
                            val inGroup = currentGroups.any { g -> g.playerIds.contains(player.id) }
                            !isLocked && !inGroup
                        }

                        val cycleSet = tempCycle.toSet()
                        var jokerCandidates = jokerEligible.filter { it.name !in cycleSet && it.id !in cycleSet }
                        if (jokerCandidates.isEmpty()) {
                            tempCycle.clear()
                            jokerCandidates = jokerEligible
                        }

                        val pickedJoker = if (jokerCandidates.isNotEmpty()) jokerCandidates.shuffled().first() else jokerEligible.shuffled().first()
                        tempJoker = pickedJoker.name

                        tempCycle.add(pickedJoker.name)
                        tempHistory.add(pickedJoker.name)

                        tempPool = eligiblePlayerObjects.filter { it.id != pickedJoker.id }
                    } else {
                        tempJoker = null
                        tempPool = eligiblePlayerObjects
                    }

                    // Target Capacities
                    val poolSize = tempPool.size
                    val targetCapacities = IntArray(numTeams) { i ->
                        poolSize / numTeams + (if (i < poolSize % numTeams) 1 else 0)
                    }

                    // Effective Team Locks (direct locks + group lock propagation)
                    val effectiveLocks = mutableMapOf<String, Int>()
                    for (player in tempPool) {
                        val c = currentConstraints[player.id]
                        if (c?.isLocked == true && c.lockedTeamIndex != null) {
                            effectiveLocks[player.id] = c.lockedTeamIndex
                        }
                    }

                    for (group in currentGroups) {
                        val lockedTeam = group.playerIds.firstNotNullOfOrNull { effectiveLocks[it] }
                        if (lockedTeam != null) {
                            for (id in group.playerIds) {
                                effectiveLocks[id] = lockedTeam
                            }
                        }
                    }

                    val teamsList = List(numTeams) { mutableListOf<Player>() }
                    val placedPlayerIds = mutableSetOf<String>()

                    // 1. Place locked players into their designated teams
                    for (player in tempPool) {
                        val lockedTeam = effectiveLocks[player.id]
                        if (lockedTeam != null && lockedTeam in 0 until numTeams) {
                            teamsList[lockedTeam].add(player)
                            placedPlayerIds.add(player.id)
                        }
                    }

                    // 2. Place Floating Groups (groups with no locked team)
                    val floatingGroups = currentGroups.filter { group ->
                        group.playerIds.none { effectiveLocks.containsKey(it) }
                    }.shuffled()

                    var groupPlacementFailed = false
                    for (group in floatingGroups) {
                        val groupPlayers = tempPool.filter { it.id in group.playerIds }
                        val groupSize = groupPlayers.size
                        val availableTeams = (0 until numTeams).filter { teamIdx ->
                            teamsList[teamIdx].size + groupSize <= targetCapacities[teamIdx]
                        }
                        if (availableTeams.isNotEmpty()) {
                            val chosenTeam = availableTeams.shuffled().first()
                            teamsList[chosenTeam].addAll(groupPlayers)
                            groupPlayers.forEach { placedPlayerIds.add(it.id) }
                        } else {
                            groupPlacementFailed = true
                            break
                        }
                    }

                    if (groupPlacementFailed) {
                        batchRetryCount++
                        totalRetryCount++
                        continue
                    }

                    // 3. Distribute remaining unplaced players
                    val unplacedPlayers = tempPool.filter { it.id !in placedPlayerIds }.shuffled()
                    var unplacedIndex = 0
                    for (teamIdx in 0 until numTeams) {
                        while (teamsList[teamIdx].size < targetCapacities[teamIdx] && unplacedIndex < unplacedPlayers.size) {
                            teamsList[teamIdx].add(unplacedPlayers[unplacedIndex])
                            unplacedIndex++
                        }
                    }

                    val candidateTeams = teamsList.mapIndexed { index, players ->
                        val strAnalysis = com.example.util.TeamStrengthEngine.calculateTeamStrength(players)
                        GeneratedTeam(
                            teamNumber = index + 1,
                            name = "Team " + (('A' + index).toString()),
                            players = players.map { it.name },
                            playerIds = players.map { it.id },
                            totalStrength = strAnalysis.totalStrength,
                            averageStrength = strAnalysis.averageStrength,
                            maxPlayerRating = strAnalysis.maxPlayerRating,
                            minPlayerRating = strAnalysis.minPlayerRating
                        )
                    }

                    val strengthAnalysis = com.example.util.TeamStrengthEngine.evaluateCandidateStrength(candidateTeams)
                    val sig = generateArrangementSignature(candidateTeams, tempJoker)

                    if (existingSigs.contains(sig) || generatedCandidates.any { it.signature == sig }) {
                        totalCandidatesRejected++
                        batchRetryCount++
                        totalRetryCount++
                    } else {
                        val acceptedTeamsPlayerIds = candidateTeams.map { it.playerIds }
                        val pairAnalysis = com.example.util.TeammatePairTracker.analyzeCandidatePairs(
                            acceptedTeamsPlayerIds,
                            currentPairCounts
                        )
                        val opponentAnalysis = com.example.util.OpponentPairTracker.analyzeOpponentPairs(
                            acceptedTeamsPlayerIds,
                            currentOpponentCounts
                        )
                        val penaltyAnalysis = pairAnalysis.penaltyResult 

                        val evaluation = com.example.util.FairnessRankingEngine.evaluateCandidateFairness(
                            pairAnalysis = pairAnalysis,
                            opponentAnalysis = opponentAnalysis,
                            strengthAnalysis = strengthAnalysis,
                            joker = tempJoker,
                            activePlayers = eligiblePlayerNames,
                            cycleJokers = tempCycle
                        )
                        val fScore = evaluation.overallScore.roundToInt()
                        val fRating = com.example.util.FairnessRankingEngine.getFairnessRating(evaluation.overallScore)
                        val qResult = com.example.util.FairnessQualityResult.evaluate(evaluation, effectiveSettings)

                        generatedCandidates.add(
                            GeneratedCandidate(
                                candidateId = java.util.UUID.randomUUID().toString(),
                                teams = candidateTeams,
                                joker = tempJoker,
                                signature = sig,
                                pairAnalysis = pairAnalysis,
                                penaltyAnalysis = penaltyAnalysis,
                                opponentAnalysis = opponentAnalysis,
                                strengthAnalysis = strengthAnalysis,
                                updatedCycle = tempCycle,
                                updatedHistory = tempHistory,
                                fairnessScore = fScore,
                                fairnessRating = fRating,
                                fairnessEvaluation = evaluation,
                                qualityResult = qResult,
                                excludedPlayers = excludedPlayerObjects,
                                lockedPlayerIds = currentConstraints.filter { it.value.isLocked && it.value.lockedTeamIndex != null }.keys.toList(),
                                fixedGroups = currentGroups
                            )
                        )
                        candidateGenerationProgress.value = generatedCandidates.size
                    }
                }

                // Re-rank candidates
                generatedCandidates.shuffle()
                generatedCandidates.sortWith { c1, c2 ->
                    com.example.util.FairnessRankingEngine.compareCandidates(c1.fairnessEvaluation, c2.fairnessEvaluation)
                }

                val topCandidate = generatedCandidates.firstOrNull()
                if (topCandidate != null) {
                    val qResult = com.example.util.FairnessQualityResult.evaluate(topCandidate.fairnessEvaluation, effectiveSettings)
                    android.util.Log.d("FAIRNESS", "[FAIRNESS] Attempt $attempt Best score: ${topCandidate.fairnessScore}, Passed: ${qResult.passed}")

                    if (qResult.passed) {
                        qualityGatePassed = true
                        winningCandidate = topCandidate.copy(qualityResult = qResult)
                        android.util.Log.d("FAIRNESS", "[FAIRNESS] Quality gate: PASSED")
                        break
                    } else {
                        android.util.Log.d("FAIRNESS", "[FAIRNESS] Quality gate: FAILED (${qResult.failedChecks.joinToString("; ")})")
                    }
                }
            }

            val endTime = System.currentTimeMillis()

            val rankedCandidates = generatedCandidates.mapIndexed { index, candidate ->
                candidate.copy(
                    fairnessEvaluation = candidate.fairnessEvaluation.copy(rankingPosition = index + 1)
                )
            }

            val finalChosen = if (qualityGatePassed && winningCandidate != null) {
                winningCandidate
            } else {
                val top = rankedCandidates.firstOrNull()
                if (top != null) {
                    val evalResult = com.example.util.FairnessQualityResult.evaluate(top.fairnessEvaluation, effectiveSettings)
                    top.copy(
                        qualityResult = evalResult.copy(qualityLabel = com.example.util.FairnessQualityLabel.BEST_AVAILABLE)
                    )
                } else null
            }

            if (finalChosen != null) {
                android.util.Log.d("FAIRNESS", "[FAIRNESS] Final candidate accepted. Quality: ${finalChosen.qualityResult.qualityLabel.name}, Score: ${finalChosen.fairnessScore}")
            }

            val avgPenalty = if (rankedCandidates.isNotEmpty()) rankedCandidates.map { it.penaltyAnalysis.totalPenalty.toDouble() }.average() else 0.0
            val lowestPenalty = rankedCandidates.minOfOrNull { it.penaltyAnalysis.totalPenalty } ?: 0
            val highestPenalty = rankedCandidates.maxOfOrNull { it.penaltyAnalysis.totalPenalty } ?: 0

            candidatesEvaluatedCount.value = rankedCandidates.size
            bestFairnessScore.value = finalChosen?.fairnessEvaluation?.overallScore ?: 0.0
            additionalGenerationAttempts.value = attemptsMade
            
            generationDiagnostics.value = GenerationDiagnostics(
                candidatesGenerated = rankedCandidates.size,
                candidatesRejected = totalCandidatesRejected,
                retryCount = totalRetryCount,
                generationTimeMs = endTime - startTime,
                averageCandidatePenalty = avgPenalty,
                bestCandidateRank = 1,
                lowestPenaltyFound = lowestPenalty,
                highestPenaltyFound = highestPenalty,
                winningCandidatePenalty = finalChosen?.penaltyAnalysis?.totalPenalty ?: 0,
                winningCandidateFairnessScore = finalChosen?.fairnessScore ?: 0,
                fairnessTarget = effectiveSettings.minimumOverallFairnessScore.toInt(),
                qualityGateStatus = finalChosen?.qualityResult?.qualityLabel?.name ?: "UNKNOWN",
                additionalAttempts = attemptsMade,
                failedCriteria = finalChosen?.qualityResult?.failedChecks ?: emptyList(),
                fairnessMode = profileDisplayName,
                activeSettings = effectiveSettings
            )

            candidatesGeneratedList.value = rankedCandidates

            // Back to main thread for applying the chosen candidate
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (finalChosen != null) {
                    applyCandidateToState(
                        chosen = finalChosen, 
                        activePlayerObjects = activePlayerObjects, 
                        numTeams = numTeams, 
                        existingSigs = existingSigs,
                        profile = selectedProfile,
                        settingsSnapshot = effectiveSettings
                    )
                    duplicatesPrevented.value += totalCandidatesRejected 
                }
                isGeneratingCandidates.value = false
            }
        }
    }

    private data class ActiveShuffleBaseline(
        val shuffleNumber: Int,
        val activePlayerObjects: List<Player>,
        val numTeams: Int,
        val profile: MatchFairnessProfile,
        val settingsSnapshot: FairnessSettings,
        val originalTeams: List<GeneratedTeam>,
        val originalJoker: String?,
        val originalExcludedPlayers: List<Player>,
        val originalLockedPlayerIds: List<String>,
        val originalFixedGroups: List<LockedPlayerGroup>,
        val constraintsSnapshot: Map<String, PlayerMatchConstraint>,
        val preShuffleTeammatePairCounts: Map<String, Int>,
        val preShuffleOpponentPairCounts: Map<String, Int>,
        val preShuffleSignatures: Set<String>,
        val preShuffleCycleJokers: List<String>,
        val dbSessionTimestamp: Long,
        val dbSessionId: Int = 0,
        val originalArrangementJson: String = "",
        val matchId: String = java.util.UUID.randomUUID().toString()
    )

    private var activeShuffleBaseline: ActiveShuffleBaseline? = null
    private var manualEditManager: ManualTeamEditManager? = null

    val manualEditState = MutableStateFlow<ManualEditState?>(null)
    val currentArrangementWasManuallyEdited = MutableStateFlow(false)

    private fun serializeTeamsArrangementJson(teams: List<GeneratedTeam>, joker: String?): String {
        val root = org.json.JSONObject()
        val teamsArr = org.json.JSONArray()
        teams.forEach { team ->
            teamsArr.put(
                org.json.JSONObject().apply {
                    put("teamNumber", team.teamNumber)
                    put("name", team.name)
                    put("players", org.json.JSONArray(team.players))
                    put("playerIds", org.json.JSONArray(team.playerIds))
                }
            )
        }
        root.put("teams", teamsArr)
        if (!joker.isNullOrBlank()) {
            root.put("joker", joker)
        }
        return root.toString()
    }

    fun enterManualEditMode() {
        if (isGeneratingCandidates.value) return
        val currentTeams = generatedTeams.value
        if (currentTeams.isEmpty()) return

        val baseline = activeShuffleBaseline
        val activePlayers = baseline?.activePlayerObjects ?: run {
            val activePlayersMap = allActivePlayers.value.associateBy { it.displayName }
            buildPlayersList.value.mapIndexed { index, name ->
                val cleanName = name.trim()
                val dbPlayer = activePlayersMap[cleanName]
                Player(
                    id = dbPlayer?.id ?: "player_${index + 1}",
                    name = cleanName,
                    skillRating = dbPlayer?.skillRating ?: 5
                )
            }.filter { it.name.isNotBlank() }
        }
        val numTeams = baseline?.numTeams ?: currentTeams.size
        val activeConstraints = baseline?.constraintsSnapshot ?: playerMatchConstraints.value
        val activeGroups = baseline?.originalFixedGroups ?: lockedPlayerGroups.value
        val activeSettings = baseline?.settingsSnapshot ?: appliedSettingsSnapshot.value
        val activeExcluded = baseline?.originalExcludedPlayers ?: excludedPlayersList.value
        val currentJoker = jokerPlayer.value
        val jokerId = currentJoker?.let { jName ->
            activePlayers.firstOrNull { it.name.equals(jName.trim(), ignoreCase = true) }?.id
        }

        val initialArrangement = TeamArrangement(
            teams = currentTeams,
            joker = currentJoker,
            jokerId = jokerId,
            excludedPlayers = activeExcluded,
            signature = ArrangementSignatureUtil.generateSignature(currentTeams, currentJoker)
        )
        val matchConstraints = MatchConstraints(
            allPlayers = activePlayers,
            numTeams = numTeams,
            playerConstraints = activeConstraints,
            fixedGroups = activeGroups,
            fairnessSettings = activeSettings,
            allowTemporaryImbalance = false
        )

        val playerJokerCountsMap = allActivePlayers.value.associate { it.displayName to it.matchesAsJoker }

        val manager = ManualTeamEditManager(
            initialArrangement = initialArrangement,
            baseConstraints = matchConstraints,
            baselineTeammatePairCounts = baseline?.preShuffleTeammatePairCounts ?: emptyMap(),
            baselineOpponentPairCounts = baseline?.preShuffleOpponentPairCounts ?: emptyMap(),
            baselinePreviousSignatures = baseline?.preShuffleSignatures ?: emptySet(),
            baselineCycleJokers = baseline?.preShuffleCycleJokers ?: emptyList(),
            playerJokerCounts = playerJokerCountsMap
        )
        manualEditManager = manager
        manualEditState.value = manager.getState()
    }

    fun exitManualEditMode() {
        manualEditManager = null
        manualEditState.value = null
    }

    fun selectPlayerForManualEdit(playerId: String?) {
        val manager = manualEditManager ?: return
        manager.selectPlayer(playerId)
        manualEditState.value = manager.getState()
    }

    fun handlePlayerTapInEditMode(playerId: String) {
        val manager = manualEditManager ?: return
        val state = manager.getState()
        val currentSelected = state.selectedPlayerId

        if (currentSelected == null) {
            manager.selectPlayer(playerId)
            manualEditState.value = manager.getState()
            return
        }

        if (currentSelected == playerId) {
            manager.selectPlayer(null)
            manualEditState.value = manager.getState()
            return
        }

        val selectedTeamIndex = state.currentArrangement.teams.indexOfFirst { currentSelected in it.playerIds }
        val tappedTeamIndex = state.currentArrangement.teams.indexOfFirst { playerId in it.playerIds }

        if (selectedTeamIndex != -1 && tappedTeamIndex != -1 && selectedTeamIndex != tappedTeamIndex) {
            manager.swapPlayers(currentSelected, playerId)
            manualEditState.value = manager.getState()
        } else {
            manager.selectPlayer(playerId)
            manualEditState.value = manager.getState()
        }
    }

    fun movePlayerInEditMode(playerId: String, destinationTeamId: String) {
        val manager = manualEditManager ?: return
        manager.movePlayer(playerId, destinationTeamId)
        manualEditState.value = manager.getState()
    }

    fun swapPlayersInEditMode(playerIdA: String, playerIdB: String) {
        val manager = manualEditManager ?: return
        manager.swapPlayers(playerIdA, playerIdB)
        manualEditState.value = manager.getState()
    }

    fun undoManualEdit() {
        val manager = manualEditManager ?: return
        manager.undo()
        manualEditState.value = manager.getState()
    }

    fun redoManualEdit() {
        val manager = manualEditManager ?: return
        manager.redo()
        manualEditState.value = manager.getState()
    }

    fun resetManualEdits() {
        val manager = manualEditManager ?: return
        manager.resetChanges()
        manualEditState.value = manager.getState()
    }

    fun setAllowTemporaryImbalance(allow: Boolean) {
        val manager = manualEditManager ?: return
        manager.setAllowTemporaryImbalance(allow)
        manualEditState.value = manager.getState()
    }

    fun dismissManualEditError() {
        val manager = manualEditManager ?: return
        manager.clearLastError()
        manualEditState.value = manager.getState()
    }

    fun validateManualEditForConfirmation(): ArrangementValidationResult? {
        val manager = manualEditManager ?: return null
        val result = manager.validateForConfirmation()
        manualEditState.value = manager.getState()
        return result
    }

    fun confirmManualEdits(onConfirmed: ((String) -> Unit)? = null): Boolean {
        val manager = manualEditManager ?: return false
        val confirmed = manager.buildConfirmedResult()
        if (confirmed == null) {
            manualEditState.value = manager.getState()
            return false
        }

        val baseline = activeShuffleBaseline
        val finalTeams = confirmed.finalArrangement.teams
        val finalJoker = confirmed.finalArrangement.joker
        val finalFairness = confirmed.finalFairness
        val finalSig = confirmed.finalArrangement.signature
        val qualityOutcome = if (finalFairness.qualityResult.passed) "Passed" else "Best Available"

        // Apply final arrangement & fairness to live state
        generatedTeams.value = finalTeams
        jokerPlayer.value = finalJoker
        candidatePairAnalysis.value = finalFairness.pairAnalysis
        candidateOpponentAnalysis.value = finalFairness.opponentAnalysis
        currentStrengthAnalysis.value = finalFairness.strengthAnalysis
        candidateFairnessEvaluation.value = finalFairness.evaluation
        candidateQualityResult.value = finalFairness.qualityResult
        currentFairnessScore.value = finalFairness.fairnessScore
        currentFairnessRating.value = finalFairness.fairnessRating
        currentArrangementWasManuallyEdited.value = confirmed.wasModified

        // Recompute pair counts strictly from pre-shuffle baseline + final edited teams (never double-counted)
        val finalTeamsPlayerIds = finalTeams.map { it.playerIds }
        val baseTeammateCounts = baseline?.preShuffleTeammatePairCounts ?: emptyMap()
        val baseOpponentCounts = baseline?.preShuffleOpponentPairCounts ?: emptyMap()
        val updatedTeammateCounts = com.example.util.TeammatePairTracker.updateTeammatePairCounts(
            baseTeammateCounts,
            finalTeamsPlayerIds
        )
        val updatedOpponentCounts = com.example.util.OpponentPairTracker.updateOpponentHistory(
            baseOpponentCounts,
            finalTeamsPlayerIds
        )
        teammatePairCounts.value = updatedTeammateCounts
        opponentPairCounts.value = updatedOpponentCounts

        // Update unique signatures from pre-shuffle baseline without falsely incrementing on duplicates
        val baseSigs = baseline?.preShuffleSignatures ?: emptySet()
        val updatedSigs = baseSigs + finalSig
        generatedSignaturesSet.value = updatedSigs
        uniqueTeamsGenerated.value = updatedSigs.size

        // Replace single ShuffleSession entry in memory history (never record two separate matches)
        val targetShuffleNum = baseline?.shuffleNumber ?: currentShuffleNumber.value
        val originalSummary = confirmed.originalArrangement.teams.joinToString(" | ") { t ->
            "${t.name}: ${t.players.joinToString(", ")}"
        }
        val participatingPlayerNames = (finalTeams.flatMap { it.players } + (finalJoker?.let { listOf(it) } ?: emptyList())).distinct()
        val matchId = baseline?.matchId ?: currentMatchId.value ?: java.util.UUID.randomUUID().toString()
        val finalJokerId = confirmed.finalArrangement.jokerId
            ?: finalJoker?.let { jName ->
                baseline?.activePlayerObjects?.firstOrNull { it.name.equals(jName.trim(), ignoreCase = true) }?.id
                    ?: allPlayers.value.firstOrNull { it.displayName.equals(jName.trim(), ignoreCase = true) }?.id
            }
        val finalTeamsJson = MatchTossEngine.serializeTeamsJson(finalTeams, finalJoker, finalJokerId)

        sessionHistory.value = sessionHistory.value.map { session ->
            if (session.shuffleNumber == targetShuffleNum) {
                session.copy(
                    teams = finalTeams,
                    players = participatingPlayerNames,
                    joker = finalJoker,
                    qualityGateOutcome = qualityOutcome,
                    fairnessScore = finalFairness.fairnessScore,
                    wasManuallyEdited = confirmed.wasModified,
                    originalArrangementSummary = if (confirmed.wasModified) originalSummary else "",
                    matchId = matchId,
                    matchStatus = MatchStatus.TEAMS_CONFIRMED
                )
            } else {
                session
            }
        }

        // Persist updated single session row & refreshed chemistry stats to SQLite
        if (baseline != null) {
            val capturedBaseline = baseline
            viewModelScope.launch {
                val jsonArray = org.json.JSONArray(participatingPlayerNames)
                val lockedIdsJson = org.json.JSONArray(capturedBaseline.originalLockedPlayerIds).toString()
                val groupsJson = org.json.JSONArray(capturedBaseline.originalFixedGroups.map { g ->
                    org.json.JSONObject().apply {
                        put("id", g.id)
                        put("name", g.name)
                        put("playerIds", org.json.JSONArray(g.playerIds))
                    }.toString()
                }).toString()
                val excludedIdsJson = org.json.JSONArray(capturedBaseline.originalExcludedPlayers.map { it.id }).toString()
                val excludedNamesJson = org.json.JSONArray(capturedBaseline.originalExcludedPlayers.map { it.name }).toString()

                val existingDb = repository.getSessionByMatchId(matchId)
                    ?: if (capturedBaseline.dbSessionId > 0) repository.getSessionById(capturedBaseline.dbSessionId) else null
                val resolvedMatchNumber = existingDb?.matchNumber ?: repository.getNextMatchNumber()

                val updatedEntity = com.example.data.model.SessionEntity(
                    id = existingDb?.id ?: capturedBaseline.dbSessionId,
                    playerIdsJson = jsonArray.toString(),
                    teamCount = capturedBaseline.numTeams,
                    timestamp = capturedBaseline.dbSessionTimestamp,
                    overallFairnessScore = finalFairness.evaluation.overallScore,
                    fairnessRating = finalFairness.fairnessRating,
                    teammateVarietyScore = finalFairness.evaluation.teammateScore,
                    opponentVarietyScore = finalFairness.evaluation.opponentScore,
                    teamStrengthScore = finalFairness.evaluation.strengthScore,
                    jokerFairnessScore = finalFairness.evaluation.jokerScore,
                    fairnessProfile = capturedBaseline.profile.displayName,
                    settingsSnapshotJson = capturedBaseline.settingsSnapshot.toSummary(),
                    fairnessThresholdUsed = capturedBaseline.settingsSnapshot.minimumOverallFairnessScore,
                    qualityGateOutcome = qualityOutcome,
                    lockedPlayerIdsJson = lockedIdsJson,
                    fixedGroupsJson = groupsJson,
                    excludedPlayerIdsJson = excludedIdsJson,
                    wasManuallyEdited = confirmed.wasModified,
                    originalArrangementJson = if (confirmed.wasModified) capturedBaseline.originalArrangementJson else "",
                    matchId = matchId,
                    matchStatus = MatchStatus.TEAMS_CONFIRMED.name,
                    finalTeamsJson = finalTeamsJson,
                    completedAt = existingDb?.completedAt ?: 0L,
                    latestTossChoice = existingDb?.latestTossChoice ?: "",
                    latestTossResult = existingDb?.latestTossResult ?: "",
                    latestTossWon = existingDb?.latestTossWon ?: false,
                    matchNumber = resolvedMatchNumber,
                    totalEligiblePlayers = participatingPlayerNames.size,
                    teammatePenalty = finalFairness.evaluation.teammatePenalty,
                    opponentPenalty = finalFairness.evaluation.opponentPenalty,
                    teamStrengthDifference = finalFairness.evaluation.strengthDifference,
                    excludedPlayerNamesJson = excludedNamesJson,
                    hasFairnessBreakdown = true
                )
                val resolvedDbId = if (updatedEntity.id > 0) {
                    repository.updateSession(updatedEntity)
                    updatedEntity.id
                } else {
                    val insertedId = repository.insertSession(updatedEntity).toInt()
                    activeShuffleBaseline = activeShuffleBaseline?.copy(dbSessionId = insertedId)
                    insertedId
                }
                val confirmRes = matchTossCoordinator.confirmTeamsForToss(
                    matchId = matchId,
                    dbSessionId = resolvedDbId,
                    teams = finalTeams,
                    joker = finalJoker,
                    jokerId = finalJokerId
                )
                loadLatestSession()
                matchHistoryStore.refreshHistory()
                if (confirmRes.isSuccess) {
                    onConfirmed?.invoke(matchId)
                }

                // Refresh player chemistry stats (favorite teammate/opponent & counts) without double-counting matchesPlayed
                val currentTime = System.currentTimeMillis()
                participatingPlayerNames.forEach { playerName ->
                    val existingPlayer = repository.getPlayerByName(playerName)
                    if (existingPlayer != null) {
                        val favTeammate = com.example.util.PlayerChemistryEngine.getFavoriteTeammate(playerName, updatedTeammateCounts)
                        val favOpponent = com.example.util.PlayerChemistryEngine.getFavoriteOpponent(playerName, updatedOpponentCounts)
                        val totalTeammatesCount = com.example.util.PlayerChemistryEngine.getTotalTeammatesCount(playerName, updatedTeammateCounts)
                        val totalOpponentsCount = com.example.util.PlayerChemistryEngine.getTotalOpponentsCount(playerName, updatedOpponentCounts)

                        repository.updatePlayer(
                            existingPlayer.copy(
                                totalTeammates = totalTeammatesCount,
                                totalOpponents = totalOpponentsCount,
                                favoriteTeammateId = favTeammate?.idOrName,
                                favoriteOpponentId = favOpponent?.idOrName,
                                updatedAt = currentTime
                            )
                        )
                    }
                }
            }
        }

        manualEditManager = null
        manualEditState.value = null
        return true
    }

    private fun applyCandidateToState(
        chosen: GeneratedCandidate, 
        activePlayerObjects: List<Player>, 
        numTeams: Int,
        existingSigs: MutableSet<String>,
        profile: MatchFairnessProfile,
        settingsSnapshot: FairnessSettings
    ) {
        // Capture pre-shuffle baseline before updating history & pair counts so manual edits
        // evaluate read-only against true pre-match history and replace (never duplicate) this match.
        val preShuffleTeammates = teammatePairCounts.value
        val preShuffleOpponents = opponentPairCounts.value
        val preShuffleSigs = generatedSignaturesSet.value.toSet()
        val preShuffleCycle = currentCycleJokers.value.toList()
        val constraintsSnapshot = playerMatchConstraints.value.toMap()
        val sessionTimestamp = System.currentTimeMillis()
        val originalArrangementJson = serializeTeamsArrangementJson(chosen.teams, chosen.joker)

        appliedMatchProfile.value = profile
        appliedSettingsSnapshot.value = settingsSnapshot

        jokerPlayer.value = chosen.joker
        currentCycleJokers.value = chosen.updatedCycle
        previousJokersHistory.value = chosen.updatedHistory
        saveJokerHistory()

        generatedTeams.value = chosen.teams
        currentArrangementWasManuallyEdited.value = false
        existingSigs.add(chosen.signature)
        generatedSignaturesSet.value = existingSigs
        uniqueTeamsGenerated.value = existingSigs.size

        val shuffleNum = nextShuffleNumber++
        currentShuffleNumber.value = shuffleNum
        val newMatchId = java.util.UUID.randomUUID().toString()
        val chosenJokerId = chosen.joker?.let { jName ->
            activePlayerObjects.firstOrNull { it.name.equals(jName.trim(), ignoreCase = true) }?.id
        }
        val serializedFinalTeamsJson = MatchTossEngine.serializeTeamsJson(chosen.teams, chosen.joker, chosenJokerId)
        matchTossCoordinator.onTeamsGenerated(newMatchId)

        activeShuffleBaseline = ActiveShuffleBaseline(
            shuffleNumber = shuffleNum,
            activePlayerObjects = activePlayerObjects,
            numTeams = numTeams,
            profile = profile,
            settingsSnapshot = settingsSnapshot,
            originalTeams = chosen.teams,
            originalJoker = chosen.joker,
            originalExcludedPlayers = chosen.excludedPlayers,
            originalLockedPlayerIds = chosen.lockedPlayerIds,
            originalFixedGroups = chosen.fixedGroups,
            constraintsSnapshot = constraintsSnapshot,
            preShuffleTeammatePairCounts = preShuffleTeammates,
            preShuffleOpponentPairCounts = preShuffleOpponents,
            preShuffleSignatures = preShuffleSigs,
            preShuffleCycleJokers = preShuffleCycle,
            dbSessionTimestamp = sessionTimestamp,
            dbSessionId = 0,
            originalArrangementJson = originalArrangementJson,
            matchId = newMatchId
        )

        val qualityOutcome = if (chosen.qualityResult.passed) "Passed" else "Best Available"

        val participatingPlayerNames = (chosen.teams.flatMap { it.players } + (chosen.joker?.let { listOf(it) } ?: emptyList())).distinct()
        val lockedPlayerNames = chosen.lockedPlayerIds.mapNotNull { id ->
            activePlayerObjects.firstOrNull { it.id == id }?.name
        }
        val groupSummaries = chosen.fixedGroups.map { g ->
            val memberNames = g.playerIds.mapNotNull { id -> activePlayerObjects.firstOrNull { it.id == id }?.name }
            "${g.name}: ${memberNames.joinToString(", ")}"
        }
        val excludedNames = chosen.excludedPlayers.map { it.name }

        excludedPlayersList.value = chosen.excludedPlayers

        val session = ShuffleSession(
            shuffleNumber = shuffleNum,
            timestamp = sessionTimestamp,
            teams = chosen.teams,
            players = participatingPlayerNames,
            joker = chosen.joker,
            fairnessProfile = profile.displayName,
            qualityGateOutcome = qualityOutcome,
            fairnessScore = chosen.fairnessScore,
            targetScore = settingsSnapshot.minimumOverallFairnessScore.toInt(),
            lockedPlayerNames = lockedPlayerNames,
            fixedGroupSummaries = groupSummaries,
            excludedPlayerNames = excludedNames,
            matchId = newMatchId,
            matchStatus = MatchStatus.TEAMS_GENERATED
        )
        sessionHistory.value = listOf(session) + sessionHistory.value

        candidatePairAnalysis.value = chosen.pairAnalysis
        candidateOpponentAnalysis.value = chosen.opponentAnalysis
        currentStrengthAnalysis.value = chosen.strengthAnalysis
        candidateFairnessEvaluation.value = chosen.fairnessEvaluation
        candidateQualityResult.value = chosen.qualityResult
        currentFairnessScore.value = chosen.fairnessScore
        currentFairnessRating.value = chosen.fairnessRating

        // Update Teammate Pair Counts ONLY after accepted shuffle and analysis
        val acceptedTeamsPlayerIds = chosen.teams.map { it.playerIds }
        teammatePairCounts.value = com.example.util.TeammatePairTracker.updateTeammatePairCounts(
            teammatePairCounts.value,
            acceptedTeamsPlayerIds
        )
        
        // Update Opponent History
        opponentPairCounts.value = com.example.util.OpponentPairTracker.updateOpponentHistory(
            opponentPairCounts.value,
            acceptedTeamsPlayerIds
        )

        // Save session and players to database
        viewModelScope.launch {
            val jsonArray = org.json.JSONArray(participatingPlayerNames)
            val lockedIdsJson = org.json.JSONArray(chosen.lockedPlayerIds).toString()
            val groupsJson = org.json.JSONArray(chosen.fixedGroups.map { g ->
                org.json.JSONObject().apply {
                    put("id", g.id)
                    put("name", g.name)
                    put("playerIds", org.json.JSONArray(g.playerIds))
                }.toString()
            }).toString()
            val excludedIdsJson = org.json.JSONArray(chosen.excludedPlayers.map { it.id }).toString()
            val excludedNamesJson = org.json.JSONArray(excludedNames).toString()
            val nextMatchNumber = repository.getNextMatchNumber()

            val dbSession = com.example.data.model.SessionEntity(
                playerIdsJson = jsonArray.toString(),
                teamCount = numTeams,
                timestamp = sessionTimestamp,
                overallFairnessScore = chosen.fairnessEvaluation.overallScore,
                fairnessRating = chosen.fairnessRating,
                teammateVarietyScore = chosen.fairnessEvaluation.teammateScore,
                opponentVarietyScore = chosen.fairnessEvaluation.opponentScore,
                teamStrengthScore = chosen.fairnessEvaluation.strengthScore,
                jokerFairnessScore = chosen.fairnessEvaluation.jokerScore,
                fairnessProfile = profile.displayName,
                settingsSnapshotJson = settingsSnapshot.toSummary(),
                fairnessThresholdUsed = settingsSnapshot.minimumOverallFairnessScore,
                qualityGateOutcome = qualityOutcome,
                lockedPlayerIdsJson = lockedIdsJson,
                fixedGroupsJson = groupsJson,
                excludedPlayerIdsJson = excludedIdsJson,
                wasManuallyEdited = false,
                originalArrangementJson = originalArrangementJson,
                matchId = newMatchId,
                matchStatus = MatchStatus.TEAMS_GENERATED.name,
                finalTeamsJson = serializedFinalTeamsJson,
                matchNumber = nextMatchNumber,
                totalEligiblePlayers = participatingPlayerNames.size,
                teammatePenalty = chosen.fairnessEvaluation.teammatePenalty,
                opponentPenalty = chosen.fairnessEvaluation.opponentPenalty,
                teamStrengthDifference = chosen.fairnessEvaluation.strengthDifference,
                excludedPlayerNamesJson = excludedNamesJson,
                hasFairnessBreakdown = true
            )
            val insertedRowId = repository.insertSession(dbSession)
            if (activeShuffleBaseline?.shuffleNumber == shuffleNum) {
                activeShuffleBaseline = activeShuffleBaseline?.copy(dbSessionId = insertedRowId.toInt())
            }
            loadLatestSession() // Update latest session state
            matchHistoryStore.refreshHistory()

            val currentTime = System.currentTimeMillis()
            participatingPlayerNames.forEach { playerName ->
                val existingPlayer = repository.getPlayerByName(playerName)
                val isJoker = playerName == chosen.joker

                val favTeammate = com.example.util.PlayerChemistryEngine.getFavoriteTeammate(playerName, teammatePairCounts.value)
                val favOpponent = com.example.util.PlayerChemistryEngine.getFavoriteOpponent(playerName, opponentPairCounts.value)
                val totalTeammatesCount = com.example.util.PlayerChemistryEngine.getTotalTeammatesCount(playerName, teammatePairCounts.value)
                val totalOpponentsCount = com.example.util.PlayerChemistryEngine.getTotalOpponentsCount(playerName, opponentPairCounts.value)

                if (existingPlayer != null) {
                    val prevLastPlayed = if (existingPlayer.lastPlayedAt > 0) existingPlayer.lastPlayedAt else existingPlayer.lastUsedAt
                    val gap = if (prevLastPlayed > 0) currentTime - prevLastPlayed else 0L
                    val longestGap = if (gap > existingPlayer.longestGapSincePlayed) gap else existingPlayer.longestGapSincePlayed

                    val updatedMatches = existingPlayer.matchesPlayed + 1
                    val updatedTotalMatches = existingPlayer.totalMatches + 1
                    val updatedJoker = if (isJoker) existingPlayer.matchesAsJoker + 1 else existingPlayer.matchesAsJoker
                    val updatedTotalJoker = if (isJoker) existingPlayer.totalTimesJoker + 1 else existingPlayer.totalTimesJoker

                    repository.updatePlayer(
                        existingPlayer.copy(
                            lastUsedAt = currentTime,
                            lastPlayedAt = currentTime,
                            totalMatches = updatedTotalMatches,
                            matchesPlayed = updatedMatches,
                            totalTimesJoker = updatedTotalJoker,
                            matchesAsJoker = updatedJoker,
                            currentPlayStreak = existingPlayer.currentPlayStreak + 1,
                            longestGapSincePlayed = longestGap,
                            totalTeammates = totalTeammatesCount,
                            totalOpponents = totalOpponentsCount,
                            favoriteTeammateId = favTeammate?.idOrName,
                            favoriteOpponentId = favOpponent?.idOrName,
                            updatedAt = currentTime
                        )
                    )
                } else {
                    val canonicalPlayerId = activePlayerObjects
                        .firstOrNull { it.name.equals(playerName.trim(), ignoreCase = true) }
                        ?.id
                        ?: java.util.UUID.randomUUID().toString()
                    repository.insertPlayer(
                        com.example.data.model.PlayerEntity(
                            id = canonicalPlayerId,
                            displayName = playerName,
                            totalMatches = 1,
                            matchesPlayed = 1,
                            totalTimesJoker = if (isJoker) 1 else 0,
                            matchesAsJoker = if (isJoker) 1 else 0,
                            currentPlayStreak = 1,
                            lastUsedAt = currentTime,
                            lastPlayedAt = currentTime,
                            totalTeammates = totalTeammatesCount,
                            totalOpponents = totalOpponentsCount,
                            favoriteTeammateId = favTeammate?.idOrName,
                            favoriteOpponentId = favOpponent?.idOrName,
                            updatedAt = currentTime
                        )
                    )
                }
            }
        }
    }

    fun clearSessionHistory() {
        sessionHistory.value = emptyList()
        teammatePairCounts.value = emptyMap()
        opponentPairCounts.value = emptyMap()
        candidatePairAnalysis.value = null
        candidateOpponentAnalysis.value = null
        generatedSignaturesSet.value = emptySet()
        duplicatesPrevented.value = 0
        currentShuffleNumber.value = 0
        uniqueTeamsGenerated.value = 0
        nextShuffleNumber = 1
    }

    init {
        loadJokerHistory()
        generatePlayersForFormation("Football", "4-3-3")
    }

    fun updateTeamName(name: String) {
        teamName.value = name
    }

    fun updateSportType(sport: String) {
        selectedSport.value = sport
        if (sport == "Cricket") {
            generatePlayersForFormation("Cricket", "Standard")
        } else {
            generatePlayersForFormation("Football", selectedFormation.value)
        }
    }

    fun updateFormation(formation: String) {
        selectedFormation.value = formation
        generatePlayersForFormation("Football", formation)
    }

    fun updatePlayerName(index: Int, name: String) {
        val currentList = playerSlots.value.toMutableList()
        val targetIndex = currentList.indexOfFirst { it.index == index }
        if (targetIndex != -1) {
            currentList[targetIndex] = currentList[targetIndex].copy(name = name)
            playerSlots.value = currentList
        }
    }

    private fun generatePlayersForFormation(sport: String, formation: String) {
        if (sport == "Cricket") {
            playerSlots.value = listOf(
                PlayerSlot(0, "WK", 0.5f, 0.9f, "Player 1"),
                PlayerSlot(1, "Bowler", 0.35f, 0.75f, "Player 2"),
                PlayerSlot(2, "Bowler", 0.65f, 0.75f, "Player 3"),
                PlayerSlot(3, "All-Rounder", 0.2f, 0.55f, "Player 4"),
                PlayerSlot(4, "All-Rounder", 0.5f, 0.55f, "Player 5"),
                PlayerSlot(5, "All-Rounder", 0.8f, 0.55f, "Player 6"),
                PlayerSlot(6, "Batsman", 0.15f, 0.3f, "Player 7"),
                PlayerSlot(7, "Batsman", 0.4f, 0.3f, "Player 8"),
                PlayerSlot(8, "Batsman", 0.6f, 0.3f, "Player 9"),
                PlayerSlot(9, "Batsman", 0.85f, 0.3f, "Player 10"),
                PlayerSlot(10, "Captain", 0.5f, 0.15f, "Player 11")
            )
            return
        }

        // Football formations
        when (formation) {
            "4-3-3" -> {
                playerSlots.value = listOf(
                    PlayerSlot(0, "GK", 0.5f, 0.88f, "Goalkeeper"),
                    PlayerSlot(1, "LB", 0.15f, 0.68f, "L. Defender"),
                    PlayerSlot(2, "CB", 0.38f, 0.72f, "C. Defender L"),
                    PlayerSlot(3, "CB", 0.62f, 0.72f, "C. Defender R"),
                    PlayerSlot(4, "RB", 0.85f, 0.68f, "R. Defender"),
                    PlayerSlot(5, "LCM", 0.25f, 0.45f, "Midfielder L"),
                    PlayerSlot(6, "CM", 0.5f, 0.48f, "Playmaker"),
                    PlayerSlot(7, "RCM", 0.75f, 0.45f, "Midfielder R"),
                    PlayerSlot(8, "LW", 0.2f, 0.22f, "Winger L"),
                    PlayerSlot(9, "ST", 0.5f, 0.18f, "Striker"),
                    PlayerSlot(10, "RW", 0.8f, 0.22f, "Winger R")
                )
            }
            "4-4-2" -> {
                playerSlots.value = listOf(
                    PlayerSlot(0, "GK", 0.5f, 0.88f, "Goalkeeper"),
                    PlayerSlot(1, "LB", 0.15f, 0.68f, "Def L"),
                    PlayerSlot(2, "CB", 0.38f, 0.72f, "Def CL"),
                    PlayerSlot(3, "CB", 0.62f, 0.72f, "Def CR"),
                    PlayerSlot(4, "RB", 0.85f, 0.68f, "Def R"),
                    PlayerSlot(5, "LM", 0.15f, 0.45f, "Mid L"),
                    PlayerSlot(6, "CM", 0.38f, 0.48f, "Mid CL"),
                    PlayerSlot(7, "CM", 0.62f, 0.48f, "Mid CR"),
                    PlayerSlot(8, "RM", 0.85f, 0.45f, "Mid R"),
                    PlayerSlot(9, "ST", 0.35f, 0.2f, "Striker L"),
                    PlayerSlot(10, "ST", 0.65f, 0.2f, "Striker R")
                )
            }
            "3-5-2" -> {
                playerSlots.value = listOf(
                    PlayerSlot(0, "GK", 0.5f, 0.88f, "Goalkeeper"),
                    PlayerSlot(1, "CB", 0.25f, 0.7f, "CB Left"),
                    PlayerSlot(2, "CB", 0.5f, 0.72f, "CB Center"),
                    PlayerSlot(3, "CB", 0.75f, 0.7f, "CB Right"),
                    PlayerSlot(4, "LWB", 0.12f, 0.48f, "Wingback L"),
                    PlayerSlot(5, "CM", 0.34f, 0.46f, "Midfielder L"),
                    PlayerSlot(6, "DM", 0.5f, 0.54f, "Def Midfielder"),
                    PlayerSlot(7, "CM", 0.66f, 0.46f, "Midfielder R"),
                    PlayerSlot(8, "RWB", 0.88f, 0.48f, "Wingback R"),
                    PlayerSlot(9, "ST", 0.35f, 0.2f, "Striker L"),
                    PlayerSlot(10, "ST", 0.65f, 0.2f, "Striker R")
                )
            }
        }
    }

    fun saveActiveLineup() {
        viewModelScope.launch {
            val playersString = playerSlots.value.joinToString(", ") { "${it.positionLabel}:${it.name}" }
            val newEntity = LineupEntity(
                teamName = teamName.value,
                formation = if (selectedSport.value == "Cricket") "Cricket Lineup" else selectedFormation.value,
                sportType = selectedSport.value,
                playersJson = playersString
            )
            repository.insertLineup(newEntity)
            saveMessage.value = "Lineup saved to history!"

            // Sync with Firebase Firestore if user is logged in
            firebaseService.syncLineupToCloud(
                teamName = teamName.value,
                formation = newEntity.formation,
                players = playersString
            )

            delay(2000)
            saveMessage.value = ""
        }
    }

    fun deleteLineup(id: Int) {
        viewModelScope.launch {
            repository.deleteLineup(id)
        }
    }

    /**
     * Confirms the currently generated (or already-edited) teams and transitions the match
     * to TEAMS_CONFIRMED before navigating to the Coin Toss screen.
     */
    fun confirmGeneratedTeams(onReadyForToss: (String) -> Unit = {}) {
        val teams = generatedTeams.value
        if (teams.isEmpty()) return
        val baseline = activeShuffleBaseline
        val matchId = baseline?.matchId ?: currentMatchId.value ?: java.util.UUID.randomUUID().toString()
        val dbSessionId = baseline?.dbSessionId ?: 0
        val joker = jokerPlayer.value
        val jokerId = joker?.let { jName ->
            baseline?.activePlayerObjects?.firstOrNull { it.name.equals(jName.trim(), ignoreCase = true) }?.id
                ?: allPlayers.value.firstOrNull { it.displayName.equals(jName.trim(), ignoreCase = true) }?.id
        }

        viewModelScope.launch {
            val result = matchTossCoordinator.confirmTeamsForToss(
                matchId = matchId,
                dbSessionId = dbSessionId,
                teams = teams,
                joker = joker,
                jokerId = jokerId
            )
            if (result.isSuccess) {
                val updatedStatus = matchTossCoordinator.currentMatchStatus.value
                sessionHistory.value = sessionHistory.value.map { session ->
                    if (session.matchId == matchId || (baseline != null && session.shuffleNumber == baseline.shuffleNumber)) {
                        session.copy(matchId = matchId, matchStatus = updatedStatus)
                    } else session
                }
                loadLatestSession()
                matchHistoryStore.refreshHistory()
                onReadyForToss(matchId)
            }
        }
    }

    /**
     * Confirms manual team edits, persists the edited arrangement, sets TEAMS_CONFIRMED,
     * and invokes [onReadyForToss] to proceed directly into the Coin Toss flow.
     */
    fun confirmManualEditsAndProceed(onReadyForToss: (String) -> Unit = {}): Boolean {
        return confirmManualEdits(onConfirmed = onReadyForToss)
    }

    fun syncTossScreen() {
        viewModelScope.launch {
            matchTossCoordinator.syncForTossScreen()
        }
    }

    fun selectTossChoice(choice: TossChoice) {
        matchTossCoordinator.selectChoice(choice)
        selectedTossChoice.value = choice.displayName
    }

    fun clearTossError() {
        matchTossCoordinator.clearError()
    }

    fun prepareFlipAgain() {
        matchTossCoordinator.prepareFlipAgain()
        tossResult.value = null
        tossStatusMessage.value = "Choose Heads or Tails to flip again"
    }

    fun executeCoinFlip(
        animationDurationMs: Long = MatchTossEngine.FLIP_ANIMATION_DURATION_MS
    ) {
        if (isCoinFlipping.value || matchTossUiState.value.tossStatus == TossStatus.IN_PROGRESS) return

        activeCoinFlipJob = viewModelScope.launch {
            isCoinFlipping.value = true
            tossResult.value = null
            tossStatusMessage.value = "Flipping coin..."

            try {
                val flipOutcome = matchTossCoordinator.executeCoinFlip(
                    animationDurationMs = animationDurationMs
                )
                flipOutcome.onSuccess { completed ->
                    tossResult.value = completed.result.displayName
                    tossStatusMessage.value = if (completed.wonToss) {
                        "YOU WON! Landed on ${completed.result.displayName}."
                    } else {
                        "YOU LOST. Landed on ${completed.result.displayName}."
                    }
                    if (!matchTossUiState.value.isStandaloneMode && completed.matchId.isNotBlank()) {
                        sessionHistory.value = sessionHistory.value.map { session ->
                            if (session.matchId == completed.matchId) {
                                session.copy(
                                    matchStatus = MatchStatus.TOSS_COMPLETED,
                                    latestTossChoice = completed.userChoice.displayName,
                                    latestTossResult = completed.result.displayName,
                                    latestTossWon = completed.wonToss
                                )
                            } else session
                        }
                    }
                }.onFailure { err ->
                    tossStatusMessage.value = err.message ?: "Coin toss could not be completed."
                }
            } finally {
                isCoinFlipping.value = false
            }
        }
    }

    fun finalizeCurrentMatch(onFinalized: (String) -> Unit) {
        if (isCoinFlipping.value) return
        viewModelScope.launch {
            val result = matchTossCoordinator.finalizeMatch()
            result.onSuccess { summary ->
                sessionHistory.value = sessionHistory.value.map { session ->
                    if (session.matchId == summary.matchId) {
                        session.copy(matchStatus = MatchStatus.COMPLETED)
                    } else session
                }
                loadLatestSession()
                matchHistoryStore.refreshHistory()
                onFinalized(summary.matchId)
            }
        }
    }

    fun loadMatchSummary(matchId: String) {
        viewModelScope.launch {
            val inMemoryMatch = sessionHistory.value.firstOrNull { it.matchId == matchId }
            matchTossCoordinator.loadMatchSummary(
                matchId = matchId,
                fallbackTeams = inMemoryMatch?.teams ?: emptyList(),
                fallbackJoker = inMemoryMatch?.joker
            )
        }
    }

    // Match History & Match Details Store Actions
    fun loadMatchHistory() {
        viewModelScope.launch {
            matchHistoryStore.loadMatchHistory()
        }
    }

    fun loadNextMatchHistoryPage() {
        viewModelScope.launch {
            matchHistoryStore.loadNextPage()
        }
    }

    fun searchMatchHistory(query: String) {
        viewModelScope.launch {
            matchHistoryStore.searchMatches(query)
        }
    }

    fun applyMatchHistoryFilters(
        statusFilter: MatchStatusFilter = matchHistoryUiState.value.filter.statusFilter,
        fairnessProfile: String? = matchHistoryUiState.value.filter.fairnessProfile,
        dateRange: MatchDateRangeFilter = matchHistoryUiState.value.filter.dateRange
    ) {
        viewModelScope.launch {
            matchHistoryStore.applyMatchFilters(
                statusFilter = statusFilter,
                fairnessProfile = fairnessProfile,
                dateRange = dateRange
            )
        }
    }

    fun clearMatchHistoryFilters() {
        viewModelScope.launch {
            matchHistoryStore.clearFilters()
        }
    }

    fun sortMatchHistory(sortOrder: MatchSortOrder) {
        viewModelScope.launch {
            matchHistoryStore.sortMatches(sortOrder)
        }
    }

    fun refreshMatchHistory() {
        viewModelScope.launch {
            matchHistoryStore.refreshHistory()
        }
    }

    fun loadMatchDetails(matchId: String) {
        viewModelScope.launch {
            matchHistoryStore.getMatchDetails(matchId)
        }
    }

    /**
     * Deletes an individual historical match and its associated toss attempts transactionally.
     * Preserves all player profiles, global fairness settings, and unrelated matches.
     */
    fun deleteMatchRecord(matchId: String, onDeleted: () -> Unit = {}) {
        viewModelScope.launch {
            val deleted = matchHistoryStore.deleteMatch(matchId)
            if (deleted) {
                sessionHistory.value = sessionHistory.value.filterNot { it.matchId == matchId }
                if (currentMatchId.value == matchId) {
                    startNewMatch()
                }
                loadLatestSession()
                onDeleted()
            }
        }
    }

    /**
     * Resets active match draft state to start a fresh match without deleting any persisted
     * SQLite matches, toss history, players, or fairness statistics.
     */
    fun startNewMatch() {
        activeCoinFlipJob?.cancel()
        activeCoinFlipJob = null
        isCoinFlipping.value = false
        tossResult.value = null
        tossStatusMessage.value = "Choose Heads or Tails to start the toss"
        manualEditManager = null
        manualEditState.value = null
        activeShuffleBaseline = null
        generatedTeams.value = emptyList()
        jokerPlayer.value = null
        currentArrangementWasManuallyEdited.value = false
        matchTossCoordinator.resetForNewMatch()
    }

    fun triggerToss() {
        val currentChoice = matchTossUiState.value.selectedChoice
            ?: TossChoice.fromString(selectedTossChoice.value)
        if (currentChoice != null && matchTossUiState.value.selectedChoice == null) {
            matchTossCoordinator.selectChoice(currentChoice)
        }
        executeCoinFlip()
    }

    fun clearAllTosses() {
        viewModelScope.launch {
            repository.clearTossHistory()
        }
    }

    // --- Data Backup, Export & Restore Actions ---

    fun refreshBackupState() {
        viewModelScope.launch {
            val summary = backupCoordinator.getDataSummary()
            val localBackups = backupCoordinator.listLocalBackups()
            _backupUiState.value = _backupUiState.value.copy(
                dataSummary = summary,
                lastBackupTimestampMs = backupCoordinator.getLastSuccessfulBackupMs(),
                lastBackupFileName = backupCoordinator.getLastBackupFileName(),
                backupFormatVersion = BackupConstants.CURRENT_BACKUP_FORMAT_VERSION,
                databaseSchemaVersion = AppDatabase.SCHEMA_VERSION,
                localBackups = localBackups
            )
        }
    }

    fun createLocalBackup() {
        if (_backupUiState.value.isBusy) return
        viewModelScope.launch {
            _backupUiState.value = _backupUiState.value.copy(
                isBusy = true,
                busyMessage = "Creating and verifying backup...",
                statusMessage = null,
                errorMessage = null
            )
            val result = backupCoordinator.createLocalBackup()
            val summary = backupCoordinator.getDataSummary()
            val localBackups = backupCoordinator.listLocalBackups()
            if (result.success && result.fileInfo != null) {
                _backupUiState.value = _backupUiState.value.copy(
                    isBusy = false,
                    busyMessage = null,
                    dataSummary = summary,
                    lastBackupTimestampMs = result.fileInfo.createdAtMillis,
                    lastBackupFileName = result.fileInfo.fileName,
                    localBackups = localBackups,
                    statusMessage = "Backup created and verified: ${result.fileInfo.fileName}"
                )
            } else {
                _backupUiState.value = _backupUiState.value.copy(
                    isBusy = false,
                    busyMessage = null,
                    dataSummary = summary,
                    localBackups = localBackups,
                    errorMessage = result.errorMessage ?: "Backup creation failed."
                )
            }
        }
    }

    fun prepareExportSnapshot(
        sourceFilePath: String? = null,
        onReady: (suggestedFileName: String) -> Unit
    ) {
        if (_backupUiState.value.isBusy) return
        viewModelScope.launch {
            _backupUiState.value = _backupUiState.value.copy(
                isBusy = true,
                busyMessage = "Preparing backup file for export...",
                statusMessage = null,
                errorMessage = null
            )
            val pairResult: Result<Pair<String, String>> = if (!sourceFilePath.isNullOrBlank()) {
                backupCoordinator.readLocalBackupJson(sourceFilePath).map { json ->
                    java.io.File(sourceFilePath).name to json
                }
            } else {
                val created = backupCoordinator.createLocalBackup()
                if (created.success && created.fileInfo != null && created.jsonContent != null) {
                    Result.success(created.fileInfo.fileName to created.jsonContent)
                } else {
                    Result.failure(IllegalStateException(created.errorMessage ?: "Failed to prepare backup for export."))
                }
            }

            val summary = backupCoordinator.getDataSummary()
            val localBackups = backupCoordinator.listLocalBackups()

            pairResult.onSuccess { (fileName, json) ->
                _backupUiState.value = _backupUiState.value.copy(
                    isBusy = false,
                    busyMessage = null,
                    dataSummary = summary,
                    lastBackupTimestampMs = backupCoordinator.getLastSuccessfulBackupMs(),
                    lastBackupFileName = backupCoordinator.getLastBackupFileName(),
                    localBackups = localBackups,
                    pendingExportJson = json,
                    pendingExportFileName = fileName
                )
                onReady(fileName)
            }.onFailure { err ->
                _backupUiState.value = _backupUiState.value.copy(
                    isBusy = false,
                    busyMessage = null,
                    errorMessage = err.message ?: "Could not prepare backup for export."
                )
            }
        }
    }

    fun exportPendingBackupToUri(uri: android.net.Uri) {
        val json = _backupUiState.value.pendingExportJson
        val fileName = _backupUiState.value.pendingExportFileName ?: "missing-xi-backup.json"
        if (json == null) {
            _backupUiState.value = _backupUiState.value.copy(
                errorMessage = "No backup data ready to export. Please try again."
            )
            return
        }
        viewModelScope.launch {
            _backupUiState.value = _backupUiState.value.copy(
                isBusy = true,
                busyMessage = "Saving backup file...",
                statusMessage = null,
                errorMessage = null
            )
            val result = backupCoordinator.exportJsonToUri(uri, json)
            result.onSuccess {
                _backupUiState.value = _backupUiState.value.copy(
                    isBusy = false,
                    busyMessage = null,
                    pendingExportJson = null,
                    pendingExportFileName = null,
                    statusMessage = "Exported $fileName outside app storage."
                )
            }.onFailure { err ->
                _backupUiState.value = _backupUiState.value.copy(
                    isBusy = false,
                    busyMessage = null,
                    pendingExportJson = null,
                    pendingExportFileName = null,
                    errorMessage = err.message ?: "Failed to save backup file."
                )
            }
        }
    }

    fun clearPendingExport() {
        _backupUiState.value = _backupUiState.value.copy(
            pendingExportJson = null,
            pendingExportFileName = null
        )
    }

    fun shareLocalBackup(filePath: String, onLaunchIntent: (android.content.Intent) -> Unit) {
        val result = backupCoordinator.buildShareIntent(filePath)
        result.onSuccess { intent ->
            onLaunchIntent(intent)
        }.onFailure { err ->
            _backupUiState.value = _backupUiState.value.copy(
                errorMessage = err.message ?: "Unable to share this backup file."
            )
        }
    }

    fun inspectBackupFromUri(uri: android.net.Uri) {
        if (_backupUiState.value.isBusy) return
        viewModelScope.launch {
            _backupUiState.value = _backupUiState.value.copy(
                isBusy = true,
                busyMessage = "Validating backup file...",
                statusMessage = null,
                errorMessage = null
            )
            val readResult = backupCoordinator.readBackupFromUri(uri)
            readResult.onSuccess { (displayName, content) ->
                val preview = backupCoordinator.inspectBackupForRestore(
                    jsonContent = content,
                    fileName = displayName
                )
                _backupUiState.value = _backupUiState.value.copy(
                    isBusy = false,
                    busyMessage = null,
                    restorePreview = preview,
                    selectedRestoreMode = RestoreMode.REPLACE
                )
            }.onFailure { err ->
                _backupUiState.value = _backupUiState.value.copy(
                    isBusy = false,
                    busyMessage = null,
                    errorMessage = err.message ?: "Failed to read selected backup file."
                )
            }
        }
    }

    fun inspectLocalBackupForRestore(filePath: String) {
        if (_backupUiState.value.isBusy) return
        viewModelScope.launch {
            _backupUiState.value = _backupUiState.value.copy(
                isBusy = true,
                busyMessage = "Validating saved backup...",
                statusMessage = null,
                errorMessage = null
            )
            val readResult = backupCoordinator.readLocalBackupJson(filePath)
            readResult.onSuccess { content ->
                val preview = backupCoordinator.inspectBackupForRestore(
                    jsonContent = content,
                    fileName = java.io.File(filePath).name,
                    sourceFilePath = filePath
                )
                _backupUiState.value = _backupUiState.value.copy(
                    isBusy = false,
                    busyMessage = null,
                    restorePreview = preview,
                    selectedRestoreMode = RestoreMode.REPLACE
                )
            }.onFailure { err ->
                _backupUiState.value = _backupUiState.value.copy(
                    isBusy = false,
                    busyMessage = null,
                    errorMessage = err.message ?: "Unable to read local backup file."
                )
            }
        }
    }

    fun selectRestoreMode(mode: RestoreMode) {
        _backupUiState.value = _backupUiState.value.copy(selectedRestoreMode = mode)
    }

    fun executeConfirmedRestore() {
        val state = _backupUiState.value
        val preview = state.restorePreview ?: return
        if (state.isBusy) return
        viewModelScope.launch {
            _backupUiState.value = state.copy(
                isBusy = true,
                busyMessage = if (state.selectedRestoreMode == RestoreMode.REPLACE) {
                    "Restoring backup transactionally..."
                } else {
                    "Merging compatible records..."
                },
                statusMessage = null,
                errorMessage = null
            )

            val result = backupCoordinator.executeRestore(preview, state.selectedRestoreMode)
            if (result.success) {
                reloadCanonicalStateAfterRestore()
                val summary = backupCoordinator.getDataSummary()
                val localBackups = backupCoordinator.listLocalBackups()
                val conflictSuffix = if (result.conflictsReported > 0) {
                    " (${result.conflictsReported} conflict(s) safely reported)"
                } else ""
                _backupUiState.value = _backupUiState.value.copy(
                    isBusy = false,
                    busyMessage = null,
                    restorePreview = null,
                    dataSummary = summary,
                    localBackups = localBackups,
                    statusMessage = "${result.mode.label} complete: " +
                        "${result.playersRestored} player(s), ${result.matchesRestored} match(es), " +
                        "${result.tossesRestored} toss record(s)$conflictSuffix."
                )
            } else {
                _backupUiState.value = _backupUiState.value.copy(
                    isBusy = false,
                    busyMessage = null,
                    errorMessage = result.errorMessage ?: "Restore failed and was rolled back."
                )
            }
        }
    }

    fun dismissRestorePreview() {
        _backupUiState.value = _backupUiState.value.copy(restorePreview = null)
    }

    fun deleteLocalBackup(filePath: String) {
        viewModelScope.launch {
            val deleted = backupCoordinator.deleteLocalBackup(filePath)
            val localBackups = backupCoordinator.listLocalBackups()
            _backupUiState.value = _backupUiState.value.copy(
                localBackups = localBackups,
                statusMessage = if (deleted) "Local backup deleted." else null,
                errorMessage = if (!deleted) "Could not delete the selected backup file." else null
            )
        }
    }

    fun setShowBackupInfoDialog(show: Boolean) {
        _backupUiState.value = _backupUiState.value.copy(showBackupInfoDialog = show)
    }

    fun clearBackupMessages() {
        _backupUiState.value = _backupUiState.value.copy(
            statusMessage = null,
            errorMessage = null
        )
    }

    private suspend fun reloadCanonicalStateAfterRestore() {
        fairnessSettings.value = loadFairnessSettings()
        loadJokerHistory()
        loadSavedPitchTheme()
        latestSession.value = repository.getLatestSession()
        matchHistoryStore.refreshHistory()
        val players = repository.getAllPlayersSync()
        val sessions = repository.getAllSessionsSync()
        val rebuilt = BackupFormatEngine.rebuildPairCountsFromSessions(sessions, players)
        teammatePairCounts.value = rebuilt.teammatePairCounts
        opponentPairCounts.value = rebuilt.opponentPairCounts
    }
}
