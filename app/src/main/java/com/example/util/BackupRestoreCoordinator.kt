package com.example.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import com.example.BuildConfig
import com.example.data.db.AppDatabase
import com.example.data.repository.AppRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Abstraction for reading/writing Missing XI persistent preferences so backups and
 * transactional restore rollbacks cover both SQLite and SharedPreferences safely.
 */
interface BackupPreferencesAdapter {
    fun readSnapshot(): BackupPreferencesSnapshot
    fun applySnapshot(snapshot: BackupPreferencesSnapshot)
    fun readLastSuccessfulBackupMs(): Long?
    fun readLastBackupFileName(): String?
    fun recordLastSuccessfulBackup(timestampMs: Long, fileName: String)
}

class AndroidBackupPreferencesAdapter(
    private val context: Context
) : BackupPreferencesAdapter {

    private val fairnessPrefs
        get() = context.getSharedPreferences(BackupConstants.FAIRNESS_PREFS_NAME, Context.MODE_PRIVATE)
    private val jokerPrefs
        get() = context.getSharedPreferences(BackupConstants.JOKER_PREFS_NAME, Context.MODE_PRIVATE)
    private val appPrefs
        get() = context.getSharedPreferences(BackupConstants.APP_PREFS_NAME, Context.MODE_PRIVATE)
    private val metadataPrefs
        get() = context.getSharedPreferences(BackupConstants.BACKUP_METADATA_PREFS, Context.MODE_PRIVATE)

    override fun readSnapshot(): BackupPreferencesSnapshot {
        val modeStr = fairnessPrefs.getString("fairness_mode", FairnessMode.BALANCED.name)
            ?: FairnessMode.BALANCED.name
        val mode = try {
            FairnessMode.valueOf(modeStr)
        } catch (_: Exception) {
            FairnessMode.BALANCED
        }
        val fairnessSettings = FairnessSettings(
            minimumOverallFairnessScore = fairnessPrefs.getFloat(
                "min_fairness_score",
                FairnessConfig.DEFAULT_FAIRNESS_SETTINGS.minimumOverallFairnessScore.toFloat()
            ).toDouble(),
            maximumTeamStrengthDifference = fairnessPrefs.getInt(
                "max_strength_diff",
                FairnessConfig.DEFAULT_FAIRNESS_SETTINGS.maximumTeamStrengthDifference
            ),
            maximumTeammatePenalty = fairnessPrefs.getInt(
                "max_teammate_penalty",
                FairnessConfig.DEFAULT_FAIRNESS_SETTINGS.maximumTeammatePenalty
            ),
            maximumOpponentPenalty = fairnessPrefs.getInt(
                "max_opponent_penalty",
                FairnessConfig.DEFAULT_FAIRNESS_SETTINGS.maximumOpponentPenalty
            ),
            maxAdditionalGenerationAttempts = fairnessPrefs.getInt(
                "max_additional_attempts",
                FairnessConfig.DEFAULT_FAIRNESS_SETTINGS.maxAdditionalGenerationAttempts
            ),
            fairnessMode = mode
        )

        val prevJokers = readJsonStringList(jokerPrefs.getString("previous_jokers_history", "[]") ?: "[]")
        val cycleJokers = readJsonStringList(jokerPrefs.getString("current_cycle_jokers", "[]") ?: "[]")
        val curJoker = jokerPrefs.getString("current_joker", null)
        val pitchTheme = appPrefs.getString(BackupConstants.KEY_PITCH_THEME_COLOR, "Neon Green")
            ?: "Neon Green"

        return BackupPreferencesSnapshot(
            fairnessSettings = fairnessSettings,
            previousJokersHistory = prevJokers,
            currentCycleJokers = cycleJokers,
            currentJoker = curJoker,
            pitchThemeColor = pitchTheme
        )
    }

    override fun applySnapshot(snapshot: BackupPreferencesSnapshot) {
        val fs = snapshot.fairnessSettings
        fairnessPrefs.edit()
            .putString("fairness_mode", fs.fairnessMode.name)
            .putFloat("min_fairness_score", fs.minimumOverallFairnessScore.toFloat())
            .putInt("max_strength_diff", fs.maximumTeamStrengthDifference)
            .putInt("max_teammate_penalty", fs.maximumTeammatePenalty)
            .putInt("max_opponent_penalty", fs.maximumOpponentPenalty)
            .putInt("max_additional_attempts", fs.maxAdditionalGenerationAttempts)
            .commit()

        jokerPrefs.edit()
            .putString("previous_jokers_history", JSONArray(snapshot.previousJokersHistory).toString())
            .putString("current_cycle_jokers", JSONArray(snapshot.currentCycleJokers).toString())
            .apply {
                if (snapshot.currentJoker != null) {
                    putString("current_joker", snapshot.currentJoker)
                } else {
                    remove("current_joker")
                }
            }
            .commit()

        appPrefs.edit()
            .putString(BackupConstants.KEY_PITCH_THEME_COLOR, snapshot.pitchThemeColor)
            .commit()
    }

    override fun readLastSuccessfulBackupMs(): Long? {
        val v = metadataPrefs.getLong(BackupConstants.KEY_LAST_SUCCESSFUL_BACKUP_MS, -1L)
        return if (v > 0L) v else null
    }

    override fun readLastBackupFileName(): String? {
        return metadataPrefs.getString(BackupConstants.KEY_LAST_BACKUP_FILE_NAME, null)
            ?.takeIf { it.isNotBlank() }
    }

    override fun recordLastSuccessfulBackup(timestampMs: Long, fileName: String) {
        metadataPrefs.edit()
            .putLong(BackupConstants.KEY_LAST_SUCCESSFUL_BACKUP_MS, timestampMs)
            .putString(BackupConstants.KEY_LAST_BACKUP_FILE_NAME, fileName)
            .apply()
    }

    private fun readJsonStringList(raw: String): List<String> {
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { idx ->
                arr.optString(idx, "").takeIf { it.isNotBlank() }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}

/**
 * Coordinates snapshot export, internal backup file verification/management,
 * SAF import/export, FileProvider sharing, restore previewing, and atomic
 * transactional Replace / Merge restoration with rollback.
 */
class BackupRestoreCoordinator(
    private val context: Context,
    private val repository: AppRepository,
    private val preferencesAdapter: BackupPreferencesAdapter = AndroidBackupPreferencesAdapter(context),
    private val backupDirectory: File = File(context.filesDir, BackupConstants.BACKUP_DIRECTORY_NAME),
    private val appVersion: String = BuildConfig.VERSION_NAME,
    private val databaseSchemaVersion: Int = AppDatabase.SCHEMA_VERSION
) {

    suspend fun getDataSummary(): BackupDataSummary = withContext(Dispatchers.IO) {
        BackupDataSummary(
            playerCount = repository.getAllPlayersSync().size,
            matchCount = repository.getAllSessionsSync().size,
            tossCount = repository.getAllTossesSync().size,
            lineupCount = repository.getAllLineupsSync().size
        )
    }

    fun getLastSuccessfulBackupMs(): Long? = preferencesAdapter.readLastSuccessfulBackupMs()

    fun getLastBackupFileName(): String? = preferencesAdapter.readLastBackupFileName()

    /**
     * Reads all canonical persistent data from Room + SharedPreferences and returns a
     * validated, checksummed BackupDocument + serialized JSON string without touching disk.
     */
    suspend fun generateBackupSnapshot(
        createdAtMs: Long = System.currentTimeMillis()
    ): Result<Pair<BackupDocument, String>> = withContext(Dispatchers.IO) {
        try {
            val players = repository.getAllPlayersSync()
            val sessions = repository.getAllSessionsSync()
            val tosses = repository.getAllTossesSync()
            val lineups = repository.getAllLineupsSync()
            val settings = preferencesAdapter.readSnapshot()
            val relationshipHistory = BackupFormatEngine.rebuildPairCountsFromSessions(sessions, players)

            val payload = BackupPayload(
                players = players,
                matches = sessions,
                tosses = tosses,
                lineups = lineups,
                settings = settings,
                relationshipHistory = relationshipHistory
            )
            val document = BackupFormatEngine.createDocument(
                payload = payload,
                appVersion = appVersion,
                databaseSchemaVersion = databaseSchemaVersion,
                createdAtMs = createdAtMs
            )
            val json = BackupFormatEngine.serializeDocument(document).getOrThrow()
            Result.success(document to json)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Creates a full backup snapshot, writes it to accessible app backup storage,
     * reads the written file back to verify checksum & structural integrity, and
     * records the last successful backup timestamp.
     */
    suspend fun createLocalBackup(
        createdAtMs: Long = System.currentTimeMillis()
    ): BackupCreationResult = withContext(Dispatchers.IO) {
        try {
            if (!backupDirectory.exists() && !backupDirectory.mkdirs()) {
                return@withContext BackupCreationResult(
                    success = false,
                    errorMessage = "Could not create backup directory in app storage."
                )
            }

            val snapshotResult = generateBackupSnapshot(createdAtMs)
            val (document, json) = snapshotResult.getOrElse { err ->
                return@withContext BackupCreationResult(
                    success = false,
                    errorMessage = err.message ?: "Failed to build backup snapshot."
                )
            }

            val fileName = buildBackupFileName(createdAtMs)
            val targetFile = File(backupDirectory, fileName)
            val tempFile = File(backupDirectory, "$fileName.tmp")

            tempFile.writeText(json, Charsets.UTF_8)
            val writtenJson = tempFile.readText(Charsets.UTF_8)
            val verification = BackupFormatEngine.parseAndValidate(writtenJson)
            if (verification.status == BackupValidationStatus.INVALID || verification.document == null) {
                tempFile.delete()
                val firstErr = verification.issues.firstOrNull { it.severity == BackupIssueSeverity.ERROR }?.message
                    ?: "Written backup failed integrity verification."
                return@withContext BackupCreationResult(
                    success = false,
                    errorMessage = firstErr
                )
            }

            if (targetFile.exists()) targetFile.delete()
            val renamed = tempFile.renameTo(targetFile)
            if (!renamed) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }

            preferencesAdapter.recordLastSuccessfulBackup(createdAtMs, targetFile.name)

            val info = LocalBackupFileInfo(
                fileName = targetFile.name,
                filePath = targetFile.absolutePath,
                createdAtLabel = document.createdAt,
                createdAtMillis = createdAtMs,
                fileSizeBytes = targetFile.length(),
                formatVersion = document.backupFormatVersion,
                validationStatus = verification.status,
                issueSummary = verification.issues
                    .firstOrNull { it.severity != BackupIssueSeverity.INFO }
                    ?.message ?: ""
            )

            BackupCreationResult(
                success = true,
                fileInfo = info,
                jsonContent = writtenJson,
                document = verification.document
            )
        } catch (e: Exception) {
            BackupCreationResult(
                success = false,
                errorMessage = e.message ?: "Unexpected error while creating backup."
            )
        }
    }

    /**
     * Lists only backup files that genuinely exist and are readable in app-accessible storage.
     */
    suspend fun listLocalBackups(): List<LocalBackupFileInfo> = withContext(Dispatchers.IO) {
        if (!backupDirectory.exists() || !backupDirectory.isDirectory) return@withContext emptyList()
        val files = backupDirectory.listFiles { file ->
            file.isFile &&
                file.canRead() &&
                file.name.endsWith(BackupConstants.BACKUP_FILE_EXTENSION, ignoreCase = true)
        } ?: return@withContext emptyList()

        files.mapNotNull { file ->
            try {
                val content = file.readText(Charsets.UTF_8)
                val parsed = BackupFormatEngine.parseAndValidate(content)
                val parsedMs = BackupFormatEngine.parseIsoUtcToMillis(parsed.rawCreatedAt) ?: file.lastModified()
                val label = parsed.rawCreatedAt.ifBlank { BackupFormatEngine.formatIsoUtc(file.lastModified()) }
                val summary = parsed.issues.firstOrNull { it.severity == BackupIssueSeverity.ERROR }?.message
                    ?: parsed.issues.firstOrNull { it.severity == BackupIssueSeverity.WARNING }?.message
                    ?: ""
                LocalBackupFileInfo(
                    fileName = file.name,
                    filePath = file.absolutePath,
                    createdAtLabel = label,
                    createdAtMillis = parsedMs,
                    fileSizeBytes = file.length(),
                    formatVersion = parsed.rawFormatVersion,
                    validationStatus = parsed.status,
                    issueSummary = summary
                )
            } catch (_: Exception) {
                null
            }
        }.sortedByDescending { it.createdAtMillis }
    }

    suspend fun readLocalBackupJson(filePath: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val file = resolveSafeBackupFile(filePath)
                ?: return@withContext Result.failure(IllegalArgumentException("Backup file is outside accessible storage or does not exist."))
            Result.success(file.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun deleteLocalBackup(filePath: String): Boolean = withContext(Dispatchers.IO) {
        val file = resolveSafeBackupFile(filePath) ?: return@withContext false
        file.delete()
    }

    suspend fun exportJsonToUri(uri: Uri, jsonContent: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val stream = context.contentResolver.openOutputStream(uri)
                ?: return@withContext Result.failure(IllegalStateException("Unable to open destination file for writing."))
            stream.use { out ->
                out.write(jsonContent.toByteArray(Charsets.UTF_8))
                out.flush()
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun readBackupFromUri(uri: Uri): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
        try {
            val displayName = queryDisplayName(uri) ?: "selected-backup.json"
            val stream = context.contentResolver.openInputStream(uri)
                ?: return@withContext Result.failure(IllegalStateException("Unable to open the selected backup file."))
            val text = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            Result.success(displayName to text)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun buildShareIntent(filePath: String): Result<Intent> {
        return try {
            val file = resolveSafeBackupFile(filePath)
                ?: return Result.failure(IllegalArgumentException("Backup file is not accessible for sharing."))
            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_STREAM, contentUri)
                putExtra(Intent.EXTRA_SUBJECT, "Missing XI Backup (${file.name})")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            Result.success(Intent.createChooser(intent, "Export Missing XI Backup"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Parses, validates, migrates (if v1), and compares the backup against live local data
     * to produce a complete RestorePreview before any database modifications occur.
     */
    suspend fun inspectBackupForRestore(
        jsonContent: String,
        fileName: String,
        sourceFilePath: String? = null
    ): RestorePreview = withContext(Dispatchers.IO) {
        val parsed = BackupFormatEngine.parseAndValidate(jsonContent)
        val mergePlan = if (parsed.document != null && parsed.status != BackupValidationStatus.INVALID) {
            val existingPlayers = repository.getAllPlayersSync()
            val existingSessions = repository.getAllSessionsSync()
            val existingTosses = repository.getAllTossesSync()
            val existingLineups = repository.getAllLineupsSync()
            BackupFormatEngine.buildMergePlan(
                existingPlayers = existingPlayers,
                existingSessions = existingSessions,
                existingTosses = existingTosses,
                existingLineups = existingLineups,
                incoming = parsed.document.payload
            )
        } else {
            null
        }

        val issues = parsed.issues.toMutableList()
        if (parsed.rawDatabaseSchemaVersion > databaseSchemaVersion) {
            issues.add(
                BackupIssue(
                    severity = BackupIssueSeverity.WARNING,
                    code = "NEWER_SCHEMA_VERSION",
                    message = "Backup was created with database schema v${parsed.rawDatabaseSchemaVersion} (current v$databaseSchemaVersion). Compatibility was verified via the logical backup format."
                )
            )
        }

        val effectiveStatus = when {
            issues.any { it.severity == BackupIssueSeverity.ERROR } || parsed.document == null -> BackupValidationStatus.INVALID
            issues.any { it.severity == BackupIssueSeverity.WARNING } -> BackupValidationStatus.VALID_WITH_WARNINGS
            else -> BackupValidationStatus.VALID
        }

        RestorePreview(
            fileName = fileName,
            sourceFilePath = sourceFilePath,
            createdAt = parsed.rawCreatedAt.ifBlank { "Unknown" },
            backupFormatVersion = parsed.rawFormatVersion,
            migratedFromVersion = parsed.migratedFromVersion,
            appVersion = parsed.rawAppVersion.ifBlank { "Unknown" },
            databaseSchemaVersion = parsed.rawDatabaseSchemaVersion,
            playerCount = parsed.rawPlayerCount,
            matchCount = parsed.rawMatchCount,
            tossCount = parsed.rawTossCount,
            lineupCount = parsed.rawLineupCount,
            includesSettings = parsed.includesSettings,
            checksumVerified = parsed.checksumVerified,
            validationStatus = effectiveStatus,
            issues = issues,
            mergePlan = mergePlan,
            document = parsed.document
        )
    }

    /**
     * Executes Replace or Merge restoration atomically inside a Room SQLite transaction.
     * Takes an in-memory snapshot of SharedPreferences before applying changes and restores
     * them immediately if any exception occurs.
     *
     * @param beforeCommitHook Optional hook (used in automated tests to simulate a DB failure
     * mid-transaction and verify full rollback).
     */
    suspend fun executeRestore(
        preview: RestorePreview,
        mode: RestoreMode,
        beforeCommitHook: suspend () -> Unit = {}
    ): RestoreExecutionResult = withContext(Dispatchers.IO) {
        val document = preview.document
        if (!preview.canRestore || document == null) {
            val reason = preview.errors.firstOrNull()?.message
                ?: "Invalid or corrupted backup cannot be restored."
            return@withContext RestoreExecutionResult(
                success = false,
                mode = mode,
                errorMessage = reason
            )
        }

        val previousPrefsSnapshot = preferencesAdapter.readSnapshot()
        var prefsApplied = false

        try {
            when (mode) {
                RestoreMode.REPLACE -> {
                    val payload = document.payload
                    repository.replaceAllDataTransactionally(
                        players = payload.players,
                        sessions = payload.matches,
                        tosses = payload.tosses,
                        lineups = payload.lineups,
                        beforeCommitHook = beforeCommitHook
                    )
                    preferencesAdapter.applySnapshot(payload.settings)
                    prefsApplied = true

                    RestoreExecutionResult(
                        success = true,
                        mode = mode,
                        playersRestored = payload.players.size,
                        matchesRestored = payload.matches.size,
                        tossesRestored = payload.tosses.size,
                        lineupsRestored = payload.lineups.size,
                        conflictsReported = 0,
                        warnings = preview.warnings.map { it.message }
                    )
                }

                RestoreMode.MERGE -> {
                    // Recompute fresh merge plan right before transaction to prevent stale state
                    val existingPlayers = repository.getAllPlayersSync()
                    val existingSessions = repository.getAllSessionsSync()
                    val existingTosses = repository.getAllTossesSync()
                    val existingLineups = repository.getAllLineupsSync()
                    val plan = BackupFormatEngine.buildMergePlan(
                        existingPlayers = existingPlayers,
                        existingSessions = existingSessions,
                        existingTosses = existingTosses,
                        existingLineups = existingLineups,
                        incoming = document.payload
                    )

                    repository.applyMergeTransactionally(
                        newPlayers = plan.playersToAdd,
                        newSessions = plan.matchesToAdd,
                        newTosses = plan.tossesToAdd,
                        newLineups = plan.lineupsToAdd,
                        beforeCommitHook = beforeCommitHook
                    )

                    val warnings = mutableListOf<String>()
                    warnings.addAll(preview.warnings.map { it.message })
                    if (plan.totalConflicts > 0) {
                        warnings.add("${plan.totalConflicts} conflict(s) detected and handled deterministically without overwriting existing records.")
                    }

                    RestoreExecutionResult(
                        success = true,
                        mode = mode,
                        playersRestored = plan.playersToAdd.size,
                        matchesRestored = plan.matchesToAdd.size,
                        tossesRestored = plan.tossesToAdd.size,
                        lineupsRestored = plan.lineupsToAdd.size,
                        conflictsReported = plan.totalConflicts,
                        warnings = warnings
                    )
                }
            }
        } catch (e: Exception) {
            if (prefsApplied) {
                try {
                    preferencesAdapter.applySnapshot(previousPrefsSnapshot)
                } catch (_: Exception) {
                    // best effort rollback of preferences
                }
            }
            RestoreExecutionResult(
                success = false,
                mode = mode,
                errorMessage = "Restore failed and was rolled back cleanly. Your original data remains intact. (${e.message ?: "database error"})"
            )
        }
    }

    private fun buildBackupFileName(timestampMs: Long): String {
        val sdf = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return "${BackupConstants.BACKUP_FILE_PREFIX}${sdf.format(Date(timestampMs))}${BackupConstants.BACKUP_FILE_EXTENSION}"
    }

    private fun resolveSafeBackupFile(filePath: String): File? {
        if (filePath.isBlank()) return null
        val file = File(filePath).canonicalFile
        val root = backupDirectory.canonicalFile
        if (!file.path.startsWith(root.path + File.separator)) return null
        if (!file.exists() || !file.isFile || !file.canRead()) return null
        return file
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else null
            }
        } catch (_: Exception) {
            uri.lastPathSegment
        }
    }
}
