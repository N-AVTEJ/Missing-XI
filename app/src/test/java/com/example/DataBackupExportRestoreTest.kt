package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.LineupEntity
import com.example.data.model.PlayerEntity
import com.example.data.model.SessionEntity
import com.example.data.model.TossEntity
import com.example.data.repository.AppRepository
import com.example.util.BackupConstants
import com.example.util.BackupFormatEngine
import com.example.util.BackupIssueSeverity
import com.example.util.BackupPreferencesAdapter
import com.example.util.BackupPreferencesSnapshot
import com.example.util.BackupRestoreCoordinator
import com.example.util.BackupValidationStatus
import com.example.util.FairnessMode
import com.example.util.FairnessSettings
import com.example.util.GeneratedTeam
import com.example.util.MatchTossEngine
import com.example.util.RestoreMode
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/**
 * In-memory BackupPreferencesAdapter for deterministic backup/restore/rollback verification.
 */
private class FakePreferencesAdapter(
    var current: BackupPreferencesSnapshot = BackupPreferencesSnapshot(),
    var lastMs: Long? = null,
    var lastFile: String? = null
) : BackupPreferencesAdapter {
    override fun readSnapshot(): BackupPreferencesSnapshot = current
    override fun applySnapshot(snapshot: BackupPreferencesSnapshot) {
        current = snapshot
    }
    override fun readLastSuccessfulBackupMs(): Long? = lastMs
    override fun readLastBackupFileName(): String? = lastFile
    override fun recordLastSuccessfulBackup(timestampMs: Long, fileName: String) {
        lastMs = timestampMs
        lastFile = fileName
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DataBackupExportRestoreTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repository: AppRepository
    private lateinit var backupDir: File
    private lateinit var prefsAdapter: FakePreferencesAdapter
    private lateinit var coordinator: BackupRestoreCoordinator

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = AppRepository(
            lineupDao = db.lineupDao(),
            tossDao = db.tossDao(),
            playerDao = db.playerDao(),
            sessionDao = db.sessionDao(),
            database = db
        )
        backupDir = File(context.cacheDir, "test_backups_${System.nanoTime()}").apply { mkdirs() }
        prefsAdapter = FakePreferencesAdapter()
        coordinator = BackupRestoreCoordinator(
            context = context,
            repository = repository,
            preferencesAdapter = prefsAdapter,
            backupDirectory = backupDir,
            appVersion = "1.0",
            databaseSchemaVersion = AppDatabase.SCHEMA_VERSION
        )
    }

    @After
    fun tearDown() {
        db.close()
        backupDir.deleteRecursively()
    }

    private fun buildSampleFixture(): Quadruple {
        val p1 = PlayerEntity(
            id = "p-1",
            displayName = "Rahul",
            nickname = "Skipper",
            skillRating = 9,
            isFavorite = true,
            isArchived = false,
            createdAt = 1_700_000_000_000L,
            lastUsedAt = 1_700_050_000_000L,
            updatedAt = 1_700_050_000_000L,
            matchesPlayed = 2,
            matchesAsJoker = 1
        )
        val p2 = PlayerEntity(
            id = "p-2",
            displayName = "Arjun",
            skillRating = 7,
            isArchived = false,
            createdAt = 1_700_000_001_000L,
            lastUsedAt = 1_700_050_000_000L,
            updatedAt = 1_700_050_000_000L
        )
        val p3 = PlayerEntity(
            id = "p-3",
            displayName = "Kiran",
            skillRating = 6,
            isArchived = true,
            createdAt = 1_700_000_002_000L,
            lastUsedAt = 1_700_040_000_000L,
            updatedAt = 1_700_045_000_000L
        )
        val p4 = PlayerEntity(
            id = "p-4",
            displayName = "Naveen",
            skillRating = 8,
            isArchived = false,
            createdAt = 1_700_000_003_000L,
            lastUsedAt = 1_700_050_000_000L,
            updatedAt = 1_700_050_000_000L
        )
        val p5 = PlayerEntity(
            id = "p-5",
            displayName = "Varun",
            skillRating = 5,
            isArchived = false,
            createdAt = 1_700_000_004_000L,
            lastUsedAt = 1_700_050_000_000L,
            updatedAt = 1_700_050_000_000L
        )

        val teamsJson = MatchTossEngine.serializeTeamsJson(
            teams = listOf(
                GeneratedTeam(1, "Team A", listOf("Rahul", "Kiran"), listOf("p-1", "p-3"), 15, 7.5, 9, 6),
                GeneratedTeam(2, "Team B", listOf("Arjun", "Naveen"), listOf("p-2", "p-4"), 15, 7.5, 8, 7)
            ),
            joker = "Varun",
            jokerId = "p-5"
        )

        val match1 = SessionEntity(
            matchId = "match-001",
            matchNumber = 1,
            playerIdsJson = JSONArray(listOf("Rahul", "Kiran", "Arjun", "Naveen", "Varun")).toString(),
            teamCount = 2,
            timestamp = 1_700_050_000_000L,
            completedAt = 1_700_050_500_000L,
            matchStatus = "COMPLETED",
            finalTeamsJson = teamsJson,
            overallFairnessScore = 91.5,
            fairnessRating = "Excellent",
            teammateVarietyScore = 90.0,
            opponentVarietyScore = 92.0,
            teamStrengthScore = 95.0,
            jokerFairnessScore = 89.0,
            fairnessProfile = "Strict",
            fairnessThresholdUsed = 85.0,
            qualityGateOutcome = "PASSED",
            lockedPlayerIdsJson = JSONArray(listOf("p-1")).toString(),
            fixedGroupsJson = "[]",
            excludedPlayerIdsJson = "[]",
            excludedPlayerNamesJson = "[]",
            wasManuallyEdited = true,
            originalArrangementJson = teamsJson,
            latestTossChoice = "Heads",
            latestTossResult = "Heads",
            latestTossWon = true,
            totalEligiblePlayers = 5,
            teammatePenalty = 1,
            opponentPenalty = 2,
            teamStrengthDifference = 0,
            hasFairnessBreakdown = true
        )

        val toss1 = TossEntity(
            tossUuid = "toss-001-a1",
            matchId = "match-001",
            attemptNumber = 1,
            choice = "Tails",
            result = "Heads",
            hasWon = false,
            selectedBy = "USER",
            status = "COMPLETED",
            timestamp = 1_700_050_100_000L
        )
        val toss2 = TossEntity(
            tossUuid = "toss-001-a2",
            matchId = "match-001",
            attemptNumber = 2,
            choice = "Heads",
            result = "Heads",
            hasWon = true,
            selectedBy = "USER",
            status = "COMPLETED",
            timestamp = 1_700_050_200_000L
        )

        val lineup = LineupEntity(
            teamName = "Weekend XI",
            formation = "4-3-3",
            sportType = "Football",
            playersJson = "Rahul,Arjun,Kiran",
            timestamp = 1_700_040_000_000L
        )

        val prefs = BackupPreferencesSnapshot(
            fairnessSettings = FairnessSettings(
                minimumOverallFairnessScore = 85.0,
                maximumTeamStrengthDifference = 1,
                maximumTeammatePenalty = 2,
                maximumOpponentPenalty = 3,
                maxAdditionalGenerationAttempts = 8,
                fairnessMode = FairnessMode.STRICT
            ),
            previousJokersHistory = listOf("Varun", "Arjun"),
            currentCycleJokers = listOf("Varun"),
            currentJoker = "Varun",
            pitchThemeColor = "Neon Blue"
        )

        return Quadruple(listOf(p1, p2, p3, p4, p5), listOf(match1), listOf(toss1, toss2), listOf(lineup), prefs)
    }

    private suspend fun seed(fixture: Quadruple) {
        fixture.players.forEach { repository.insertPlayer(it) }
        fixture.matches.forEach { repository.insertSession(it) }
        fixture.tosses.forEach { repository.insertToss(it) }
        fixture.lineups.forEach { repository.insertLineup(it) }
        prefsAdapter.applySnapshot(fixture.prefs)
    }

    private data class Quadruple(
        val players: List<PlayerEntity>,
        val matches: List<SessionEntity>,
        val tosses: List<TossEntity>,
        val lineups: List<LineupEntity>,
        val prefs: BackupPreferencesSnapshot
    )

    // Scenario 1: Export a backup with no players or matches
    @Test
    fun test01_exportEmptyDatabase() = runTest {
        val creation = coordinator.createLocalBackup(createdAtMs = 1_700_000_000_000L)
        assertTrue(creation.success)
        assertNotNull(creation.fileInfo)
        assertNotNull(creation.jsonContent)

        val root = JSONObject(creation.jsonContent!!)
        assertEquals("missing-xi", root.getString("appIdentifier"))
        assertEquals(BackupConstants.CURRENT_BACKUP_FORMAT_VERSION, root.getInt("backupFormatVersion"))
        assertEquals(0, root.getJSONArray("players").length())
        assertEquals(0, root.getJSONArray("matches").length())
        assertEquals(0, root.getJSONArray("tosses").length())
        assertTrue(root.getString("checksum").length == 64)
        assertNotNull(coordinator.getLastSuccessfulBackupMs())

        val preview = coordinator.inspectBackupForRestore(creation.jsonContent!!, "empty.json")
        assertEquals(BackupValidationStatus.VALID, preview.validationStatus)
        assertTrue(preview.checksumVerified)
        assertTrue(preview.canRestore)
    }

    // Scenario 2, 3 & 4: Export backup with multiple players, matches, Joker assignments, and toss history
    @Test
    fun test02_03_04_exportWithPlayersMatchesJokerAndTosses() = runTest {
        seed(buildSampleFixture())
        val creation = coordinator.createLocalBackup(createdAtMs = 1_700_100_000_000L)
        assertTrue(creation.success)
        val json = creation.jsonContent!!
        val root = JSONObject(json)

        assertEquals(5, root.getJSONArray("players").length())
        assertEquals(1, root.getJSONArray("matches").length())
        assertEquals(2, root.getJSONArray("tosses").length())
        assertEquals(1, root.getJSONArray("lineups").length())

        // Verify Joker assignment preserved inside match snapshot & joker rotation prefs
        val matchJson = root.getJSONArray("matches").getJSONObject(0)
        val parsedTeams = MatchTossEngine.parseTeamsJsonWithMetadata(matchJson.getString("finalTeamsJson"))
        assertEquals("Varun", parsedTeams.jokerName)
        assertEquals("p-5", parsedTeams.jokerId)
        assertEquals("Varun", root.getJSONObject("settings").getString("currentJoker"))

        // Verify toss history attempts preserved
        val tossArr = root.getJSONArray("tosses")
        assertEquals(1, tossArr.getJSONObject(0).getInt("attemptNumber"))
        assertEquals("Tails", tossArr.getJSONObject(0).getString("choice"))
        assertEquals(2, tossArr.getJSONObject(1).getInt("attemptNumber"))
        assertEquals(true, tossArr.getJSONObject(1).getBoolean("hasWon"))

        // Verify relationshipHistory section populated
        val rel = root.getJSONObject("relationshipHistory")
        assertTrue(rel.getJSONObject("teammatePairCounts").length() > 0)
        assertTrue(rel.getJSONObject("opponentPairCounts").length() > 0)

        // Verify no secrets/API keys leaked
        assertFalse(json.contains("GEMINI_API_KEY", ignoreCase = true))
        assertFalse(json.contains("apiKey", ignoreCase = true))
    }

    // Scenario 5: Restore a valid backup into an empty database + full fidelity verification
    @Test
    fun test05_restoreValidBackupIntoEmptyDatabase() = runTest {
        val fixture = buildSampleFixture()
        seed(fixture)
        val backupJson = coordinator.createLocalBackup().jsonContent!!

        // Wipe DB & reset preferences to simulate fresh install recovery
        repository.replaceAllDataTransactionally(emptyList(), emptyList(), emptyList(), emptyList())
        prefsAdapter.applySnapshot(BackupPreferencesSnapshot())
        assertEquals(0, repository.getAllPlayersSync().size)
        assertEquals(0, repository.getAllSessionsSync().size)
        assertEquals(0, repository.getAllTossesSync().size)

        val preview = coordinator.inspectBackupForRestore(backupJson, "recovery.json")
        assertEquals(BackupValidationStatus.VALID, preview.validationStatus)
        assertEquals(5, preview.playerCount)
        assertEquals(1, preview.matchCount)
        assertEquals(2, preview.tossCount)

        val result = coordinator.executeRestore(preview, RestoreMode.REPLACE)
        assertTrue(result.success)
        assertEquals(5, result.playersRestored)
        assertEquals(1, result.matchesRestored)
        assertEquals(2, result.tossesRestored)

        // Field-for-field consistency check
        val restoredPlayers = repository.getAllPlayersSync().associateBy { it.id }
        assertEquals("Rahul", restoredPlayers["p-1"]?.displayName)
        assertEquals(9, restoredPlayers["p-1"]?.skillRating)
        assertEquals("Skipper", restoredPlayers["p-1"]?.nickname)
        assertEquals(true, restoredPlayers["p-3"]?.isArchived)

        val restoredMatch = repository.getSessionByMatchId("match-001")
        assertNotNull(restoredMatch)
        assertEquals(91.5, restoredMatch!!.overallFairnessScore, 0.001)
        assertEquals("Strict", restoredMatch.fairnessProfile)
        assertEquals(true, restoredMatch.wasManuallyEdited)
        assertEquals("COMPLETED", restoredMatch.matchStatus)
        assertEquals(true, restoredMatch.latestTossWon)

        val restoredTosses = repository.getTossesForMatchSync("match-001")
        assertEquals(2, restoredTosses.size)
        assertEquals("toss-001-a1", restoredTosses[0].tossUuid)
        assertEquals("toss-001-a2", restoredTosses[1].tossUuid)

        val restoredPrefs = prefsAdapter.readSnapshot()
        assertEquals(FairnessMode.STRICT, restoredPrefs.fairnessSettings.fairnessMode)
        assertEquals(85.0, restoredPrefs.fairnessSettings.minimumOverallFairnessScore, 0.001)
        assertEquals("Varun", restoredPrefs.currentJoker)
        assertEquals("Neon Blue", restoredPrefs.pitchThemeColor)
    }

    // Scenario 6: Replace existing data with a valid backup
    @Test
    fun test06_replaceExistingDataWithValidBackup() = runTest {
        val fixture = buildSampleFixture()
        seed(fixture)
        val backupJson = coordinator.createLocalBackup().jsonContent!!

        // Replace live DB with different data
        repository.replaceAllDataTransactionally(
            players = listOf(PlayerEntity(id = "old-1", displayName = "Temporary", skillRating = 3)),
            sessions = listOf(SessionEntity(matchId = "old-match", playerIdsJson = "[]", teamCount = 2)),
            tosses = listOf(TossEntity(tossUuid = "old-toss", matchId = "old-match", choice = "Heads", result = "Tails", hasWon = false)),
            lineups = emptyList()
        )

        val preview = coordinator.inspectBackupForRestore(backupJson, "replace.json")
        val result = coordinator.executeRestore(preview, RestoreMode.REPLACE)
        assertTrue(result.success)

        assertNull(repository.getPlayerById("old-1"))
        assertNull(repository.getSessionByMatchId("old-match"))
        assertEquals(5, repository.getAllPlayersSync().size)
        assertEquals(1, repository.getAllSessionsSync().size)
        assertEquals(2, repository.getAllTossesSync().size)
    }

    // Scenario 7 & 15: Merge overlapping player IDs (conflict reported, no blind name merge, no duplicate matches/tosses)
    @Test
    fun test07_15_mergeOverlappingIdsAndPreventDuplicates() = runTest {
        val fixture = buildSampleFixture()
        seed(fixture)

        // Build incoming backup with:
        // - p-1 SAME id, DIFFERENT skillRating (conflict -> keep local)
        // - p-2 SAME id, IDENTICAL fields (skip duplicate)
        // - p-99 DIFFERENT id, SAME displayName "Rahul" (do NOT blindly merge by name; report & keep distinct!)
        // - p-100 NEW player
        // - match-001 IDENTICAL match (skip duplicate)
        // - match-002 NEW match referencing p-1, p-2, p-99, p-100
        // - toss-001-a1 IDENTICAL toss (skip duplicate)
        // - toss-001-a2-dup DIFFERENT uuid but SAME matchId & attemptNumber #2 (skip duplicate attempt!)
        // - toss-002-a1 NEW toss for match-002
        val p1Conflict = fixture.players[0].copy(skillRating = 4) // conflicts with local 9
        val p2Identical = fixture.players[1]
        val p99SameNameDiffId = PlayerEntity(id = "p-99", displayName = "Rahul", skillRating = 6)
        val p100New = PlayerEntity(id = "p-100", displayName = "Vikram", skillRating = 8)

        val match2TeamsJson = MatchTossEngine.serializeTeamsJson(
            teams = listOf(
                GeneratedTeam(1, "Team A", listOf("Rahul", "Vikram"), listOf("p-1", "p-100"), 17, 8.5, 9, 8),
                GeneratedTeam(2, "Team B", listOf("Arjun", "Rahul"), listOf("p-2", "p-99"), 13, 6.5, 7, 6)
            ),
            joker = null
        )
        val match2 = SessionEntity(
            matchId = "match-002",
            matchNumber = 2,
            playerIdsJson = "[]",
            teamCount = 2,
            finalTeamsJson = match2TeamsJson,
            matchStatus = "COMPLETED",
            overallFairnessScore = 82.0,
            fairnessRating = "Good",
            hasFairnessBreakdown = true
        )
        val tossDupAttempt = TossEntity(
            tossUuid = "toss-001-a2-different-uuid",
            matchId = "match-001",
            attemptNumber = 2,
            choice = "Heads",
            result = "Heads",
            hasWon = true
        )
        val toss2New = TossEntity(
            tossUuid = "toss-002-a1",
            matchId = "match-002",
            attemptNumber = 1,
            choice = "Tails",
            result = "Tails",
            hasWon = true
        )

        val incomingPlayers = listOf(
            p1Conflict,
            p2Identical,
            fixture.players[2],
            fixture.players[3],
            fixture.players[4],
            p99SameNameDiffId,
            p100New
        )
        val incomingDoc = BackupFormatEngine.createDocument(
            payload = com.example.util.BackupPayload(
                players = incomingPlayers,
                matches = listOf(fixture.matches[0], match2),
                tosses = listOf(fixture.tosses[0], tossDupAttempt, toss2New),
                lineups = emptyList(),
                settings = BackupPreferencesSnapshot(),
                relationshipHistory = BackupFormatEngine.rebuildPairCountsFromSessions(
                    listOf(fixture.matches[0], match2),
                    incomingPlayers
                )
            ),
            appVersion = "1.0",
            databaseSchemaVersion = AppDatabase.SCHEMA_VERSION
        )
        val incomingJson = BackupFormatEngine.serializeDocument(incomingDoc).getOrThrow()

        val preview = coordinator.inspectBackupForRestore(incomingJson, "merge.json")
        assertTrue(preview.canRestore)
        val plan = preview.mergePlan!!
        assertEquals(2, plan.playersToAdd.size) // p-99 and p-100
        assertEquals(4, plan.playersIdenticalSkipped) // p-2, p-3, p-4, p-5
        assertEquals(2, plan.playerConflicts.size) // p-1 field conflict + p-99 same-name-different-ID notice
        assertEquals(1, plan.matchesToAdd.size) // match-002
        assertEquals(1, plan.matchesIdenticalSkipped) // match-001
        assertEquals(1, plan.tossesToAdd.size) // toss-002-a1
        assertEquals(2, plan.tossesSkippedDuplicate) // toss-001-a1 + toss-001-a2-different-uuid (same match+attempt)

        val exec1 = coordinator.executeRestore(preview, RestoreMode.MERGE)
        assertTrue(exec1.success)
        assertEquals(2, exec1.conflictsReported)

        // Verify local p-1 retained skillRating=9 (NOT overwritten!)
        assertEquals(9, repository.getPlayerById("p-1")?.skillRating)
        // Verify p-99 kept separate (NOT blindly merged with p-1 by name!)
        assertEquals("Rahul", repository.getPlayerById("p-99")?.displayName)
        assertEquals(7, repository.getAllPlayersSync().size)
        assertEquals(2, repository.getAllSessionsSync().size)
        assertEquals(3, repository.getAllTossesSync().size)

        // Re-running merge a second time must create ZERO duplicate matches or toss attempts
        val exec2 = coordinator.executeRestore(preview, RestoreMode.MERGE)
        assertTrue(exec2.success)
        assertEquals(0, exec2.matchesRestored)
        assertEquals(0, exec2.tossesRestored)
        assertEquals(2, repository.getAllSessionsSync().size)
        assertEquals(3, repository.getAllTossesSync().size)
    }

    // Scenario 8: Restore a corrupted JSON file
    @Test
    fun test08_rejectCorruptedJsonFile() = runTest {
        seed(buildSampleFixture())
        val preview = coordinator.inspectBackupForRestore("{not valid json!!!", "corrupt.json")
        assertEquals(BackupValidationStatus.INVALID, preview.validationStatus)
        assertFalse(preview.canRestore)
        assertTrue(preview.errors.any { it.code == "INVALID_JSON" })

        val result = coordinator.executeRestore(preview, RestoreMode.REPLACE)
        assertFalse(result.success)
        assertEquals(5, repository.getAllPlayersSync().size)
    }

    // Scenario 9: Restore a backup with an invalid checksum
    @Test
    fun test09_rejectInvalidChecksum() = runTest {
        seed(buildSampleFixture())
        val json = coordinator.createLocalBackup().jsonContent!!
        val tampered = JSONObject(json)
        // Tamper with a player's skill rating without updating checksum
        tampered.getJSONArray("players").getJSONObject(0).put("skillRating", 1)

        val preview = coordinator.inspectBackupForRestore(tampered.toString(), "tampered.json")
        assertEquals(BackupValidationStatus.INVALID, preview.validationStatus)
        assertFalse(preview.checksumVerified)
        assertFalse(preview.canRestore)
        assertTrue(preview.errors.any { it.code == "CHECKSUM_MISMATCH" })

        val result = coordinator.executeRestore(preview, RestoreMode.REPLACE)
        assertFalse(result.success)
        assertEquals(9, repository.getPlayerById("p-1")?.skillRating)
    }

    // Scenario 10: Restore an unsupported future backup version
    @Test
    fun test10_rejectUnsupportedFutureBackupVersion() = runTest {
        seed(buildSampleFixture())
        val json = coordinator.createLocalBackup().jsonContent!!
        val futureObj = JSONObject(json).apply { put("backupFormatVersion", 99) }

        val preview = coordinator.inspectBackupForRestore(futureObj.toString(), "future.json")
        assertEquals(BackupValidationStatus.INVALID, preview.validationStatus)
        assertFalse(preview.canRestore)
        assertTrue(preview.errors.any { it.code == "UNSUPPORTED_FUTURE_VERSION" })
        assertTrue(preview.errors.first().message.contains("v99"))
    }

    // Scenario 11: Restore an older supported backup version (v1 -> v2 migration)
    @Test
    fun test11_migrateAndRestoreOlderV1Backup() = runTest {
        val v1Players = JSONArray().put(
            JSONObject().apply {
                put("id", "v1-p1")
                put("displayName", "Aarav")
                put("skillRating", 7)
                put("isArchived", false)
                put("createdAt", 1_690_000_000_000L)
            }
        )
        val v1Sessions = JSONArray().put(
            JSONObject().apply {
                put("matchId", "v1-m1")
                put("teamCount", 2)
                put("playerIdsJson", "[\"Aarav\"]")
                put("timestamp", 1_690_000_100_000L)
                put("matchStatus", "COMPLETED")
                put("overallFairnessScore", 80.0)
                put("fairnessRating", "Good")
                put("hasFairnessBreakdown", true)
            }
        )
        val v1Tosses = JSONArray().put(
            JSONObject().apply {
                put("tossUuid", "v1-t1")
                put("matchId", "v1-m1")
                put("attemptNumber", 1)
                put("choice", "Heads")
                put("result", "Heads")
                put("hasWon", true)
                put("timestamp", 1_690_000_200_000L)
            }
        )
        val v1Settings = JSONObject().apply {
            put(
                "fairnessSettings",
                JSONObject().apply {
                    put("fairnessMode", "RELAXED")
                    put("minimumOverallFairnessScore", 50.0)
                    put("maximumTeamStrengthDifference", 3)
                    put("maximumTeammatePenalty", 8)
                    put("maximumOpponentPenalty", 8)
                    put("maxAdditionalGenerationAttempts", 3)
                }
            )
            put("pitchThemeColor", "Crimson Hot")
        }

        val v1Root = JSONObject().apply {
            put("appIdentifier", "missing-xi")
            put("backupFormatVersion", 1)
            put("createdAt", "2026-01-15T12:00:00.000Z")
            put("appVersion", "0.9")
            put("databaseSchemaVersion", 9)
            put("players", v1Players)
            put("sessions", v1Sessions)
            put("tosses", v1Tosses)
            put("settings", v1Settings)
        }

        val preview = coordinator.inspectBackupForRestore(v1Root.toString(), "legacy_v1.json")
        assertEquals(BackupValidationStatus.VALID_WITH_WARNINGS, preview.validationStatus)
        assertEquals(1, preview.migratedFromVersion)
        assertTrue(preview.canRestore)
        assertTrue(preview.warnings.any { it.code == "MIGRATED_FROM_V1" })

        val exec = coordinator.executeRestore(preview, RestoreMode.REPLACE)
        assertTrue(exec.success)
        assertEquals("Aarav", repository.getPlayerById("v1-p1")?.displayName)
        assertNotNull(repository.getSessionByMatchId("v1-m1"))
        assertEquals(1, repository.getTossesForMatchSync("v1-m1").size)
        assertEquals(FairnessMode.RELAXED, prefsAdapter.readSnapshot().fairnessSettings.fairnessMode)
        assertEquals("Crimson Hot", prefsAdapter.readSnapshot().pitchThemeColor)
    }

    // Scenario 12: Restore with broken player or match references
    @Test
    fun test12_rejectBrokenPlayerAndMatchReferences() = runTest {
        val orphanToss = TossEntity(
            tossUuid = "orphan-toss",
            matchId = "non-existent-match",
            attemptNumber = 1,
            choice = "Heads",
            result = "Tails",
            hasWon = false
        )
        val brokenTeamsJson = MatchTossEngine.serializeTeamsJson(
            teams = listOf(GeneratedTeam(1, "Team A", listOf("Ghost"), listOf("ghost-player-id"))),
            joker = null
        )
        val matchWithDanglingPlayer = SessionEntity(
            matchId = "match-broken",
            playerIdsJson = "[]",
            teamCount = 1,
            finalTeamsJson = brokenTeamsJson
        )
        val doc = BackupFormatEngine.createDocument(
            payload = com.example.util.BackupPayload(
                players = emptyList(),
                matches = listOf(matchWithDanglingPlayer),
                tosses = listOf(orphanToss),
                lineups = emptyList(),
                settings = BackupPreferencesSnapshot(),
                relationshipHistory = com.example.util.BackupRelationshipHistory()
            ),
            appVersion = "1.0",
            databaseSchemaVersion = AppDatabase.SCHEMA_VERSION
        )
        // Build raw JSON bypassing export-time check so we verify restore-time rejection
        val canonicalPayload = BackupFormatEngine.buildCanonicalPayloadObject(doc.payload)
        val raw = JSONObject().apply {
            put("appIdentifier", "missing-xi")
            put("backupFormatVersion", BackupConstants.CURRENT_BACKUP_FORMAT_VERSION)
            put("createdAt", doc.createdAt)
            put("appVersion", doc.appVersion)
            put("databaseSchemaVersion", doc.databaseSchemaVersion)
            put("checksum", BackupFormatEngine.sha256Hex(canonicalPayload.toString()))
            put("players", canonicalPayload.getJSONArray("players"))
            put("matches", canonicalPayload.getJSONArray("matches"))
            put("tosses", canonicalPayload.getJSONArray("tosses"))
            put("lineups", canonicalPayload.getJSONArray("lineups"))
            put("settings", canonicalPayload.getJSONObject("settings"))
            put("relationshipHistory", canonicalPayload.getJSONObject("relationshipHistory"))
        }

        val preview = coordinator.inspectBackupForRestore(raw.toString(), "broken_refs.json")
        assertEquals(BackupValidationStatus.INVALID, preview.validationStatus)
        assertFalse(preview.canRestore)
        assertTrue(preview.issues.any { it.severity == BackupIssueSeverity.ERROR && it.code == "BROKEN_PLAYER_REFERENCE" })
        assertTrue(preview.issues.any { it.severity == BackupIssueSeverity.ERROR && it.code == "BROKEN_MATCH_REFERENCE" })
    }

    // Scenarios 13 & 14: Simulate DB failure mid-restoration and confirm original DB stays intact
    @Test
    fun test13_14_simulatedDatabaseFailureRollsBackCompletely() = runTest {
        val originalFixture = buildSampleFixture()
        seed(originalFixture)

        // Create a different valid backup to attempt restoring
        val incomingPlayer = PlayerEntity(id = "new-99", displayName = "Replacement", skillRating = 4)
        val incomingDoc = BackupFormatEngine.createDocument(
            payload = com.example.util.BackupPayload(
                players = listOf(incomingPlayer),
                matches = emptyList(),
                tosses = emptyList(),
                lineups = emptyList(),
                settings = BackupPreferencesSnapshot(
                    fairnessSettings = FairnessSettings(fairnessMode = FairnessMode.RELAXED),
                    pitchThemeColor = "Crimson Hot"
                ),
                relationshipHistory = com.example.util.BackupRelationshipHistory()
            ),
            appVersion = "1.0",
            databaseSchemaVersion = AppDatabase.SCHEMA_VERSION
        )
        val incomingJson = BackupFormatEngine.serializeDocument(incomingDoc).getOrThrow()
        val preview = coordinator.inspectBackupForRestore(incomingJson, "incoming.json")
        assertTrue(preview.canRestore)

        // Inject failure right before commit inside Room transaction!
        val result = coordinator.executeRestore(
            preview = preview,
            mode = RestoreMode.REPLACE,
            beforeCommitHook = { throw IOException("Simulated SQLite disk full error") }
        )
        assertFalse(result.success)
        assertTrue(result.errorMessage!!.contains("rolled back", ignoreCase = true))

        // Confirm original database & preferences remain 100% intact
        assertEquals(5, repository.getAllPlayersSync().size)
        assertEquals("Rahul", repository.getPlayerById("p-1")?.displayName)
        assertNull(repository.getPlayerById("new-99"))
        assertEquals(1, repository.getAllSessionsSync().size)
        assertEquals("match-001", repository.getAllSessionsSync().first().matchId)
        assertEquals(2, repository.getAllTossesSync().size)
        assertEquals(1, repository.getAllLineupsSync().size)
        assertEquals(FairnessMode.STRICT, prefsAdapter.readSnapshot().fairnessSettings.fairnessMode)
        assertEquals("Neon Blue", prefsAdapter.readSnapshot().pitchThemeColor)
    }

    // Extra validation: reject unknown top-level fields instead of silently accepting them
    @Test
    fun test_rejectUnknownTopLevelFields() = runTest {
        seed(buildSampleFixture())
        val json = coordinator.createLocalBackup().jsonContent!!
        val obj = JSONObject(json).apply { put("unexpectedSecretField", "value") }
        val preview = coordinator.inspectBackupForRestore(obj.toString(), "unknown.json")
        assertEquals(BackupValidationStatus.INVALID, preview.validationStatus)
        assertTrue(preview.errors.any { it.code == "UNKNOWN_TOP_LEVEL_FIELDS" })
    }
}
