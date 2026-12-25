package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.components.FrostedMeshBackground
import com.example.ui.components.GlassyCard
import com.example.ui.components.NeonButton
import com.example.ui.theme.*
import com.example.ui.viewmodel.AppViewModel
import com.example.util.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun BackupRestoreScreen(
    viewModel: AppViewModel,
    onNavigateBack: () -> Unit
) {
    val uiState by viewModel.backupUiState.collectAsState()
    val context = LocalContext.current

    var showRestoreConfirmDialog by remember { mutableStateOf(false) }
    var backupPendingDelete by remember { mutableStateOf<LocalBackupFileInfo?>(null) }

    BackHandler {
        if (uiState.restorePreview != null) {
            viewModel.dismissRestorePreview()
        } else {
            onNavigateBack()
        }
    }

    LaunchedEffect(Unit) {
        viewModel.refreshBackupState()
    }

    val createDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            viewModel.exportPendingBackupToUri(uri)
        } else {
            viewModel.clearPendingExport()
        }
    }

    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.inspectBackupFromUri(uri)
        }
    }

    FrostedMeshBackground {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Spacer(modifier = Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = onNavigateBack,
                            modifier = Modifier.testTag("backup_back_btn")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                                tint = Color.White
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        Column {
                            Text(
                                text = "BACKUP & RESTORE",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.5.sp
                                )
                            )
                            Text(
                                text = "Versioned JSON · SHA-256 Verified",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.Gray
                            )
                        }
                    }

                    IconButton(
                        onClick = { viewModel.setShowBackupInfoDialog(true) },
                        modifier = Modifier.testTag("backup_info_icon_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = "View Backup Information",
                            tint = NeonBlue
                        )
                    }
                }
            }

            // Busy / loading indicator (indeterminate — no fake percentages)
            if (uiState.isBusy) {
                item {
                    GlassyCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 18) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            CircularProgressIndicator(
                                color = NeonGreen,
                                strokeWidth = 3.dp,
                                modifier = Modifier.size(24.dp)
                            )
                            Text(
                                text = uiState.busyMessage ?: "Processing backup...",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }

            // Status / success banner
            if (!uiState.statusMessage.isNullOrBlank()) {
                item {
                    BackupFeedbackBanner(
                        message = uiState.statusMessage!!,
                        isError = false,
                        onDismiss = { viewModel.clearBackupMessages() },
                        testTag = "backup_status_banner"
                    )
                }
            }

            // Error banner
            if (!uiState.errorMessage.isNullOrBlank()) {
                item {
                    BackupFeedbackBanner(
                        message = uiState.errorMessage!!,
                        isError = true,
                        onDismiss = { viewModel.clearBackupMessages() },
                        testTag = "backup_error_banner"
                    )
                }
            }

            // Summary Card
            item {
                BackupSummaryCard(uiState = uiState)
            }

            // Primary Actions Card
            item {
                GlassyCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 24) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = "BACKUP ACTIONS",
                            style = MaterialTheme.typography.labelSmall,
                            color = IndigoAccent,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.5.sp
                        )

                        NeonButton(
                            text = "Create Backup",
                            onClick = { viewModel.createLocalBackup() },
                            enabled = !uiState.isBusy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("create_backup_btn"),
                            glowingColor = NeonGreen
                        )

                        NeonButton(
                            text = "Export Backup File",
                            onClick = {
                                viewModel.prepareExportSnapshot { fileName ->
                                    createDocumentLauncher.launch(fileName)
                                }
                            },
                            enabled = !uiState.isBusy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("export_backup_btn"),
                            glowingColor = NeonBlue
                        )

                        NeonButton(
                            text = "Restore From Backup",
                            onClick = {
                                openDocumentLauncher.launch(
                                    arrayOf("application/json", "text/plain", "*/*")
                                )
                            },
                            enabled = !uiState.isBusy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("restore_from_backup_btn"),
                            glowingColor = GoldStar
                        )

                        OutlinedButton(
                            onClick = { viewModel.setShowBackupInfoDialog(true) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("view_backup_info_btn"),
                            shape = RoundedCornerShape(14.dp),
                            border = androidx.compose.foundation.BorderStroke(
                                1.dp,
                                Color.White.copy(alpha = 0.2f)
                            )
                        ) {
                            Icon(
                                imageVector = Icons.Default.Description,
                                contentDescription = null,
                                tint = IndigoAccent,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "View Backup Information",
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            // Restore Preview Card (shown BEFORE modifying any database records)
            uiState.restorePreview?.let { preview ->
                item {
                    RestorePreviewCard(
                        preview = preview,
                        selectedMode = uiState.selectedRestoreMode,
                        isBusy = uiState.isBusy,
                        onSelectMode = { viewModel.selectRestoreMode(it) },
                        onConfirmClicked = { showRestoreConfirmDialog = true },
                        onCancel = { viewModel.dismissRestorePreview() }
                    )
                }
            }

            // Saved Local Backups Header
            item {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "SAVED IN APP STORAGE (${uiState.localBackups.size})",
                    style = MaterialTheme.typography.labelSmall,
                    color = IndigoAccent,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.5.sp
                )
            }

            if (uiState.localBackups.isEmpty()) {
                item {
                    GlassyCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 20) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.FolderOpen,
                                contentDescription = null,
                                tint = Color.Gray,
                                modifier = Modifier.size(32.dp)
                            )
                            Text(
                                text = "No internal backups created yet",
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp
                            )
                            Text(
                                text = "Tap Create Backup to store a verified snapshot locally, then export it to Downloads or cloud storage.",
                                color = Color.Gray,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            } else {
                items(uiState.localBackups, key = { it.filePath }) { backup ->
                    LocalBackupRowCard(
                        backup = backup,
                        isBusy = uiState.isBusy,
                        onExportSave = {
                            viewModel.prepareExportSnapshot(backup.filePath) { fileName ->
                                createDocumentLauncher.launch(fileName)
                            }
                        },
                        onShare = {
                            viewModel.shareLocalBackup(backup.filePath) { shareIntent ->
                                context.startActivity(shareIntent)
                            }
                        },
                        onRestore = { viewModel.inspectLocalBackupForRestore(backup.filePath) },
                        onDelete = { backupPendingDelete = backup }
                    )
                }
            }

            item {
                Spacer(modifier = Modifier.height(100.dp))
            }
        }
    }

    // Explicit Confirmation Dialog before Replace or Merge execution
    if (showRestoreConfirmDialog && uiState.restorePreview != null) {
        val preview = uiState.restorePreview!!
        val mode = uiState.selectedRestoreMode
        val isReplace = mode == RestoreMode.REPLACE

        AlertDialog(
            onDismissRequest = { showRestoreConfirmDialog = false },
            containerColor = SurfaceDark,
            title = {
                Text(
                    text = if (isReplace) "Overwrite All Local Data?" else "Confirm Backup Merge",
                    color = if (isReplace) CrimsonHot else GoldStar,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (isReplace) {
                        Text(
                            text = "Warning: Replacing existing data will permanently overwrite your current " +
                                "${uiState.dataSummary.playerCount} player(s), ${uiState.dataSummary.matchCount} match(es), " +
                                "${uiState.dataSummary.tossCount} toss record(s), and global settings with this backup.",
                            color = Color.White,
                            fontSize = 13.sp
                        )
                        Text(
                            text = "This operation runs inside an atomic SQLite transaction and rolls back automatically if anything fails.",
                            color = Color.LightGray,
                            fontSize = 12.sp
                        )
                    } else {
                        val plan = preview.mergePlan
                        Text(
                            text = "Your existing data will be kept. Compatible records from '${preview.fileName}' will be merged by stable ID:",
                            color = Color.White,
                            fontSize = 13.sp
                        )
                        if (plan != null) {
                            Text("• Add ${plan.playersToAdd.size} player(s), skip ${plan.playersIdenticalSkipped} identical", color = Color.LightGray, fontSize = 12.sp)
                            Text("• Add ${plan.matchesToAdd.size} match(es), skip ${plan.matchesIdenticalSkipped} identical", color = Color.LightGray, fontSize = 12.sp)
                            Text("• Add ${plan.tossesToAdd.size} toss(es), skip ${plan.tossesSkippedDuplicate} duplicate", color = Color.LightGray, fontSize = 12.sp)
                            if (plan.totalConflicts > 0) {
                                Text(
                                    "• ${plan.totalConflicts} conflict(s) will be preserved locally without blind overwriting.",
                                    color = GoldStar,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isReplace) CrimsonHot else NeonGreen
                    ),
                    onClick = {
                        showRestoreConfirmDialog = false
                        viewModel.executeConfirmedRestore()
                    },
                    modifier = Modifier.testTag("confirm_restore_execute_btn")
                ) {
                    Text(
                        text = if (isReplace) "Replace Data" else "Merge Backup",
                        color = if (isReplace) Color.White else DeepBg,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showRestoreConfirmDialog = false }) {
                    Text("Cancel", color = Color.Gray)
                }
            }
        )
    }

    // Confirm Delete Local Backup Dialog
    backupPendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { backupPendingDelete = null },
            containerColor = SurfaceDark,
            title = { Text("Delete Saved Backup?", color = Color.White, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    text = "Remove '${target.fileName}' from app storage? Any copies you exported outside the app will not be affected.",
                    color = Color.LightGray,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = CrimsonHot),
                    onClick = {
                        val path = target.filePath
                        backupPendingDelete = null
                        viewModel.deleteLocalBackup(path)
                    },
                    modifier = Modifier.testTag("confirm_delete_backup_btn")
                ) {
                    Text("Delete", color = Color.White, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { backupPendingDelete = null }) {
                    Text("Cancel", color = Color.Gray)
                }
            }
        )
    }

    // View Backup Information Dialog
    if (uiState.showBackupInfoDialog) {
        AlertDialog(
            onDismissRequest = { viewModel.setShowBackupInfoDialog(false) },
            containerColor = SurfaceDark,
            title = {
                Text(
                    text = "Backup Format & Recovery Info",
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("App Identifier: ${BackupConstants.APP_IDENTIFIER}", color = NeonBlue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text("Backup Format Version: v${uiState.backupFormatVersion} (supports migrating v1 backups)", color = Color.White, fontSize = 12.sp)
                    Text("SQLite Schema Version: v${uiState.databaseSchemaVersion}", color = Color.White, fontSize = 12.sp)
                    Text("Integrity Check: SHA-256 checksum over canonical JSON payload", color = Color.White, fontSize = 12.sp)
                    HorizontalDivider(color = Color.White.copy(alpha = 0.12f))
                    Text("Included:", color = NeonGreen, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text("• Players, skill ratings, archive status & profiles\n• Match history, confirmed teams, Joker assignments, excluded players & constraints\n• Toss history & all attempts\n• Saved lineups & relationship pair history\n• Global fairness settings & Joker rotation state", color = Color.LightGray, fontSize = 11.sp)
                    Text("Excluded:", color = Color.Gray, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text("• API keys, secrets, temporary shuffle candidates & cached UI state", color = Color.Gray, fontSize = 11.sp)
                    HorizontalDivider(color = Color.White.copy(alpha = 0.12f))
                    Text(
                        "Important: Internal app backups are removed if you uninstall Missing XI. Always export a copy to Downloads or cloud storage to recover after reinstalling.",
                        color = GoldStar,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.setShowBackupInfoDialog(false) }) {
                    Text("Close", color = NeonBlue, fontWeight = FontWeight.Bold)
                }
            }
        )
    }
}

@Composable
private fun BackupSummaryCard(uiState: BackupUiState) {
    val lastBackupText = uiState.lastBackupTimestampMs?.let { formatTimestamp(it) } ?: "No backup created yet"
    GlassyCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 24) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Backup,
                        contentDescription = "Backup Summary",
                        tint = NeonGreen,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Backup Summary",
                        style = MaterialTheme.typography.titleMedium.copy(
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        )
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(NeonBlue.copy(alpha = 0.15f))
                        .border(1.dp, NeonBlue.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "Format v${uiState.backupFormatVersion}",
                        color = NeonBlue,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            HorizontalDivider(color = Color.White.copy(alpha = 0.08f))

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Last Successful Backup", color = Color.Gray, fontSize = 11.sp)
                Text(
                    text = lastBackupText,
                    color = if (uiState.lastBackupTimestampMs != null) NeonGreen else Color.LightGray,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("last_backup_date_text")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SummaryStatTile(
                    label = "Players",
                    value = uiState.dataSummary.playerCount.toString(),
                    accent = NeonBlue,
                    modifier = Modifier.weight(1f)
                )
                SummaryStatTile(
                    label = "Matches",
                    value = uiState.dataSummary.matchCount.toString(),
                    accent = NeonGreen,
                    modifier = Modifier.weight(1f)
                )
                SummaryStatTile(
                    label = "Tosses",
                    value = uiState.dataSummary.tossCount.toString(),
                    accent = GoldStar,
                    modifier = Modifier.weight(1f)
                )
            }

            // Honest uninstall warning
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(GoldStar.copy(alpha = 0.1f))
                    .border(1.dp, GoldStar.copy(alpha = 0.3f), RoundedCornerShape(12.dp))
                    .padding(10.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.WarningAmber,
                    contentDescription = "Storage Notice",
                    tint = GoldStar,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "Backups saved inside Missing XI do not survive uninstalling the app. Use Export Backup File to save a copy in Downloads or cloud storage.",
                    color = Color.LightGray,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
            }
        }
    }
}

