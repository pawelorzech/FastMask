package com.fastmask.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.ui.accessibility.screenHeading
import com.fastmask.ui.components.expressive.ExpressiveModalBottomSheet
import com.fastmask.ui.components.expressive.SegmentedGroup
import com.fastmask.ui.components.expressive.SegmentedSurface

@Composable
fun ShareToFastMaskBottomSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
) {
    ExpressiveModalBottomSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        skipPartiallyExpanded = true,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        ShareToFastMaskSheetContent(
            onDone = { if (isActive) requestDismiss() },
            interactive = isActive,
        )
    }
}

@Composable
private fun ShareToFastMaskSheetContent(
    onDone: () -> Unit,
    interactive: Boolean,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp)
            .navigationBarsPadding()
            .testTag("share_to_fastmask_sheet"),
    ) {
        Text(
            text = stringResource(R.string.share_guidance_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .padding(horizontal = 4.dp)
                .screenHeading(),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.share_guidance_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Spacer(Modifier.height(16.dp))
        SegmentedGroup(count = 2) { index ->
            when (index) {
                0 -> ShareGuidanceStepRow(
                    index = index,
                    count = 2,
                    icon = Icons.Outlined.Share,
                    title = stringResource(R.string.share_guidance_browser_title),
                    body = stringResource(R.string.share_guidance_browser_body),
                )
                else -> ShareGuidanceStepRow(
                    index = index,
                    count = 2,
                    icon = Icons.Outlined.TextFields,
                    title = stringResource(R.string.share_guidance_text_title),
                    body = stringResource(R.string.share_guidance_text_body),
                )
            }
        }
        Spacer(Modifier.height(20.dp))
        MediumActionButton(
            text = stringResource(R.string.pro_done),
            icon = Icons.Filled.Check,
            onClick = onDone,
            style = MediumActionButtonStyle.Tonal,
            enabled = interactive,
            modifier = Modifier.testTag("share_to_fastmask_done"),
        )
    }
}

@Composable
private fun ShareGuidanceStepRow(
    index: Int,
    count: Int,
    icon: ImageVector,
    title: String,
    body: String,
) {
    SegmentedSurface(index = index, count = count, minHeight = 72.dp) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
