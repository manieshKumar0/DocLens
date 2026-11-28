package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.TextSnippet
import androidx.compose.material.icons.rounded.AddToDrive
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.example.ui.theme.LocalDocLensAccents
import kotlinx.coroutines.delay

private data class FormatLogoItem(
    val label: String,
    val icon: ImageVector,
    val accent: Color
)

/**
 * Calm, smooth horizontal marquee showcasing supported document formats and integrations.
 */
@Composable
fun FormatsCarousel(modifier: Modifier = Modifier) {
    val accents = LocalDocLensAccents.current
    val items = listOf(
        FormatLogoItem("PDF Engine", Icons.Rounded.PictureAsPdf, accents.terracotta),
        FormatLogoItem("Word DOCX", Icons.Rounded.Description, accents.steelBlue),
        FormatLogoItem("Slides PPTX", Icons.Rounded.Slideshow, accents.amber),
        FormatLogoItem("ML Kit OCR", Icons.Rounded.AutoAwesome, accents.neutral),
        FormatLogoItem("Edge Scan", Icons.Rounded.DocumentScanner, accents.sage),
        FormatLogoItem("Google Drive", Icons.Rounded.AddToDrive, accents.sage),
        FormatLogoItem("Cloud Sync", Icons.Rounded.CloudSync, accents.steelBlue),
        FormatLogoItem("TXT / MD", Icons.AutoMirrored.Rounded.TextSnippet, accents.neutral),
        FormatLogoItem("JPG / PNG", Icons.Rounded.Image, accents.steelBlue)
    )
    val scrollState = rememberScrollState()

    LaunchedEffect(Unit) {
        while (true) {
            delay(30L)
            val max = scrollState.maxValue
            if (max > 0) {
                val next = scrollState.value + 1
                if (next >= max) {
                    scrollState.scrollTo(0)
                } else {
                    scrollState.scrollTo(next)
                }
            }
        }
    }

    Box(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(scrollState, enabled = false),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            (items + items).forEach { item ->
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(
                            width = 1.dp,
                            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.7f),
                            shape = RoundedCornerShape(50)
                        )
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = item.icon,
                        contentDescription = null,
                        tint = item.accent,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = item.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}