@Composable
private fun SummaryStatTile(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.04f))
            .border(1.dp, accent.copy(alpha = 0.25f), RoundedCornerShape(12.dp))
            .padding(vertical = 10.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = value,
            color = accent,
            fontWeight = FontWeight.Bold,
            fontSize = 18.sp
        )
        Text(
            text = label,
            color = Color.LightGray,
            fontSize = 11.sp
        )
    }
}

@Composable
private fun RestorePreviewCard(
    preview: RestorePreview,
    selectedMode: RestoreMode,
    isBusy: Boolean,
    onSelectMode: (RestoreMode) -> Unit,
    onConfirmClicked: () -> Unit,
    onCancel: () -> Unit
) {
    val badgeColor = when (preview.validationStatus) {
        BackupValidationStatus.VALID -> NeonGreen
        BackupValidationStatus.VALID_WITH_WARNINGS -> GoldStar
        BackupValidationStatus.INVALID -> CrimsonHot
    }

    GlassyCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("restore_preview_card"),
        cornerRadius = 24
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "RESTORE PREVIEW",
                        style = MaterialTheme.typography.labelSmall,
                        color = IndigoAccent,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.5.sp
                    )
                    Text(
                        text = preview.fileName,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(badgeColor.copy(alpha = 0.15f))
                        .border(1.dp, badgeColor.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = preview.validationStatus.label,
                        color = badgeColor,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            HorizontalDivider(color = Color.White.copy(alpha = 0.08f))

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PreviewDetailRow("Created", preview.createdAt)
                PreviewDetailRow(
                    "Format Version",
                    if (preview.migratedFromVersion != null) {
                        "v${preview.migratedFromVersion} → migrated to v${BackupConstants.CURRENT_BACKUP_FORMAT_VERSION}"
                    } else {
                        "v${preview.backupFormatVersion}"
                    }
                )
                PreviewDetailRow("App / Schema", "${preview.appVersion} · DB v${preview.databaseSchemaVersion}")
                PreviewDetailRow("Checksum", if (preview.checksumVerified) "SHA-256 Verified" else "Not Verified / Failed")
                PreviewDetailRow("Players / Matches / Tosses", "${preview.playerCount} / ${preview.matchCount} / ${preview.tossCount}")
                PreviewDetailRow("Settings Included", if (preview.includesSettings) "Yes" else "No")
            }

            // Validation errors / warnings
            if (preview.issues.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White.copy(alpha = 0.04f))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    preview.issues.forEach { issue ->
                        val issueColor = when (issue.severity) {
                            BackupIssueSeverity.ERROR -> CrimsonHot
                            BackupIssueSeverity.WARNING -> GoldStar
                            BackupIssueSeverity.INFO -> NeonBlue
                        }
                        Text(
                            text = "• ${issue.message}",
                            color = issueColor,
                            fontSize = 11.sp,
                            lineHeight = 15.sp
                        )
                    }
                }
            }

            if (preview.canRestore) {
                Text(
                    text = "RESTORE MODE",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.Gray,
                    fontWeight = FontWeight.Bold
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    RestoreMode.entries.forEach { mode ->
                        val isSelected = selectedMode == mode
                        val accent = if (mode == RestoreMode.REPLACE) CrimsonHot else NeonGreen
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .clip(RoundedCornerShape(12.dp))
                                .border(
                                    1.dp,
                                    if (isSelected) accent else Color.White.copy(alpha = 0.12f),
                                    RoundedCornerShape(12.dp)
                                )
                                .background(if (isSelected) accent.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.03f))
                                .clickable { onSelectMode(mode) }
                                .padding(vertical = 10.dp, horizontal = 8.dp)
                                .testTag("restore_mode_${mode.name.lowercase()}"),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (mode == RestoreMode.REPLACE) "Replace All" else "Merge",
                                color = if (isSelected) accent else Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp
                            )
                        }
                    }
                }

                // Deterministic Merge Preview details
                if (selectedMode == RestoreMode.MERGE && preview.mergePlan != null) {
                    val plan = preview.mergePlan
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(NeonBlue.copy(alpha = 0.08f))
                            .border(1.dp, NeonBlue.copy(alpha = 0.25f), RoundedCornerShape(12.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text("MERGE PLAN (ID-BASED, NO BLIND NAME MERGE)", color = NeonBlue, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        Text("Players: +${plan.playersToAdd.size} add · ${plan.playersIdenticalSkipped} identical skipped · ${plan.playerConflicts.size} conflict(s)", color = Color.White, fontSize = 11.sp)
                        Text("Matches: +${plan.matchesToAdd.size} add · ${plan.matchesIdenticalSkipped} identical skipped · ${plan.matchConflicts.size} conflict(s)", color = Color.White, fontSize = 11.sp)
                        Text("Tosses: +${plan.tossesToAdd.size} add · ${plan.tossesSkippedDuplicate} duplicate skipped · ${plan.tossConflicts.size} conflict(s)", color = Color.White, fontSize = 11.sp)
                        Text("Settings: Existing local settings preserved during merge", color = Color.LightGray, fontSize = 11.sp)

                        val allConflicts = plan.playerConflicts + plan.matchConflicts + plan.tossConflicts
                        if (allConflicts.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            allConflicts.take(5).forEach { conflict ->
                                Text(
                                    text = "⚠ ${conflict.entityType} '${conflict.title}': ${conflict.resolution}",
                                    color = GoldStar,
                                    fontSize = 10.sp,
                                    lineHeight = 14.sp
                                )
                            }
                            if (allConflicts.size > 5) {
                                Text(
                                    text = "...and ${allConflicts.size - 5} more conflict(s).",
                                    color = GoldStar,
                                    fontSize = 10.sp
                                )
                            }
                        }
                    }
                } else if (selectedMode == RestoreMode.REPLACE) {
                    Text(
                        text = "Replace mode overwrites all existing local players, matches, toss history, and settings in a single atomic transaction.",
                        color = CrimsonHot.copy(alpha = 0.9f),
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )
                }

                NeonButton(
                    text = if (selectedMode == RestoreMode.REPLACE) "Continue to Replace Data" else "Continue to Merge Data",
                    onClick = onConfirmClicked,
                    enabled = !isBusy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("proceed_restore_btn"),
                    glowingColor = if (selectedMode == RestoreMode.REPLACE) CrimsonHot else NeonGreen
                )
            } else {
                Text(
                    text = "Restore is disabled because this backup failed validation. No local data has been modified.",
                    color = CrimsonHot,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            TextButton(
                onClick = onCancel,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("cancel_restore_preview_btn")
            ) {
                Text("Dismiss Preview", color = Color.LightGray)
            }
        }
    }
}

