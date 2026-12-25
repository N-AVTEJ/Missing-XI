package com.example.util

import com.example.data.model.LineupEntity
import com.example.data.model.PlayerEntity
import com.example.data.model.SessionEntity
import com.example.data.model.TossEntity
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Pure Kotlin serializer, checksum verifier, validator, migrator (v1 -> v2),
 * and deterministic merge planner for Missing XI versioned JSON backups.
 */
object BackupFormatEngine {

    private val ALLOWED_TOP_LEVEL_KEYS_V2 = setOf(
        "appIdentifier",
        "backupFormatVersion",
        "createdAt",
        "appVersion",
        "databaseSchemaVersion",
        "checksum",
        "players",
        "matches",
        "tosses",
        "lineups",
        "settings",
        "relationshipHistory"
    )

    private val ALLOWED_TOP_LEVEL_KEYS_V1 = setOf(
        "appIdentifier",
        "backupFormatVersion",
        "createdAt",
        "appVersion",
        "databaseSchemaVersion",
        "checksum",
        "players",
        "sessions",
        "tosses",
        "lineups",
        "settings"
    )

    private val ALLOWED_SETTINGS_KEYS = setOf(
        "fairnessSettings",
        "previousJokersHistory",
        "currentCycleJokers",
        "currentJoker",
        "pitchThemeColor"
    )

    private val ALLOWED_FAIRNESS_KEYS = setOf(
        "fairnessMode",
        "minimumOverallFairnessScore",
        "maximumTeamStrengthDifference",
        "maximumTeammatePenalty",
        "maximumOpponentPenalty",
        "maxAdditionalGenerationAttempts"
    )

    private val ALLOWED_RELATIONSHIP_KEYS = setOf(
        "teammatePairCounts",
        "opponentPairCounts"
    )

