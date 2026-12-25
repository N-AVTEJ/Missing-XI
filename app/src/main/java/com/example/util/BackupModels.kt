package com.example.util

import com.example.data.model.LineupEntity
import com.example.data.model.PlayerEntity
import com.example.data.model.SessionEntity
import com.example.data.model.TossEntity

object BackupConstants {
    const val APP_IDENTIFIER = "missing-xi"
    const val CURRENT_BACKUP_FORMAT_VERSION = 2
    const val MIN_SUPPORTED_BACKUP_FORMAT_VERSION = 1
    const val BACKUP_DIRECTORY_NAME = "backups"
    const val BACKUP_FILE_PREFIX = "missing-xi-backup-"
    const val BACKUP_FILE_EXTENSION = ".json"
    const val BACKUP_METADATA_PREFS = "backup_metadata_prefs"
    const val KEY_LAST_SUCCESSFUL_BACKUP_MS = "last_successful_backup_ms"
    const val KEY_LAST_BACKUP_FILE_NAME = "last_backup_file_name"
    const val KEY_PITCH_THEME_COLOR = "pitch_theme_color"
    const val FAIRNESS_PREFS_NAME = "fairness_settings_prefs"
    const val JOKER_PREFS_NAME = "joker_rotation_prefs"
    const val APP_PREFS_NAME = "missing_xi_app_prefs"
}

enum class BackupIssueSeverity {
    INFO,
    WARNING,
    ERROR
}

data class BackupIssue(
    val severity: BackupIssueSeverity,
    val code: String,
    val message: String
)

enum class BackupValidationStatus(val label: String) {
    VALID("Valid"),
    VALID_WITH_WARNINGS("Valid with warnings"),
    INVALID("Invalid / Corrupted")
}

enum class RestoreMode(val label: String) {
    REPLACE("Replace Existing Data"),
    MERGE("Merge With Existing Data")
}

data class BackupPreferencesSnapshot(
    val fairnessSettings: FairnessSettings = FairnessConfig.DEFAULT_FAIRNESS_SETTINGS,
    val previousJokersHistory: List<String> = emptyList(),
    val currentCycleJokers: List<String> = emptyList(),
    val currentJoker: String? = null,
    val pitchThemeColor: String = "Neon Green"
)

data class BackupRelationshipHistory(
    val teammatePairCounts: Map<String, Int> = emptyMap(),
    val opponentPairCounts: Map<String, Int> = emptyMap()
)

data class BackupPayload(
    val players: List<PlayerEntity>,
    val matches: List<SessionEntity>,
    val tosses: List<TossEntity>,
    val lineups: List<LineupEntity>,
    val settings: BackupPreferencesSnapshot,
    val relationshipHistory: BackupRelationshipHistory
)

data class BackupDocument(
    val appIdentifier: String = BackupConstants.APP_IDENTIFIER,
    val backupFormatVersion: Int = BackupConstants.CURRENT_BACKUP_FORMAT_VERSION,
    val createdAt: String,
    val appVersion: String,
    val databaseSchemaVersion: Int,
    val checksum: String,
    val payload: BackupPayload
)

data class MergeConflictRecord(
    val entityType: String,
    val recordId: String,
    val title: String,
    val reason: String,
    val resolution: String
)

data class MergePlanPreview(
    val playersToAdd: List<PlayerEntity>,
    val playersIdenticalSkipped: Int,
    val playerConflicts: List<MergeConflictRecord>,
    val matchesToAdd: List<SessionEntity>,
    val matchesIdenticalSkipped: Int,
    val matchConflicts: List<MergeConflictRecord>,
    val tossesToAdd: List<TossEntity>,
    val tossesSkippedDuplicate: Int,
    val tossConflicts: List<MergeConflictRecord>,
    val lineupsToAdd: List<LineupEntity>,
    val lineupsSkippedDuplicate: Int,
    val willUpdateSettings: Boolean,
    val mergedTeammatePairCounts: Map<String, Int>,
    val mergedOpponentPairCounts: Map<String, Int>
) {
    val totalConflicts: Int
        get() = playerConflicts.size + matchConflicts.size + tossConflicts.size

    val totalRecordsToAdd: Int
        get() = playersToAdd.size + matchesToAdd.size + tossesToAdd.size + lineupsToAdd.size
}

