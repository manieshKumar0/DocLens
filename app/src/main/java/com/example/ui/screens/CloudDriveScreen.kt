package com.example.ui.screens

import android.app.Application
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.AddToDrive
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.R
import com.example.cloud.CloudSyncRepository
import com.example.cloud.GoogleSignInButton
import com.example.cloud.signOutFromCloud
import com.example.data.local.AppDatabase
import com.example.data.repository.DocumentRepository
import com.example.ui.theme.LocalDocLensAccents
import com.example.viewmodel.CloudUiState
import com.example.viewmodel.CloudSyncViewModel
import com.example.viewmodel.MainViewModel
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FirebaseFirestore

@Composable
fun CloudDriveScreen(
    mainViewModel: MainViewModel,
    currentUser: FirebaseUser?,
    onOpenDocument: (String) -> Unit
) {
    val accents = LocalDocLensAccents.current
    val context = LocalContext.current
    val prefs by mainViewModel.userPreferences.collectAsStateWithLifecycle()
    var authError by remember { mutableStateOf<String?>(null) }

    val driveImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            mainViewModel.importExternalDocuments(uris) { firstId ->
                onOpenDocument(firstId)
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Image(
                    painter = painterResource(id = R.drawable.app_logo),
                    contentDescription = stringResource(id = R.string.app_logo_desc),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(36.dp)
                )
                Text("Settings", style = MaterialTheme.typography.headlineMedium)
            }

            // 1. Optional Cloud Sync Section (Strictly Auth-Gated)
            if (currentUser == null) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(20.dp)),
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surface
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(accents.sage.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Rounded.CloudOff, contentDescription = null, tint = accents.sage)
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text("Offline Mode Active", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "All scans & OCR work locally without an account",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Text(
                            "Sign in with Google optionally to sync your document library, tags, AI summaries, and OCR text across multiple devices.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        if (!authError.isNullOrBlank()) {
                            Text(
                                text = authError!!,
                                style = MaterialTheme.typography.bodySmall,
                                color = accents.terracotta
                            )
                        }

                        GoogleSignInButton(
                            onAuthSuccess = { authError = null },
                            onAuthError = { msg -> authError = msg },
                            modifier = Modifier.fillMaxWidth(),
                            label = "Enable Cloud Sync with Google"
                        )
                    }
                }
            } else {
                // Authenticated Cloud Sync Panel keyed strictly by UID
                key(currentUser.uid) {
                    AuthenticatedCloudSyncPanel(
                        user = currentUser,
                        onOpenLocalDoc = onOpenDocument
                    )
                }
            }

            // 2. Google Drive Integration Hub
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(20.dp)),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(accents.steelBlue.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.AddToDrive, contentDescription = null, tint = accents.steelBlue)
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text("Google Drive Storage", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Import PDFs, Word, Slides & back up exports",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            driveImportLauncher.launch(
                                arrayOf(
                                    "application/pdf",
                                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                                    "application/msword",
                                    "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                                    "application/vnd.ms-powerpoint",
                                    "text/*",
                                    "image/*"
                                )
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("drive_import_button")
                    ) {
                        Icon(Icons.Rounded.AddToDrive, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Import from Google Drive / Files")
                    }
                    Text(
                        text = "Tip: Open any document in your Library -> Export & Drive tab to save PDF, DOCX, Markdown, or TXT directly to Google Drive.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // 3. Scanner & Appearance Settings
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(20.dp)),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text("Preferences", style = MaterialTheme.typography.titleMedium)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.DarkMode, contentDescription = null, tint = accents.steelBlue)
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text("Dark Mode", style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    "Light Steel cool charcoal dark theme",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Switch(
                            checked = prefs.darkMode,
                            onCheckedChange = mainViewModel::setDarkMode,
                            modifier = Modifier.testTag("settings_dark_mode_switch")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.DocumentScanner, contentDescription = null, tint = accents.sage)
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text("Automatic Edge Detection", style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    "Detect & warp paper corners automatically",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Switch(
                            checked = prefs.autoEdgeDetection,
                            onCheckedChange = mainViewModel::setAutoEdgeDetection
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(76.dp))
        }
    }
}

@Composable
private fun AuthenticatedCloudSyncPanel(
    user: FirebaseUser,
    onOpenLocalDoc: (String) -> Unit
) {
    val accents = LocalDocLensAccents.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val cloudViewModel: CloudSyncViewModel = viewModel(
        key = user.uid,
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY])
                val databaseId = app.getString(R.string.firestore_database_id)
                val db = FirebaseFirestore.getInstance(databaseId)
                val localRepo = DocumentRepository(app, AppDatabase.getInstance(app).documentDao())
                CloudSyncViewModel(CloudSyncRepository(db), localRepo, user.uid)
            }
        }
    )

    val cloudState by cloudViewModel.cloudState.collectAsStateWithLifecycle()
    val isSyncing by cloudViewModel.isSyncing.collectAsStateWithLifecycle()
    val syncMessage by cloudViewModel.syncMessage.collectAsStateWithLifecycle()

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(20.dp)),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(accents.steelBlue.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.CloudDone, contentDescription = null, tint = accents.steelBlue)
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(user.displayName ?: "Google Account", style = MaterialTheme.typography.titleMedium)
                        Text(
                            user.email ?: "Multi-device cloud sync active",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                IconButton(
                    onClick = { signOutFromCloud(credentialManager, scope) },
                    modifier = Modifier.testTag("cloud_sign_out_button")
                ) {
                    Icon(Icons.AutoMirrored.Rounded.Logout, contentDescription = "Sign out", tint = accents.terracotta)
                }
            }

            Button(
                onClick = { cloudViewModel.syncAllLocalToCloud() },
                enabled = !isSyncing,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("sync_now_button")
            ) {
                Icon(Icons.Rounded.CloudSync, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(if (isSyncing) "Syncing Vault..." else "Sync Local Vault to Cloud")
            }

            if (isSyncing) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            if (!syncMessage.isNullOrBlank()) {
                Text(syncMessage!!, style = MaterialTheme.typography.labelMedium, color = accents.sage)
            }

            when (val state = cloudState) {
                is CloudUiState.Loading -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Loading cloud documents...", style = MaterialTheme.typography.bodySmall)
                    }
                }
                is CloudUiState.Error -> {
                    Text(state.message, style = MaterialTheme.typography.bodySmall, color = accents.terracotta)
                }
                is CloudUiState.Success -> {
                    Text(
                        text = "${state.documents.size} document(s) synced across devices",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    state.documents.take(8).forEach { cloudDoc ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                                .padding(10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(cloudDoc.title, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "${cloudDoc.docType} • ${cloudDoc.pageCount}p",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Row {
                                IconButton(
                                    onClick = {
                                        cloudViewModel.pullCloudDocumentToDevice(cloudDoc)
                                        onOpenLocalDoc(cloudDoc.localId)
                                    }
                                ) {
                                    Icon(Icons.Rounded.CloudDownload, contentDescription = "Restore to device", tint = accents.steelBlue)
                                }
                                IconButton(onClick = { cloudViewModel.deleteFromCloud(cloudDoc.id) }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete from cloud", tint = accents.terracotta)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