    fun formatIsoUtc(timestampMs: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date(timestampMs))
    }

    fun parseIsoUtcToMillis(iso: String): Long? {
        if (iso.isBlank()) return null
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'"
        )
        for (pattern in patterns) {
            try {
                val sdf = SimpleDateFormat(pattern, Locale.US)
                sdf.timeZone = TimeZone.getTimeZone("UTC")
                sdf.isLenient = false
                val parsed = sdf.parse(iso)
                if (parsed != null) return parsed.time
            } catch (_: Exception) {
                // try next pattern
            }
        }
        return null
    }

    fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = digest.digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val hex = (b.toInt() and 0xFF).toString(16)
            if (hex.length == 1) sb.append('0')
            sb.append(hex)
        }
        return sb.toString()
    }

    /**
     * Produces a canonical JSON string for a payload with deterministic ordering of every
     * collection and map key so SHA-256 checksums are completely reproducible.
     */
    fun buildCanonicalPayloadObject(payload: BackupPayload): JSONObject {
        val root = JSONObject()
        val playersArr = JSONArray()
        payload.players.sortedBy { it.id }.forEach { playersArr.put(playerToJson(it)) }
        root.put("players", playersArr)

        val matchesArr = JSONArray()
        payload.matches.sortedBy { it.matchId }.forEach { matchesArr.put(matchToJson(it)) }
        root.put("matches", matchesArr)

        val tossesArr = JSONArray()
        payload.tosses.sortedWith(
            compareBy<TossEntity> { it.matchId }
                .thenBy { it.attemptNumber }
                .thenBy { it.timestamp }
                .thenBy { it.tossUuid }
        ).forEach { tossesArr.put(tossToJson(it)) }
        root.put("tosses", tossesArr)

        val lineupsArr = JSONArray()
        payload.lineups.sortedWith(
            compareBy<LineupEntity> { it.timestamp }
                .thenBy { it.teamName }
                .thenBy { it.formation }
        ).forEach { lineupsArr.put(lineupToJson(it)) }
        root.put("lineups", lineupsArr)

        root.put("settings", settingsToJson(payload.settings))
        root.put("relationshipHistory", relationshipHistoryToJson(payload.relationshipHistory))
        return root
    }

    fun computePayloadChecksum(payload: BackupPayload): String {
        val canonicalPayload = buildCanonicalPayloadObject(payload)
        return sha256Hex(canonicalPayload.toString())
    }

    /**
     * Builds a validated v2 BackupDocument with deterministic SHA-256 checksum.
     */
    fun createDocument(
        payload: BackupPayload,
        appVersion: String,
        databaseSchemaVersion: Int,
        createdAtMs: Long = System.currentTimeMillis()
    ): BackupDocument {
        val normalizedPayload = normalizePayload(payload)
        val checksum = computePayloadChecksum(normalizedPayload)
        return BackupDocument(
            appIdentifier = BackupConstants.APP_IDENTIFIER,
            backupFormatVersion = BackupConstants.CURRENT_BACKUP_FORMAT_VERSION,
            createdAt = formatIsoUtc(createdAtMs),
            appVersion = appVersion,
            databaseSchemaVersion = databaseSchemaVersion,
            checksum = checksum,
            payload = normalizedPayload
        )
    }

    private fun normalizePayload(payload: BackupPayload): BackupPayload {
        return payload.copy(
            players = payload.players.sortedBy { it.id },
            matches = payload.matches.sortedBy { it.matchId },
            tosses = payload.tosses.sortedWith(
                compareBy<TossEntity> { it.matchId }
                    .thenBy { it.attemptNumber }
                    .thenBy { it.timestamp }
                    .thenBy { it.tossUuid }
            ),
            lineups = payload.lineups.sortedWith(
                compareBy<LineupEntity> { it.timestamp }
                    .thenBy { it.teamName }
                    .thenBy { it.formation }
            ),
            relationshipHistory = BackupRelationshipHistory(
                teammatePairCounts = payload.relationshipHistory.teammatePairCounts
                    .filter { it.key.isNotBlank() && it.value > 0 }
                    .toSortedMap(),
                opponentPairCounts = payload.relationshipHistory.opponentPairCounts
                    .filter { it.key.isNotBlank() && it.value > 0 }
                    .toSortedMap()
            )
        )
    }

    /**
     * Serializes a v2 BackupDocument into formatted JSON suitable for storage & export.
     * Validates structural integrity and checksum before returning JSON.
     */
    fun serializeDocument(document: BackupDocument): Result<String> {
        val validationIssues = validatePayload(document.payload, isExport = true)
        val errors = validationIssues.filter { it.severity == BackupIssueSeverity.ERROR }
        if (errors.isNotEmpty()) {
            return Result.failure(
                IllegalStateException(
                    "Backup validation failed before export: ${errors.joinToString("; ") { it.message }}"
                )
            )
        }

        val canonicalPayload = buildCanonicalPayloadObject(document.payload)
        val expectedChecksum = sha256Hex(canonicalPayload.toString())
        val finalChecksum = expectedChecksum

        val root = JSONObject()
        root.put("appIdentifier", BackupConstants.APP_IDENTIFIER)
        root.put("backupFormatVersion", BackupConstants.CURRENT_BACKUP_FORMAT_VERSION)
        root.put("createdAt", document.createdAt)
        root.put("appVersion", document.appVersion)
        root.put("databaseSchemaVersion", document.databaseSchemaVersion)
        root.put("checksum", finalChecksum)
        root.put("players", canonicalPayload.getJSONArray("players"))
        root.put("matches", canonicalPayload.getJSONArray("matches"))
        root.put("tosses", canonicalPayload.getJSONArray("tosses"))
        root.put("lineups", canonicalPayload.getJSONArray("lineups"))
        root.put("settings", canonicalPayload.getJSONObject("settings"))
        root.put("relationshipHistory", canonicalPayload.getJSONObject("relationshipHistory"))

        return Result.success(root.toString(2))
    }

    /**
     * Strictly parses, verifies checksum, migrates supported older versions (v1 -> v2),
     * rejects unsupported future versions, rejects unknown fields, and validates referential integrity.
     */
    fun parseAndValidate(jsonString: String): BackupParseResult {
        if (jsonString.isBlank()) {
            return invalidResult(
                code = "EMPTY_FILE",
                message = "The selected backup file is empty."
            )
        }

        val root = try {
            JSONObject(jsonString)
        } catch (e: Exception) {
            return invalidResult(
                code = "INVALID_JSON",
                message = "Backup file is not valid JSON or appears corrupted: ${e.message ?: "parse error"}"
            )
        }

        val issues = mutableListOf<BackupIssue>()

        val appIdentifier = root.optString("appIdentifier", "")
        if (appIdentifier != BackupConstants.APP_IDENTIFIER) {
            return invalidResult(
                code = "WRONG_APP_ID",
                message = if (appIdentifier.isBlank()) {
                    "Missing application identifier. Expected '${BackupConstants.APP_IDENTIFIER}'."
                } else {
                    "Invalid application identifier '$appIdentifier'. Expected '${BackupConstants.APP_IDENTIFIER}'."
                }
            )
        }

        if (!root.has("backupFormatVersion") || root.isNull("backupFormatVersion")) {
            return invalidResult(
                code = "MISSING_FORMAT_VERSION",
                message = "Backup file is missing 'backupFormatVersion'."
            )
        }

        val formatVersion = try {
            val raw = root.get("backupFormatVersion")
            when (raw) {
                is Number -> raw.toInt()
                else -> throw IllegalArgumentException("not an integer")
            }
        } catch (_: Exception) {
            return invalidResult(
                code = "INVALID_FORMAT_VERSION",
                message = "Backup format version must be a valid integer."
            )
        }

        val rawCreatedAt = root.optString("createdAt", "")
        val rawAppVersion = root.optString("appVersion", "")
        val rawSchemaVersion = root.optInt("databaseSchemaVersion", 0)

        if (formatVersion < BackupConstants.MIN_SUPPORTED_BACKUP_FORMAT_VERSION) {
            return BackupParseResult(
                document = null,
                status = BackupValidationStatus.INVALID,
                issues = listOf(
                    BackupIssue(
                        severity = BackupIssueSeverity.ERROR,
                        code = "UNSUPPORTED_OLD_VERSION",
                        message = "Backup format version v$formatVersion is too old and no longer supported."
                    )
                ),
                rawCreatedAt = rawCreatedAt,
                rawFormatVersion = formatVersion,
                rawAppVersion = rawAppVersion,
                rawDatabaseSchemaVersion = rawSchemaVersion
            )
        }

        if (formatVersion > BackupConstants.CURRENT_BACKUP_FORMAT_VERSION) {
            return BackupParseResult(
                document = null,
                status = BackupValidationStatus.INVALID,
                issues = listOf(
                    BackupIssue(
                        severity = BackupIssueSeverity.ERROR,
                        code = "UNSUPPORTED_FUTURE_VERSION",
                        message = "Unsupported future backup format version v$formatVersion. " +
                            "This version of Missing XI supports up to v${BackupConstants.CURRENT_BACKUP_FORMAT_VERSION}. " +
                            "Please update the app to restore this backup."
                    )
                ),
                rawCreatedAt = rawCreatedAt,
                rawFormatVersion = formatVersion,
                rawAppVersion = rawAppVersion,
                rawDatabaseSchemaVersion = rawSchemaVersion
            )
        }

        if (rawCreatedAt.isBlank() || parseIsoUtcToMillis(rawCreatedAt) == null) {
            issues.add(
                BackupIssue(
                    severity = BackupIssueSeverity.ERROR,
                    code = "INVALID_CREATED_AT",
                    message = "Backup 'createdAt' timestamp is missing or not a valid ISO 8601 UTC timestamp."
                )
            )
        }

        // Strict check for unknown top-level keys
        val allowedKeys = if (formatVersion == 1) ALLOWED_TOP_LEVEL_KEYS_V1 else ALLOWED_TOP_LEVEL_KEYS_V2
        val unknownTopKeys = root.keys().asSequence().filter { it !in allowedKeys }.sorted().toList()
        if (unknownTopKeys.isNotEmpty()) {
            issues.add(
                BackupIssue(
                    severity = BackupIssueSeverity.ERROR,
                    code = "UNKNOWN_TOP_LEVEL_FIELDS",
                    message = "Backup contains unknown or unsupported top-level fields: ${unknownTopKeys.joinToString(", ")}."
                )
            )
        }

        val migratedFromVersion: Int? = if (formatVersion == 1) 1 else null
        val checksumVerified: Boolean
        val payload: BackupPayload?

        if (formatVersion == 1) {
            val migrationResult = parseAndMigrateV1(root, issues)
            payload = migrationResult.first
            checksumVerified = migrationResult.second
            if (payload != null) {
                issues.add(
                    BackupIssue(
                        severity = BackupIssueSeverity.WARNING,
                        code = "MIGRATED_FROM_V1",
                        message = "Older backup format v1 detected and automatically migrated to v${BackupConstants.CURRENT_BACKUP_FORMAT_VERSION} for preview."
                    )
                )
            }
        } else {
            val v2Result = parseV2(root, issues)
            payload = v2Result.first
            checksumVerified = v2Result.second
        }

        if (payload != null) {
            issues.addAll(validatePayload(payload, isExport = false))
        }

        val hasErrors = issues.any { it.severity == BackupIssueSeverity.ERROR }
        val hasWarnings = issues.any { it.severity == BackupIssueSeverity.WARNING }
        val status = when {
            hasErrors || payload == null -> BackupValidationStatus.INVALID
            hasWarnings -> BackupValidationStatus.VALID_WITH_WARNINGS
            else -> BackupValidationStatus.VALID
        }

        val document = if (!hasErrors && payload != null) {
            val normalized = normalizePayload(payload)
            BackupDocument(
                appIdentifier = BackupConstants.APP_IDENTIFIER,
                backupFormatVersion = BackupConstants.CURRENT_BACKUP_FORMAT_VERSION,
                createdAt = rawCreatedAt,
                appVersion = rawAppVersion.ifBlank { "unknown" },
                databaseSchemaVersion = rawSchemaVersion,
                checksum = computePayloadChecksum(normalized),
                payload = normalized
            )
        } else {
            null
        }

        return BackupParseResult(
            document = document,
            status = status,
            issues = issues,
            migratedFromVersion = migratedFromVersion,
            checksumVerified = checksumVerified,
            rawCreatedAt = rawCreatedAt,
            rawFormatVersion = formatVersion,
            rawAppVersion = rawAppVersion,
            rawDatabaseSchemaVersion = rawSchemaVersion,
            rawPlayerCount = payload?.players?.size ?: 0,
            rawMatchCount = payload?.matches?.size ?: 0,
            rawTossCount = payload?.tosses?.size ?: 0,
            rawLineupCount = payload?.lineups?.size ?: 0,
            includesSettings = root.has("settings") && !root.isNull("settings")
        )
    }

    private fun parseV2(
        root: JSONObject,
        issues: MutableList<BackupIssue>
    ): Pair<BackupPayload?, Boolean> {
        val requiredCollections = listOf("players", "matches", "tosses", "settings")
        val missing = requiredCollections.filter { !root.has(it) || root.isNull(it) }
        if (missing.isNotEmpty()) {
            issues.add(
                BackupIssue(
                    severity = BackupIssueSeverity.ERROR,
                    code = "MISSING_COLLECTIONS",
                    message = "Backup is missing required sections: ${missing.joinToString(", ")}."
                )
            )
            return null to false
        }

        val declaredChecksum = root.optString("checksum", "")
        if (declaredChecksum.isBlank()) {
            issues.add(
                BackupIssue(
                    severity = BackupIssueSeverity.ERROR,
                    code = "MISSING_CHECKSUM",
                    message = "Backup file is missing its integrity checksum."
                )
            )
            return null to false
        }

        val players = parsePlayersArray(root.optJSONArray("players"), issues) ?: return null to false
        val matches = parseMatchesArray(root.optJSONArray("matches"), issues) ?: return null to false
        val tosses = parseTossesArray(root.optJSONArray("tosses"), issues) ?: return null to false
        val lineups = if (root.has("lineups") && !root.isNull("lineups")) {
            parseLineupsArray(root.optJSONArray("lineups"), issues) ?: return null to false
        } else {
            emptyList()
        }
        val settings = parseSettingsObject(root.optJSONObject("settings"), issues) ?: return null to false
        val relationshipHistory = if (root.has("relationshipHistory") && !root.isNull("relationshipHistory")) {
            parseRelationshipHistory(root.optJSONObject("relationshipHistory"), issues) ?: return null to false
        } else {
            BackupRelationshipHistory()
        }

        val payload = normalizePayload(
            BackupPayload(
                players = players,
                matches = matches,
                tosses = tosses,
                lineups = lineups,
                settings = settings,
                relationshipHistory = relationshipHistory
            )
        )

        val computedChecksum = computePayloadChecksum(payload)
        val checksumMatches = computedChecksum.equals(declaredChecksum, ignoreCase = true)
        if (!checksumMatches) {
            issues.add(
                BackupIssue(
                    severity = BackupIssueSeverity.ERROR,
                    code = "CHECKSUM_MISMATCH",
                    message = "Backup checksum verification failed. The file may have been altered or corrupted."
                )
            )
        }
        return payload to checksumMatches
    }

    /**
     * Migrates a supported legacy v1 backup (which used `sessions` instead of `matches`,
     * optional `lineups`, optional `relationshipHistory`, and simpler match metadata)
     * into the canonical v2 BackupPayload.
     */
    private fun parseAndMigrateV1(
        root: JSONObject,
        issues: MutableList<BackupIssue>
    ): Pair<BackupPayload?, Boolean> {
        val missing = listOf("players", "sessions", "tosses", "settings")
            .filter { !root.has(it) || root.isNull(it) }
        if (missing.isNotEmpty()) {
            issues.add(
                BackupIssue(
                    severity = BackupIssueSeverity.ERROR,
                    code = "MISSING_V1_COLLECTIONS",
                    message = "Legacy v1 backup is missing required sections: ${missing.joinToString(", ")}."
                )
            )
            return null to false
        }

        val players = parsePlayersArray(root.optJSONArray("players"), issues) ?: return null to false
        val matches = parseMatchesArray(root.optJSONArray("sessions"), issues) ?: return null to false
        val tosses = parseTossesArray(root.optJSONArray("tosses"), issues) ?: return null to false
        val lineups = if (root.has("lineups") && !root.isNull("lineups")) {
            parseLineupsArray(root.optJSONArray("lineups"), issues) ?: return null to false
        } else {
            emptyList()
        }
        val settings = parseSettingsObject(root.optJSONObject("settings"), issues) ?: return null to false

        // Rebuild relationship history canonically from v1 matches
        val rebuiltPairs = rebuildPairCountsFromSessions(matches, players)

        // Optional checksum check on v1 if declared (v1 hash covers players/sessions/tosses/settings)
        val declaredChecksum = root.optString("checksum", "")
        var checksumVerified = false
        if (declaredChecksum.isNotBlank()) {
            val v1Canonical = JSONObject().apply {
                put("players", JSONArray().apply { players.sortedBy { it.id }.forEach { put(playerToJson(it)) } })
                put("sessions", JSONArray().apply { matches.sortedBy { it.matchId }.forEach { put(matchToJson(it)) } })
                put(
                    "tosses",
                    JSONArray().apply {
                        tosses.sortedWith(
                            compareBy<TossEntity> { it.matchId }
                                .thenBy { it.attemptNumber }
                                .thenBy { it.timestamp }
                                .thenBy { it.tossUuid }
                        ).forEach { put(tossToJson(it)) }
                    }
                )
                put("settings", settingsToJson(settings))
            }
            val computedV1 = sha256Hex(v1Canonical.toString())
            if (computedV1.equals(declaredChecksum, ignoreCase = true)) {
                checksumVerified = true
            } else {
                issues.add(
                    BackupIssue(
                        severity = BackupIssueSeverity.ERROR,
                        code = "CHECKSUM_MISMATCH",
                        message = "Legacy v1 backup checksum verification failed. File may be corrupted."
                    )
                )
            }
        } else {
            issues.add(
                BackupIssue(
                    severity = BackupIssueSeverity.WARNING,
                    code = "V1_NO_CHECKSUM",
                    message = "Legacy v1 backup did not include a checksum; structural validation was applied."
                )
            )
        }

        val migratedPayload = normalizePayload(
            BackupPayload(
                players = players,
                matches = matches,
                tosses = tosses,
                lineups = lineups,
                settings = settings,
                relationshipHistory = rebuiltPairs
            )
        )
        return migratedPayload to checksumVerified
    }

    /**
     * Validates duplicate IDs, required fields, rating bounds, and referential integrity
     * across players, matches, and toss attempts.
     */
    fun validatePayload(payload: BackupPayload, isExport: Boolean): List<BackupIssue> {
        val issues = mutableListOf<BackupIssue>()
        val playerIds = mutableSetOf<String>()
        val matchIds = mutableSetOf<String>()
        val tossUuids = mutableSetOf<String>()
        val tossAttemptKeys = mutableSetOf<Pair<String, Int>>()

        // Validate players
        for (player in payload.players) {
            if (player.id.isBlank()) {
                issues.add(
                    BackupIssue(
                        BackupIssueSeverity.ERROR,
                        "BLANK_PLAYER_ID",
                        "A player record is missing a valid stable ID."
                    )
                )
                continue
            }
            if (!playerIds.add(player.id)) {
                issues.add(
                    BackupIssue(
                        BackupIssueSeverity.ERROR,
                        "DUPLICATE_PLAYER_ID",
                        "Duplicate player ID '${player.id}' (${player.displayName}) detected."
                    )
                )
            }
            if (player.displayName.isBlank()) {
                issues.add(
                    BackupIssue(
                        BackupIssueSeverity.ERROR,
                        "BLANK_PLAYER_NAME",
                        "Player '${player.id}' has an empty display name."
                    )
                )
            }
            if (player.skillRating !in 1..10) {
                issues.add(
                    BackupIssue(
                        BackupIssueSeverity.ERROR,
                        "INVALID_SKILL_RATING",
                        "Player '${player.displayName}' has out-of-range skill rating (${player.skillRating}). Expected 1–10."
                    )
                )
            }
        }

        // Validate matches & player references
        for (match in payload.matches) {
            if (match.matchId.isBlank()) {
                issues.add(
                    BackupIssue(
                        BackupIssueSeverity.ERROR,
                        "BLANK_MATCH_ID",
                        "A match record is missing a valid matchId."
                    )
                )
                continue
            }
            if (!matchIds.add(match.matchId)) {
                issues.add(
                    BackupIssue(
                        BackupIssueSeverity.ERROR,
                        "DUPLICATE_MATCH_ID",
                        "Duplicate match ID '${match.matchId}' detected."
                    )
                )
            }
            if (match.teamCount < 1) {
                issues.add(
                    BackupIssue(
                        BackupIssueSeverity.ERROR,
                        "INVALID_TEAM_COUNT",
                        "Match '${match.matchId}' has invalid teamCount (${match.teamCount})."
                    )
                )
            }

            // Referential integrity check for teams, jokerId, and excludedPlayerIdsJson
            if (match.finalTeamsJson.isNotBlank()) {
                val parsed = parseTeamsSnapshotStrict(match.finalTeamsJson)
                if (parsed == null) {
                    issues.add(
                        BackupIssue(
                            BackupIssueSeverity.ERROR,
                            "CORRUPT_FINAL_TEAMS_JSON",
                            "Match '${match.matchId}' contains malformed team arrangement JSON."
                        )
                    )
                } else {
                    val referencedIds = mutableListOf<String>()
                    parsed.teams.forEach { t -> referencedIds.addAll(t.playerIds.filter { it.isNotBlank() }) }
                    parsed.jokerId?.takeIf { it.isNotBlank() }?.let { referencedIds.add(it) }

                    val danglingPlayerIds = referencedIds.filter { it !in playerIds }.distinct()
                    if (danglingPlayerIds.isNotEmpty()) {
                        issues.add(
                            BackupIssue(
                                severity = if (isExport) BackupIssueSeverity.WARNING else BackupIssueSeverity.ERROR,
                                code = "BROKEN_PLAYER_REFERENCE",
                                message = "Match '${match.matchId}' references missing player ID(s): ${danglingPlayerIds.joinToString(", ")}."
                            )
                        )
                    }
                }
            }

            if (match.excludedPlayerIdsJson.isNotBlank() && match.excludedPlayerIdsJson != "[]") {
                try {
                    val arr = JSONArray(match.excludedPlayerIdsJson)
                    val missingExcluded = mutableListOf<String>()
                    for (i in 0 until arr.length()) {
                        val refId = arr.optString(i, "")
                        if (refId.isNotBlank() && refId !in playerIds) {
                            missingExcluded.add(refId)
                        }
                    }
                    if (missingExcluded.isNotEmpty()) {
                        issues.add(
                            BackupIssue(
                                severity = if (isExport) BackupIssueSeverity.WARNING else BackupIssueSeverity.ERROR,
                                code = "BROKEN_EXCLUDED_PLAYER_REFERENCE",
                                message = "Match '${match.matchId}' excluded player reference(s) missing: ${missingExcluded.joinToString(", ")}."
                            )
                        )
                    }
                } catch (_: Exception) {
                    issues.add(
                        BackupIssue(
                            BackupIssueSeverity.ERROR,
                            "CORRUPT_EXCLUDED_JSON",
                            "Match '${match.matchId}' has malformed excludedPlayerIdsJson."
                        )
                    )
                }
            }
        }

        // Validate tosses & match references
        for (toss in payload.tosses) {
            if (toss.tossUuid.isBlank()) {
                issues.add(
                    BackupIssue(
                        BackupIssueSeverity.ERROR,
                        "BLANK_TOSS_ID",
                        "A toss record is missing a valid tossUuid."
                    )
                )
                continue
            }
            if (!tossUuids.add(toss.tossUuid)) {
                issues.add(
                    BackupIssue(
                        BackupIssueSeverity.ERROR,
                        "DUPLICATE_TOSS_ID",
                        "Duplicate toss UUID '${toss.tossUuid}' detected."
                    )
                )
            }
            if (toss.attemptNumber < 1) {
                issues.add(
                    BackupIssue(
                        BackupIssueSeverity.ERROR,
                        "INVALID_TOSS_ATTEMPT",
                        "Toss '${toss.tossUuid}' has invalid attemptNumber (${toss.attemptNumber})."
                    )
                )
            }
            val validFaces = setOf("heads", "tails")
            if (toss.choice.trim().lowercase(Locale.US) !in validFaces ||
                toss.result.trim().lowercase(Locale.US) !in validFaces
            ) {
                issues.add(
                    BackupIssue(
                        BackupIssueSeverity.ERROR,
                        "INVALID_TOSS_VALUE",
                        "Toss '${toss.tossUuid}' has invalid choice/result ('${toss.choice}' / '${toss.result}')."
                    )
                )
            }
            if (toss.matchId.isNotBlank() && toss.matchId != "standalone") {
                if (toss.matchId !in matchIds) {
                    issues.add(
                        BackupIssue(
                            severity = if (isExport) BackupIssueSeverity.WARNING else BackupIssueSeverity.ERROR,
                            code = "BROKEN_MATCH_REFERENCE",
                            message = "Toss '${toss.tossUuid}' references missing match ID '${toss.matchId}'."
                        )
                    )
                }
                val attemptKey = toss.matchId to toss.attemptNumber
                if (!tossAttemptKeys.add(attemptKey)) {
                    issues.add(
                        BackupIssue(
                            BackupIssueSeverity.ERROR,
                            "DUPLICATE_TOSS_ATTEMPT",
                            "Duplicate toss attempt #${toss.attemptNumber} for match '${toss.matchId}'."
                        )
                    )
                }
            }
        }

        // Validate fairness settings ranges
        val fs = payload.settings.fairnessSettings
        if (fs.minimumOverallFairnessScore < 0.0 || fs.minimumOverallFairnessScore > 100.0) {
            issues.add(
                BackupIssue(
                    BackupIssueSeverity.ERROR,
                    "INVALID_FAIRNESS_SCORE_THRESHOLD",
                    "Fairness setting minimumOverallFairnessScore (${fs.minimumOverallFairnessScore}) must be within 0–100."
                )
            )
        }

        // Validate pair history entries
        val allPairMaps = listOf(
            "teammate" to payload.relationshipHistory.teammatePairCounts,
            "opponent" to payload.relationshipHistory.opponentPairCounts
        )
        for ((kind, map) in allPairMaps) {
            for ((pairKey, count) in map) {
                if (pairKey.isBlank() || count < 0) {
                    issues.add(
                        BackupIssue(
                            BackupIssueSeverity.ERROR,
                            "INVALID_PAIR_HISTORY",
                            "Invalid $kind pair history entry ('$pairKey': $count)."
                        )
                    )
                }
            }
        }

        return issues
    }

    /**
     * Builds a deterministic merge preview plan comparing incoming backup records against
     * current local database records strictly by stable unique ID (never merging blindly by name).
     */
    fun buildMergePlan(
        existingPlayers: List<PlayerEntity>,
        existingSessions: List<SessionEntity>,
        existingTosses: List<TossEntity>,
        existingLineups: List<LineupEntity>,
        incoming: BackupPayload
    ): MergePlanPreview {
        val existingPlayersById = existingPlayers.associateBy { it.id }
        val existingNamesByNormalized = existingPlayers.groupBy { it.displayName.trim().lowercase(Locale.US) }

        val playersToAdd = mutableListOf<PlayerEntity>()
        var playersIdenticalSkipped = 0
        val playerConflicts = mutableListOf<MergeConflictRecord>()

        for (candidate in incoming.players) {
            val local = existingPlayersById[candidate.id]
            if (local == null) {
                val sameNameLocals = existingNamesByNormalized[candidate.displayName.trim().lowercase(Locale.US)]
                if (!sameNameLocals.isNullOrEmpty()) {
                    // Never blindly merge by player name: preserve distinct ID and report clearly.
                    playerConflicts.add(
                        MergeConflictRecord(
                            entityType = "Player",
                            recordId = candidate.id,
                            title = candidate.displayName,
                            reason = "Another local player already uses the name '${candidate.displayName}' with a different ID (${sameNameLocals.first().id}).",
                            resolution = "Kept separate by stable ID (not merged by name); backup player will be added as a distinct record."
                        )
                    )
                }
                playersToAdd.add(candidate)
            } else if (arePlayersEquivalent(local, candidate)) {
                playersIdenticalSkipped++
            } else {
                playerConflicts.add(
                    MergeConflictRecord(
                        entityType = "Player",
                        recordId = candidate.id,
                        title = "${local.displayName} vs ${candidate.displayName}",
                        reason = "Conflicting fields for player ID '${candidate.id}' " +
                            "(local: '${local.displayName}', skill ${local.skillRating}, archived=${local.isArchived} | " +
                            "backup: '${candidate.displayName}', skill ${candidate.skillRating}, archived=${candidate.isArchived}).",
                        resolution = "Keep existing local player record; conflicting backup record reported and skipped."
                    )
                )
            }
        }

        val combinedPlayerIds = existingPlayersById.keys + playersToAdd.map { it.id }.toSet()

        val existingSessionsByMatchId = existingSessions.associateBy { it.matchId }
        val matchesToAdd = mutableListOf<SessionEntity>()
        var matchesIdenticalSkipped = 0
        val matchConflicts = mutableListOf<MergeConflictRecord>()

        for (candidate in incoming.matches) {
            val local = existingSessionsByMatchId[candidate.matchId]
            if (local == null) {
                // Verify player referential integrity against combined player set
                val missingRefs = findMissingPlayerRefsInMatch(candidate, combinedPlayerIds)
                if (missingRefs.isNotEmpty()) {
                    matchConflicts.add(
                        MergeConflictRecord(
                            entityType = "Match",
                            recordId = candidate.matchId,
                            title = "Match #${candidate.matchNumber ?: "?"}",
                            reason = "References missing player ID(s): ${missingRefs.joinToString(", ")}.",
                            resolution = "Skipped unmergeable match to preserve referential integrity."
                        )
                    )
                } else {
                    matchesToAdd.add(candidate)
                }
            } else if (areSessionsEquivalent(local, candidate)) {
                matchesIdenticalSkipped++
            } else {
                matchConflicts.add(
                    MergeConflictRecord(
                        entityType = "Match",
                        recordId = candidate.matchId,
                        title = "Match #${local.matchNumber ?: candidate.matchNumber ?: "?"}",
                        reason = "Conflicting match data for matchId '${candidate.matchId}' " +
                            "(local status=${local.matchStatus}, edited=${local.wasManuallyEdited} | " +
                            "backup status=${candidate.matchStatus}, edited=${candidate.wasManuallyEdited}).",
                        resolution = "Keep existing local match record; conflicting backup match reported and skipped."
                    )
                )
            }
        }

        val combinedMatchIds = existingSessionsByMatchId.keys + matchesToAdd.map { it.matchId }.toSet()

        val existingTossUuids = existingTosses.map { it.tossUuid }.toMutableSet()
        val existingMatchAttempts = existingTosses
            .filter { it.matchId.isNotBlank() && it.matchId != "standalone" }
            .map { it.matchId to it.attemptNumber }
            .toMutableSet()

        val tossesToAdd = mutableListOf<TossEntity>()
        var tossesSkippedDuplicate = 0
        val tossConflicts = mutableListOf<MergeConflictRecord>()

        for (candidate in incoming.tosses) {
            if (candidate.tossUuid in existingTossUuids) {
                tossesSkippedDuplicate++
                continue
            }
            val isLinkedToMatch = candidate.matchId.isNotBlank() && candidate.matchId != "standalone"
            if (isLinkedToMatch && candidate.matchId !in combinedMatchIds) {
                tossConflicts.add(
                    MergeConflictRecord(
                        entityType = "Toss",
                        recordId = candidate.tossUuid,
                        title = "Attempt #${candidate.attemptNumber} (${candidate.choice} -> ${candidate.result})",
                        reason = "Referenced match '${candidate.matchId}' does not exist in local data or mergeable matches.",
                        resolution = "Skipped orphan toss record to preserve referential integrity."
                    )
                )
                continue
            }
            if (isLinkedToMatch && (candidate.matchId to candidate.attemptNumber) in existingMatchAttempts) {
                tossesSkippedDuplicate++
                continue
            }
            existingTossUuids.add(candidate.tossUuid)
            if (isLinkedToMatch) {
                existingMatchAttempts.add(candidate.matchId to candidate.attemptNumber)
            }
            tossesToAdd.add(candidate)
        }

        // Deduplicate lineups deterministically by canonical content signature
        val existingLineupKeys = existingLineups.map { lineupSignature(it) }.toMutableSet()
        val lineupsToAdd = mutableListOf<LineupEntity>()
        var lineupsSkippedDuplicate = 0
        for (lineup in incoming.lineups) {
            val sig = lineupSignature(lineup)
            if (existingLineupKeys.add(sig)) {
                lineupsToAdd.add(lineup)
            } else {
                lineupsSkippedDuplicate++
            }
        }

        // Rebuild canonical pair history cleanly from the merged match set (avoids double-counting!)
        val mergedPlayers = existingPlayers + playersToAdd
        val mergedSessions = existingSessions + matchesToAdd
        val rebuiltPairs = rebuildPairCountsFromSessions(mergedSessions, mergedPlayers)

        return MergePlanPreview(
            playersToAdd = playersToAdd,
            playersIdenticalSkipped = playersIdenticalSkipped,
            playerConflicts = playerConflicts,
            matchesToAdd = matchesToAdd,
            matchesIdenticalSkipped = matchesIdenticalSkipped,
            matchConflicts = matchConflicts,
            tossesToAdd = tossesToAdd,
            tossesSkippedDuplicate = tossesSkippedDuplicate,
            tossConflicts = tossConflicts,
            lineupsToAdd = lineupsToAdd,
            lineupsSkippedDuplicate = lineupsSkippedDuplicate,
            willUpdateSettings = false, // Merge preserves existing local global fairness & UI preferences
            mergedTeammatePairCounts = rebuiltPairs.teammatePairCounts,
            mergedOpponentPairCounts = rebuiltPairs.opponentPairCounts
        )
    }

    /**
     * Reconstructs canonical teammate and opponent pair counts strictly from persisted matches
     * so repeated merges or restores never double-count pair history.
     */
    fun rebuildPairCountsFromSessions(
        sessions: List<SessionEntity>,
        players: List<PlayerEntity>
    ): BackupRelationshipHistory {
        val uniqueIdByNormalizedName = players
            .groupBy { it.displayName.trim().lowercase(Locale.US) }
            .filterValues { it.size == 1 }
            .mapValues { it.value.first().id }

        var teammateCounts = emptyMap<String, Int>()
        var opponentCounts = emptyMap<String, Int>()

        val uniqueSessions = sessions
            .filter { it.finalTeamsJson.isNotBlank() }
            .distinctBy { it.matchId }
            .sortedBy { it.timestamp }

        for (session in uniqueSessions) {
            val snapshot = MatchTossEngine.parseTeamsJsonWithMetadata(session.finalTeamsJson)
            if (snapshot.teams.isEmpty()) continue
            val teamsStableKeys = snapshot.teams.map { team ->
                val rawKeys = if (team.playerIds.isNotEmpty()) {
                    team.playerIds.filter { it.isNotBlank() }
                } else {
                    team.players
                        .filter { it.isNotBlank() }
                        .map { name -> uniqueIdByNormalizedName[name.trim().lowercase(Locale.US)] ?: name }
                }
                rawKeys.distinct()
            }.filter { it.isNotEmpty() }

            if (teamsStableKeys.isNotEmpty()) {
                teammateCounts = TeammatePairTracker.updateTeammatePairCounts(teammateCounts, teamsStableKeys)
                // Only add opponent pairs where keys across teams are distinct
                val updatedOpponents = opponentCounts.toMutableMap()
                for (i in teamsStableKeys.indices) {
                    for (j in i + 1 until teamsStableKeys.size) {
                        for (a in teamsStableKeys[i]) {
                            for (b in teamsStableKeys[j]) {
                                if (a != b) {
                                    val pairKey = TeammatePairTracker.createPairKey(a, b)
                                    updatedOpponents[pairKey] = (updatedOpponents[pairKey] ?: 0) + 1
                                }
                            }
                        }
                    }
                }
                opponentCounts = updatedOpponents
            }
        }
        return BackupRelationshipHistory(
            teammatePairCounts = teammateCounts.toSortedMap(),
            opponentPairCounts = opponentCounts.toSortedMap()
        )
    }

    private fun findMissingPlayerRefsInMatch(
        match: SessionEntity,
        validPlayerIds: Set<String>
    ): List<String> {
        val missing = mutableSetOf<String>()
        if (match.finalTeamsJson.isNotBlank()) {
            val snapshot = parseTeamsSnapshotStrict(match.finalTeamsJson)
            if (snapshot != null) {
                snapshot.teams.forEach { team ->
                    team.playerIds.filter { it.isNotBlank() && it !in validPlayerIds }.forEach { missing.add(it) }
                }
                snapshot.jokerId?.takeIf { it.isNotBlank() && it !in validPlayerIds }?.let { missing.add(it) }
            }
        }
        if (match.excludedPlayerIdsJson.isNotBlank() && match.excludedPlayerIdsJson != "[]") {
            try {
                val arr = JSONArray(match.excludedPlayerIdsJson)
                for (i in 0 until arr.length()) {
                    val refId = arr.optString(i, "")
                    if (refId.isNotBlank() && refId !in validPlayerIds) {
                        missing.add(refId)
                    }
                }
            } catch (_: Exception) {
                // handled earlier by validatePayload
            }
        }
        return missing.sorted()
    }

    private fun arePlayersEquivalent(a: PlayerEntity, b: PlayerEntity): Boolean {
        return a.id == b.id &&
            a.displayName == b.displayName &&
            a.nickname == b.nickname &&
            a.skillRating == b.skillRating &&
            a.isArchived == b.isArchived &&
            a.isFavorite == b.isFavorite
    }

    private fun areSessionsEquivalent(a: SessionEntity, b: SessionEntity): Boolean {
        return a.matchId == b.matchId &&
            a.teamCount == b.teamCount &&
            a.finalTeamsJson == b.finalTeamsJson &&
            a.matchStatus == b.matchStatus &&
            a.wasManuallyEdited == b.wasManuallyEdited &&
            a.latestTossChoice == b.latestTossChoice &&
            a.latestTossResult == b.latestTossResult &&
            a.latestTossWon == b.latestTossWon &&
            a.overallFairnessScore == b.overallFairnessScore &&
            a.completedAt == b.completedAt
    }

    private fun lineupSignature(lineup: LineupEntity): String {
        return "${lineup.teamName}|${lineup.formation}|${lineup.sportType}|${lineup.playersJson}|${lineup.timestamp}"
    }

    private fun parseTeamsSnapshotStrict(json: String): MatchTossEngine.ParsedTeamsSnapshot? {
        return try {
            val root = JSONObject(json)
            if (!root.has("teams") || root.optJSONArray("teams") == null) return null
            MatchTossEngine.parseTeamsJsonWithMetadata(json)
        } catch (_: Exception) {
            null
        }
    }

    private fun invalidResult(code: String, message: String): BackupParseResult {
        return BackupParseResult(
            document = null,
            status = BackupValidationStatus.INVALID,
            issues = listOf(BackupIssue(BackupIssueSeverity.ERROR, code, message))
        )
    }

    // --- Entity JSON encoders/decoders (stable logical fields, no Room autoGen internals required) ---

    private fun playerToJson(p: PlayerEntity): JSONObject = JSONObject().apply {
        put("id", p.id)
        put("displayName", p.displayName)
        put("nickname", p.nickname ?: JSONObject.NULL)
        put("createdAt", p.createdAt)
        put("lastUsedAt", p.lastUsedAt)
        put("totalMatches", p.totalMatches)
        put("totalTimesJoker", p.totalTimesJoker)
        put("isFavorite", p.isFavorite)
        put("isArchived", p.isArchived)
        put("skillRating", p.skillRating)
        put("matchesPlayed", p.matchesPlayed)
        put("matchesAsJoker", p.matchesAsJoker)
        put("totalWins", p.totalWins)
        put("totalLosses", p.totalLosses)
        put("longestGapSincePlayed", p.longestGapSincePlayed)
        put("currentPlayStreak", p.currentPlayStreak)
        put("totalTeammates", p.totalTeammates)
        put("totalOpponents", p.totalOpponents)
        put("favoriteTeammateId", p.favoriteTeammateId ?: JSONObject.NULL)
        put("favoriteOpponentId", p.favoriteOpponentId ?: JSONObject.NULL)
        put("lastPlayedAt", p.lastPlayedAt)
        put("updatedAt", p.updatedAt)
    }

    private fun parsePlayersArray(
        arr: JSONArray?,
        issues: MutableList<BackupIssue>
    ): List<PlayerEntity>? {
        if (arr == null) {
            issues.add(
                BackupIssue(
                    BackupIssueSeverity.ERROR,
                    "INVALID_PLAYERS_SECTION",
                    "The 'players' section must be a JSON array."
                )
            )
            return null
        }
        val list = mutableListOf<PlayerEntity>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i)
            if (obj == null) {
                issues.add(
                    BackupIssue(
                        BackupIssueSeverity.ERROR,
                        "INVALID_PLAYER_ENTRY",
                        "Player entry at index $i is not a valid JSON object."
                    )
                )
                return null
            }
            if (!obj.has("id") || !obj.has("displayName")) {
                issues.add(
                    BackupIssue(
                        BackupIssueSeverity.ERROR,
                        "MISSING_PLAYER_FIELDS",
                        "Player entry at index $i is missing required 'id' or 'displayName'."
                    )
                )
                return null
            }
            list.add(
                PlayerEntity(
                    id = obj.optString("id", ""),
                    displayName = obj.optString("displayName", ""),
                    nickname = if (obj.has("nickname") && !obj.isNull("nickname")) obj.optString("nickname") else null,
                    createdAt = obj.optLong("createdAt", 0L),
                    lastUsedAt = obj.optLong("lastUsedAt", 0L),
                    totalMatches = obj.optInt("totalMatches", 0),
                    totalTimesJoker = obj.optInt("totalTimesJoker", 0),
                    isFavorite = obj.optBoolean("isFavorite", false),
                    isArchived = obj.optBoolean("isArchived", false),
                    skillRating = obj.optInt("skillRating", 5),
                    matchesPlayed = obj.optInt("matchesPlayed", 0),
                    matchesAsJoker = obj.optInt("matchesAsJoker", 0),
                    totalWins = obj.optInt("totalWins", 0),
                    totalLosses = obj.optInt("totalLosses", 0),
                    longestGapSincePlayed = obj.optLong("longestGapSincePlayed", 0L),
                    currentPlayStreak = obj.optInt("currentPlayStreak", 0),
                    totalTeammates = obj.optInt("totalTeammates", 0),
                    totalOpponents = obj.optInt("totalOpponents", 0),
                    favoriteTeammateId = if (obj.has("favoriteTeammateId") && !obj.isNull("favoriteTeammateId")) obj.optString("favoriteTeammateId") else null,
                    favoriteOpponentId = if (obj.has("favoriteOpponentId") && !obj.isNull("favoriteOpponentId")) obj.optString("favoriteOpponentId") else null,
                    lastPlayedAt = obj.optLong("lastPlayedAt", 0L),
                    updatedAt = obj.optLong("updatedAt", 0L)
                )
            )
        }
        return list
    }

    private fun matchToJson(s: SessionEntity): JSONObject = JSONObject().apply {
        put("matchId", s.matchId)
        put("matchNumber", s.matchNumber ?: JSONObject.NULL)
        put("playerIdsJson", s.playerIdsJson)
        put("teamCount", s.teamCount)
        put("timestamp", s.timestamp)
        put("completedAt", s.completedAt)
        put("matchStatus", s.matchStatus)
        put("finalTeamsJson", s.finalTeamsJson)
        put("overallFairnessScore", s.overallFairnessScore)
        put("fairnessRating", s.fairnessRating)
        put("teammateVarietyScore", s.teammateVarietyScore)
        put("opponentVarietyScore", s.opponentVarietyScore)
        put("teamStrengthScore", s.teamStrengthScore)
        put("jokerFairnessScore", s.jokerFairnessScore)
        put("fairnessProfile", s.fairnessProfile)
        put("settingsSnapshotJson", s.settingsSnapshotJson)
        put("fairnessThresholdUsed", s.fairnessThresholdUsed)
        put("qualityGateOutcome", s.qualityGateOutcome)
        put("lockedPlayerIdsJson", s.lockedPlayerIdsJson)
        put("fixedGroupsJson", s.fixedGroupsJson)
        put("excludedPlayerIdsJson", s.excludedPlayerIdsJson)
        put("excludedPlayerNamesJson", s.excludedPlayerNamesJson)
        put("wasManuallyEdited", s.wasManuallyEdited)
        put("originalArrangementJson", s.originalArrangementJson)
        put("latestTossChoice", s.latestTossChoice)
        put("latestTossResult", s.latestTossResult)
        put("latestTossWon", s.latestTossWon)
        put("totalEligiblePlayers", s.totalEligiblePlayers)
        put("teammatePenalty", s.teammatePenalty ?: JSONObject.NULL)
        put("opponentPenalty", s.opponentPenalty ?: JSONObject.NULL)
        put("teamStrengthDifference", s.teamStrengthDifference ?: JSONObject.NULL)
        put("hasFairnessBreakdown", s.hasFairnessBreakdown)
    }

    private fun parseMatchesArray(
        arr: JSONArray?,
        issues: MutableList<BackupIssue>
    ): List<SessionEntity>? {
        if (arr == null) {
            issues.add(
                BackupIssue(
                    BackupIssueSeverity.ERROR,
                    "INVALID_MATCHES_SECTION",
                    "The 'matches' section must be a JSON array."
                )
            )
            return null
        }
        val list = mutableListOf<SessionEntity>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i)
            if (obj == null) {
                issues.add(
                    BackupIssue(
                        BackupIssueSeverity.ERROR,
                        "INVALID_MATCH_ENTRY",
                        "Match entry at index $i is not a valid JSON object."
                    )
                )
                return null
            }
            if (!obj.has("matchId") || !obj.has("teamCount")) {
                issues.add(
                    BackupIssue(
                        BackupIssueSeverity.ERROR,
                        "MISSING_MATCH_FIELDS",
                        "Match entry at index $i is missing required 'matchId' or 'teamCount'."
                    )
                )
                return null
            }
            list.add(
                SessionEntity(
                    id = 0,
                    matchId = obj.optString("matchId", ""),
                    matchNumber = if (obj.has("matchNumber") && !obj.isNull("matchNumber")) obj.optInt("matchNumber") else null,
                    playerIdsJson = obj.optString("playerIdsJson", "[]"),
                    teamCount = obj.optInt("teamCount", 0),
                    timestamp = obj.optLong("timestamp", 0L),
                    completedAt = obj.optLong("completedAt", 0L),
                    matchStatus = obj.optString("matchStatus", "TEAMS_GENERATED"),
                    finalTeamsJson = obj.optString("finalTeamsJson", ""),
                    overallFairnessScore = obj.optDouble("overallFairnessScore", 0.0),
                    fairnessRating = obj.optString("fairnessRating", ""),
                    teammateVarietyScore = obj.optDouble("teammateVarietyScore", 0.0),
                    opponentVarietyScore = obj.optDouble("opponentVarietyScore", 0.0),
                    teamStrengthScore = obj.optDouble("teamStrengthScore", 0.0),
                    jokerFairnessScore = obj.optDouble("jokerFairnessScore", 0.0),
                    fairnessProfile = obj.optString("fairnessProfile", "Legacy Result"),
                    settingsSnapshotJson = obj.optString("settingsSnapshotJson", ""),
                    fairnessThresholdUsed = obj.optDouble("fairnessThresholdUsed", 70.0),
                    qualityGateOutcome = obj.optString("qualityGateOutcome", ""),
                    lockedPlayerIdsJson = obj.optString("lockedPlayerIdsJson", "[]"),
                    fixedGroupsJson = obj.optString("fixedGroupsJson", "[]"),
                    excludedPlayerIdsJson = obj.optString("excludedPlayerIdsJson", "[]"),
                    excludedPlayerNamesJson = obj.optString("excludedPlayerNamesJson", "[]"),
                    wasManuallyEdited = obj.optBoolean("wasManuallyEdited", false),
                    originalArrangementJson = obj.optString("originalArrangementJson", ""),
                    latestTossChoice = obj.optString("latestTossChoice", ""),
                    latestTossResult = obj.optString("latestTossResult", ""),
                    latestTossWon = obj.optBoolean("latestTossWon", false),
                    totalEligiblePlayers = obj.optInt("totalEligiblePlayers", 0),
                    teammatePenalty = if (obj.has("teammatePenalty") && !obj.isNull("teammatePenalty")) obj.optInt("teammatePenalty") else null,
                    opponentPenalty = if (obj.has("opponentPenalty") && !obj.isNull("opponentPenalty")) obj.optInt("opponentPenalty") else null,
                    teamStrengthDifference = if (obj.has("teamStrengthDifference") && !obj.isNull("teamStrengthDifference")) obj.optInt("teamStrengthDifference") else null,
                    hasFairnessBreakdown = obj.optBoolean("hasFairnessBreakdown", false)
                )
            )
        }
        return list
    }

    private fun tossToJson(t: TossEntity): JSONObject = JSONObject().apply {
        put("tossUuid", t.tossUuid)
        put("matchId", t.matchId)
        put("attemptNumber", t.attemptNumber)
        put("choice", t.choice)
        put("result", t.result)
        put("hasWon", t.hasWon)
        put("selectedBy", t.selectedBy)
        put("status", t.status)
        put("timestamp", t.timestamp)
    }

    private fun parseTossesArray(
        arr: JSONArray?,
        issues: MutableList<BackupIssue>
    ): List<TossEntity>? {
        if (arr == null) {
            issues.add(
                BackupIssue(
                    BackupIssueSeverity.ERROR,
                    "INVALID_TOSSES_SECTION",
                    "The 'tosses' section must be a JSON array."
                )
            )
            return null
        }
        val list = mutableListOf<TossEntity>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i)
            if (obj == null) {
                issues.add(
                    BackupIssue(
                        BackupIssueSeverity.ERROR,
                        "INVALID_TOSS_ENTRY",
                        "Toss entry at index $i is not a valid JSON object."
                    )
                )
                return null
            }
            if (!obj.has("tossUuid") || !obj.has("choice") || !obj.has("result")) {
                issues.add(
                    BackupIssue(
                        BackupIssueSeverity.ERROR,
                        "MISSING_TOSS_FIELDS",
                        "Toss entry at index $i is missing required 'tossUuid', 'choice', or 'result'."
                    )
                )
                return null
            }
            list.add(
                TossEntity(
                    id = 0,
                    tossUuid = obj.optString("tossUuid", ""),
                    matchId = obj.optString("matchId", ""),
                    attemptNumber = obj.optInt("attemptNumber", 1),
                    choice = obj.optString("choice", ""),
                    result = obj.optString("result", ""),
                    hasWon = obj.optBoolean("hasWon", false),
                    selectedBy = obj.optString("selectedBy", "USER"),
                    status = obj.optString("status", "COMPLETED"),
                    timestamp = obj.optLong("timestamp", 0L)
                )
            )
        }
        return list
    }

    private fun lineupToJson(l: LineupEntity): JSONObject = JSONObject().apply {
        put("teamName", l.teamName)
        put("formation", l.formation)
        put("sportType", l.sportType)
        put("playersJson", l.playersJson)
        put("timestamp", l.timestamp)
    }

    private fun parseLineupsArray(
        arr: JSONArray?,
        issues: MutableList<BackupIssue>
    ): List<LineupEntity>? {
        if (arr == null) {
            issues.add(
                BackupIssue(
                    BackupIssueSeverity.ERROR,
                    "INVALID_LINEUPS_SECTION",
                    "The 'lineups' section must be a JSON array."
                )
            )
            return null
        }
        val list = mutableListOf<LineupEntity>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i)
            if (obj == null) {
                issues.add(
                    BackupIssue(
                        BackupIssueSeverity.ERROR,
                        "INVALID_LINEUP_ENTRY",
                        "Lineup entry at index $i is not a valid JSON object."
                    )
                )
                return null
            }
            list.add(
                LineupEntity(
                    id = 0,
                    teamName = obj.optString("teamName", ""),
                    formation = obj.optString("formation", ""),
                    sportType = obj.optString("sportType", "Football"),
                    playersJson = obj.optString("playersJson", "[]"),
                    timestamp = obj.optLong("timestamp", 0L)
                )
            )
        }
        return list
    }

    private fun settingsToJson(s: BackupPreferencesSnapshot): JSONObject = JSONObject().apply {
        put(
            "fairnessSettings",
            JSONObject().apply {
                put("fairnessMode", s.fairnessSettings.fairnessMode.name)
                put("minimumOverallFairnessScore", s.fairnessSettings.minimumOverallFairnessScore)
                put("maximumTeamStrengthDifference", s.fairnessSettings.maximumTeamStrengthDifference)
                put("maximumTeammatePenalty", s.fairnessSettings.maximumTeammatePenalty)
                put("maximumOpponentPenalty", s.fairnessSettings.maximumOpponentPenalty)
                put("maxAdditionalGenerationAttempts", s.fairnessSettings.maxAdditionalGenerationAttempts)
            }
        )
        put("previousJokersHistory", JSONArray(s.previousJokersHistory))
        put("currentCycleJokers", JSONArray(s.currentCycleJokers))
        put("currentJoker", s.currentJoker ?: JSONObject.NULL)
        put("pitchThemeColor", s.pitchThemeColor)
    }

    private fun parseSettingsObject(
        obj: JSONObject?,
        issues: MutableList<BackupIssue>
    ): BackupPreferencesSnapshot? {
        if (obj == null) {
            issues.add(
                BackupIssue(
                    BackupIssueSeverity.ERROR,
                    "INVALID_SETTINGS_SECTION",
                    "The 'settings' section must be a JSON object."
                )
            )
            return null
        }

        val unknownSettings = obj.keys().asSequence().filter { it !in ALLOWED_SETTINGS_KEYS }.sorted().toList()
        if (unknownSettings.isNotEmpty()) {
            issues.add(
                BackupIssue(
                    BackupIssueSeverity.ERROR,
                    "UNKNOWN_SETTINGS_FIELDS",
                    "Settings section contains unknown fields: ${unknownSettings.joinToString(", ")}."
                )
            )
        }

        val fairnessObj = obj.optJSONObject("fairnessSettings")
        val fairnessSettings = if (fairnessObj != null) {
            val unknownFairness = fairnessObj.keys().asSequence().filter { it !in ALLOWED_FAIRNESS_KEYS }.sorted().toList()
            if (unknownFairness.isNotEmpty()) {
                issues.add(
                    BackupIssue(
                        BackupIssueSeverity.ERROR,
                        "UNKNOWN_FAIRNESS_FIELDS",
                        "Fairness settings contains unknown fields: ${unknownFairness.joinToString(", ")}."
                    )
                )
            }
            val modeName = fairnessObj.optString("fairnessMode", FairnessMode.BALANCED.name)
            val mode = try {
                FairnessMode.valueOf(modeName)
            } catch (_: Exception) {
                issues.add(
                    BackupIssue(
                        BackupIssueSeverity.WARNING,
                        "UNKNOWN_FAIRNESS_MODE",
                        "Unknown fairness mode '$modeName'; defaulting to BALANCED."
                    )
                )
                FairnessMode.BALANCED
            }
            FairnessSettings(
                minimumOverallFairnessScore = fairnessObj.optDouble(
                    "minimumOverallFairnessScore",
                    FairnessConfig.DEFAULT_FAIRNESS_SETTINGS.minimumOverallFairnessScore
                ),
                maximumTeamStrengthDifference = fairnessObj.optInt(
                    "maximumTeamStrengthDifference",
                    FairnessConfig.DEFAULT_FAIRNESS_SETTINGS.maximumTeamStrengthDifference
                ),
                maximumTeammatePenalty = fairnessObj.optInt(
                    "maximumTeammatePenalty",
                    FairnessConfig.DEFAULT_FAIRNESS_SETTINGS.maximumTeammatePenalty
                ),
                maximumOpponentPenalty = fairnessObj.optInt(
                    "maximumOpponentPenalty",
                    FairnessConfig.DEFAULT_FAIRNESS_SETTINGS.maximumOpponentPenalty
                ),
                maxAdditionalGenerationAttempts = fairnessObj.optInt(
                    "maxAdditionalGenerationAttempts",
                    FairnessConfig.DEFAULT_FAIRNESS_SETTINGS.maxAdditionalGenerationAttempts
                ),
                fairnessMode = mode
            )
        } else {
            FairnessConfig.DEFAULT_FAIRNESS_SETTINGS
        }

        val prevJokers = parseStringArray(obj.optJSONArray("previousJokersHistory"))
        val cycleJokers = parseStringArray(obj.optJSONArray("currentCycleJokers"))
        val currentJoker = if (obj.has("currentJoker") && !obj.isNull("currentJoker")) {
            obj.optString("currentJoker").takeIf { it.isNotBlank() }
        } else null
        val pitchThemeColor = obj.optString("pitchThemeColor", "Neon Green").ifBlank { "Neon Green" }

        return BackupPreferencesSnapshot(
            fairnessSettings = fairnessSettings,
            previousJokersHistory = prevJokers,
            currentCycleJokers = cycleJokers,
            currentJoker = currentJoker,
            pitchThemeColor = pitchThemeColor
        )
    }

    private fun relationshipHistoryToJson(h: BackupRelationshipHistory): JSONObject = JSONObject().apply {
        val tmObj = JSONObject()
        h.teammatePairCounts.toSortedMap().forEach { (k, v) -> tmObj.put(k, v) }
        val oppObj = JSONObject()
        h.opponentPairCounts.toSortedMap().forEach { (k, v) -> oppObj.put(k, v) }
        put("teammatePairCounts", tmObj)
        put("opponentPairCounts", oppObj)
    }

    private fun parseRelationshipHistory(
        obj: JSONObject?,
        issues: MutableList<BackupIssue>
    ): BackupRelationshipHistory? {
        if (obj == null) {
            issues.add(
                BackupIssue(
                    BackupIssueSeverity.ERROR,
                    "INVALID_RELATIONSHIP_SECTION",
                    "The 'relationshipHistory' section must be a JSON object."
                )
            )
            return null
        }
        val unknown = obj.keys().asSequence().filter { it !in ALLOWED_RELATIONSHIP_KEYS }.sorted().toList()
        if (unknown.isNotEmpty()) {
            issues.add(
                BackupIssue(
                    BackupIssueSeverity.ERROR,
                    "UNKNOWN_RELATIONSHIP_FIELDS",
                    "Relationship history contains unknown fields: ${unknown.joinToString(", ")}."
                )
            )
        }
        val tm = parseIntMap(obj.optJSONObject("teammatePairCounts"))
        val opp = parseIntMap(obj.optJSONObject("opponentPairCounts"))
        return BackupRelationshipHistory(teammatePairCounts = tm, opponentPairCounts = opp)
    }

    private fun parseStringArray(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val list = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i, "")
            if (s.isNotBlank()) list.add(s)
        }
        return list
    }

    private fun parseIntMap(obj: JSONObject?): Map<String, Int> {
        if (obj == null) return emptyMap()
        val map = sortedMapOf<String, Int>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            map[key] = obj.optInt(key, 0)
        }
        return map
    }
}