@Composable
private fun PreviewDetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, color = Color.Gray, fontSize = 12.sp)
        Text(
            text = value,
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun LocalBackupRowCard(
    backup: LocalBackupFileInfo,
    isBusy: Boolean,
    onExportSave: () -> Unit,
    onShare: () -> Unit,
    onRestore: () -> Unit,
    onDelete: () -> Unit
) {
    val statusColor = when (backup.validationStatus) {
        BackupValidationStatus.VALID -> NeonGreen
        BackupValidationStatus.VALID_WITH_WARNINGS -> GoldStar
        BackupValidationStatus.INVALID -> CrimsonHot
    }
    GlassyCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 18) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = backup.fileName,
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${formatTimestamp(backup.createdAtMillis)} · ${formatFileSize(backup.fileSizeBytes)} · v${backup.formatVersion}",
                        color = Color.Gray,
                        fontSize = 11.sp
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(statusColor.copy(alpha = 0.15f))
                        .border(1.dp, statusColor.copy(alpha = 0.4f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = backup.validationStatus.label,
                        color = statusColor,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            if (backup.issueSummary.isNotBlank()) {
                Text(
                    text = backup.issueSummary,
                    color = statusColor.copy(alpha = 0.9f),
                    fontSize = 11.sp
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconButton(
                        onClick = onExportSave,
                        enabled = !isBusy
                    ) {
                        Icon(Icons.Default.Download, contentDescription = "Save backup copy", tint = NeonBlue)
                    }
                    IconButton(
                        onClick = onShare,
                        enabled = !isBusy
                    ) {
                        Icon(Icons.Default.Share, contentDescription = "Share backup file", tint = IndigoAccent)
                    }
                    IconButton(
                        onClick = onDelete,
                        enabled = !isBusy
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete backup file", tint = CrimsonHot)
                    }
                }
                TextButton(
                    onClick = onRestore,
                    enabled = !isBusy,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("Preview Restore", color = GoldStar, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun BackupFeedbackBanner(
    message: String,
    isError: Boolean,
    onDismiss: () -> Unit,
    testTag: String
) {
    val accent = if (isError) CrimsonHot else NeonGreen
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(accent.copy(alpha = 0.14f))
            .border(1.dp, accent.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
            .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Icon(
            imageVector = if (isError) Icons.Default.ErrorOutline else Icons.Default.CheckCircle,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = message,
            color = Color.White,
            fontSize = 12.sp,
            modifier = Modifier.weight(1f)
        )
        IconButton(onClick = onDismiss) {
            Icon(Icons.Default.Close, contentDescription = "Dismiss message", tint = Color.LightGray, modifier = Modifier.size(18.dp))
        }
    }
}

private fun formatTimestamp(ms: Long): String {
    val sdf = SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.US)
    return sdf.format(Date(ms))
}

private fun formatFileSize(bytes: Long): String {
    return when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
    }
}