data class RestorePreview(
    val fileName: String,
    val sourceFilePath: String? = null,
    val createdAt: String,
    val backupFormatVersion: Int,
    val migratedFromVersion: Int? = null,
    val appVersion: String,
    val databaseSchemaVersion: Int,
    val playerCount: Int,
    val matchCount: Int,
    val tossCount: Int,
    val lineupCount: Int,
    val includesSettings: Boolean,
    val checksumVerified: Boolean,
    val validationStatus: BackupValidationStatus,
    val issues: List<BackupIssue>,
    val mergePlan: MergePlanPreview? = null,
    val document: BackupDocument? = null
) {
    val canRestore: Boolean
        get() = validationStatus != BackupValidationStatus.INVALID && document != null

    val hasWarnings: Boolean
        get() = issues.any { it.severity == BackupIssueSeverity.WARNING }

    val errors: List<BackupIssue>
        get() = issues.filter { it.severity == BackupIssueSeverity.ERROR }

    val warnings: List<BackupIssue>
        get() = issues.filter { it.severity == BackupIssueSeverity.WARNING }
}

data class BackupParseResult(
    val document: BackupDocument?,
    val status: BackupValidationStatus,
    val issues: List<BackupIssue>,
    val migratedFromVersion: Int? = null,
    val checksumVerified: Boolean = false,
    val rawCreatedAt: String = "",
    val rawFormatVersion: Int = 0,
    val rawAppVersion: String = "",
    val rawDatabaseSchemaVersion: Int = 0,
    val rawPlayerCount: Int = 0,
    val rawMatchCount: Int = 0,
    val rawTossCount: Int = 0,
    val rawLineupCount: Int = 0,
    val includesSettings: Boolean = false
)

data class LocalBackupFileInfo(
    val fileName: String,
    val filePath: String,
    val createdAtLabel: String,
    val createdAtMillis: Long,
    val fileSizeBytes: Long,
    val formatVersion: Int,
    val validationStatus: BackupValidationStatus,
    val issueSummary: String = ""
)

data class BackupDataSummary(
    val playerCount: Int = 0,
    val matchCount: Int = 0,
    val tossCount: Int = 0,
    val lineupCount: Int = 0
)

data class RestoreExecutionResult(
    val success: Boolean,
    val mode: RestoreMode,
    val playersRestored: Int = 0,
    val matchesRestored: Int = 0,
    val tossesRestored: Int = 0,
    val lineupsRestored: Int = 0,
    val conflictsReported: Int = 0,
    val warnings: List<String> = emptyList(),
    val errorMessage: String? = null
)

data class BackupCreationResult(
    val success: Boolean,
    val fileInfo: LocalBackupFileInfo? = null,
    val jsonContent: String? = null,
    val document: BackupDocument? = null,
    val errorMessage: String? = null
)

data class BackupUiState(
    val dataSummary: BackupDataSummary = BackupDataSummary(),
    val lastBackupTimestampMs: Long? = null,
    val lastBackupFileName: String? = null,
    val backupFormatVersion: Int = BackupConstants.CURRENT_BACKUP_FORMAT_VERSION,
    val databaseSchemaVersion: Int = 11,
    val localBackups: List<LocalBackupFileInfo> = emptyList(),
    val restorePreview: RestorePreview? = null,
    val selectedRestoreMode: RestoreMode = RestoreMode.REPLACE,
    val isBusy: Boolean = false,
    val busyMessage: String? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val showBackupInfoDialog: Boolean = false,
    val pendingExportJson: String? = null,
    val pendingExportFileName: String? = null
)
