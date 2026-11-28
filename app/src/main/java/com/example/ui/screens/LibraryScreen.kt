package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.local.DocType
import com.example.ui.components.AnimatedScanHeroCard
import com.example.ui.components.BentoActionTile
import com.example.ui.components.DocumentVaultCard
import com.example.ui.components.FormatsCarousel
import com.example.ui.theme.BrandDisplayFontFamily
import com.example.ui.theme.LocalDocLensAccents
import com.example.viewmodel.MainViewModel

@Composable
fun LibraryScreen(
    viewModel: MainViewModel,
    onNavigateToScanner: () -> Unit,
    onNavigateToOcrLab: () -> Unit,
    onOpenDocument: (String) -> Unit
) {
    val accents = LocalDocLensAccents.current
    val documents by viewModel.filteredDocuments.collectAsStateWithLifecycle()
    val totalCount by viewModel.allDocumentsCount.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val selectedFilter by viewModel.selectedTypeFilter.collectAsStateWithLifecycle()
    val batchProgress by viewModel.batchProgress.collectAsStateWithLifecycle()

    // Storage Access Framework multi-document importer (PDF, DOCX, DOC, PPTX, PPT, TXT, Images, Google Drive)
    val importDocsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.importExternalDocuments(uris) { firstId ->
                onOpenDocument(firstId)
            }
        }
    }

    // Zero-permission Photo Picker for quick Image-to-OCR import
    val pickImagesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 15)
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.importExternalDocuments(uris) { firstId ->
                onOpenDocument(firstId)
            }
        }
    }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp)
        ) {
            // Fixed Top Header with DocLens logo + Fixed Top-Right Scan button
            Surface(
                color = MaterialTheme.colorScheme.background,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.app_logo),
                                contentDescription = stringResource(id = R.string.app_logo_desc),
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.size(42.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "DocLens",
                                    style = MaterialTheme.typography.headlineMedium.copy(
                                        fontFamily = BrandDisplayFontFamily,
                                        fontWeight = androidx.compose.ui.text.font.FontWeight.Normal,
                                        fontSize = 23.sp,
                                        letterSpacing = (-0.3).sp
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "$totalCount document(s) in vault",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        FilledTonalButton(
                            onClick = onNavigateToScanner,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                            modifier = Modifier.testTag("top_right_scan_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DocumentScanner,
                                contentDescription = "Scan document",
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Scan", maxLines = 1)
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {

            // Progress banner when importing/OCR processing
            if (batchProgress.isRunning) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = batchProgress.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            // Search bar (searches titles, tags, and extracted OCR text)
            item {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = viewModel::setSearchQuery,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("library_search_input"),
                    placeholder = {
                        Text(
                            text = "Search docs, PDFs, or OCR text...",
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    leadingIcon = {
                        Icon(Icons.Rounded.Search, contentDescription = null)
                    },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { viewModel.setSearchQuery("") }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline
                    )
                )
            }

            // Hero Scan CTA (21st.dev / originkit laser card)
            item {
                AnimatedScanHeroCard(onStartScan = onNavigateToScanner)
            }

            // Supported Formats & Integrations Marquee (spell.sh/docs/logos-carousel)
            item {
                FormatsCarousel()
            }

            // Bento 2x2 Quick Actions
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        BentoActionTile(
                            title = "Batch Scan",
                            subtitle = "Multi-page camera",
                            icon = Icons.Rounded.DocumentScanner,
                            accent = accents.neutral,
                            onClick = onNavigateToScanner,
                            modifier = Modifier.weight(1f),
                            testTag = "bento_batch_scan"
                        )
                        BentoActionTile(
                            title = "Import Any Doc",
                            subtitle = "PDF, DOCX, PPTX, MD, CSV, TXT",
                            icon = Icons.Rounded.FileOpen,
                            accent = accents.amber,
                            onClick = {
                                importDocsLauncher.launch(
                                    arrayOf(
                                        "application/pdf",
                                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                                        "application/msword",
                                        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                                        "application/vnd.ms-powerpoint",
                                        "text/*",
                                        "text/csv",
                                        "text/markdown",
                                        "application/csv",
                                        "image/*"
                                    )
                                )
                            },
                            modifier = Modifier.weight(1f),
                            testTag = "bento_import_files"
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        BentoActionTile(
                            title = "OCR Lab",
                            subtitle = "Instant image to text",
                            icon = Icons.Rounded.AutoAwesome,
                            accent = accents.sage,
                            onClick = onNavigateToOcrLab,
                            modifier = Modifier.weight(1f),
                            testTag = "bento_ocr_lab"
                        )
                        BentoActionTile(
                            title = "Import Photos",
                            subtitle = "Batch gallery OCR",
                            icon = Icons.Rounded.Draw,
                            accent = accents.steelBlue,
                            onClick = {
                                pickImagesLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            modifier = Modifier.weight(1f),
                            testTag = "bento_import_photos"
                        )
                    }
                }
            }

            // Format Filter Chips (primary doc types first, then all others in ascending order)
            item {
                val orderedDocTypes = androidx.compose.runtime.remember {
                    val primaryTypes = listOf(
                        DocType.PDF,
                        DocType.DOCX,
                        DocType.PPTX,
                        DocType.CSV
                    )
                    val remainingTypes = DocType.entries
                        .filterNot { it == DocType.SCAN || it == DocType.IMAGE || it in primaryTypes }
                        .sortedBy { it.label.lowercase() }
                    primaryTypes + remainingTypes
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = selectedFilter == null,
                        onClick = { viewModel.setTypeFilter(null) },
                        label = { Text("All") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.primary
                        )
                    )
                    orderedDocTypes.forEach { type ->
                        FilterChip(
                            selected = selectedFilter == type,
                            onClick = {
                                viewModel.setTypeFilter(if (selectedFilter == type) null else type)
                            },
                            label = { Text(type.label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.primary
                            )
                        )
                    }
                }
            }

            // Vault Document List or Empty State
            if (documents.isEmpty()) {
                item {
                    val accents = com.example.ui.theme.LocalDocLensAccents.current
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(22.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(22.dp))
                            .padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(172.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(accents.emptyBannerBackground)
                                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
                                .padding(10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Image(
                                painter = painterResource(
                                    id = if (accents.isDark) {
                                        R.drawable.vault_empty_illustration_dark
                                    } else {
                                        R.drawable.vault_empty_illustration_light
                                    }
                                ),
                                contentDescription = stringResource(id = R.string.app_logo_desc),
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        Text(
                            text = if (searchQuery.isNotBlank()) "No matching documents" else "Your Offline Vault is Ready",
                            style = MaterialTheme.typography.titleLarge
                        )
                        Text(
                            text = if (searchQuery.isNotBlank()) {
                                "Try clearing your search or format filter."
                            } else {
                                "Scan multi-page documents with auto edge detection, or import PDFs, Word (.docx), PowerPoint (.pptx), and text files completely offline."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = onNavigateToScanner,
                            modifier = Modifier.testTag("empty_state_scan_button")
                        ) {
                            Icon(Icons.Rounded.DocumentScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Start First Scan")
                        }
                    }
                }
            } else {
                items(documents, key = { it.document.id }) { docWithPages ->
                    DocumentVaultCard(
                        item = docWithPages,
                        onClick = { onOpenDocument(docWithPages.document.id) }
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
        }
    }
}
