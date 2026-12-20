package com.fastmask.ui.list

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.Button
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.ui.accessibility.politeLiveRegion
import com.fastmask.ui.components.StateBlock

private val ListStatePadding = PaddingValues(horizontal = 32.dp, vertical = 48.dp)

/** The empty account: the text only. "New mask" is the floating button below, so it is not offered twice. */
@Composable
internal fun EmptyBlock() {
    StateBlock(
        icon = Icons.Filled.Inbox,
        title = stringResource(R.string.email_list_empty),
        body = stringResource(R.string.email_list_empty_sub),
        contentPadding = ListStatePadding,
        action = null,
    )
}

@Composable
internal fun NoMatchesBlock(
    hasQuery: Boolean,
    onClearSearch: () -> Unit,
    query: String = "",
    onCreateForQuery: ((String) -> Unit)? = null,
    hasFilter: Boolean = false,
    onShowAll: () -> Unit = {},
) {
    val trimmedQuery = query.trim()
    StateBlock(
        icon = Icons.Filled.SearchOff,
        title = stringResource(R.string.email_list_no_matches),
        body = stringResource(R.string.email_list_no_matches_sub),
        contentPadding = ListStatePadding,
        action = when {
            hasQuery -> {
                {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (trimmedQuery.isNotEmpty() && onCreateForQuery != null) {
                            val createLabel = stringResource(R.string.email_list_create_for_query, trimmedQuery)
                            Button(
                                onClick = { onCreateForQuery(trimmedQuery) },
                                modifier = Modifier.semantics { contentDescription = createLabel },
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Add,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = createLabel,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        FilledTonalButton(onClick = onClearSearch) {
                            Text(stringResource(R.string.email_list_clear_search))
                        }
                    }
                }
            }
            // A filter such as Archived with nothing in it: the way back is the "All" filter, named as the chip is.
            hasFilter -> {
                {
                    FilledTonalButton(onClick = onShowAll) {
                        Text(stringResource(R.string.filter_all))
                    }
                }
            }
            else -> null
        },
    )
}

@Composable
internal fun LoadingShimmer(loadingDescription: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .politeLiveRegion()
            .semantics { contentDescription = loadingDescription },
        contentAlignment = Alignment.Center,
    ) {
        ContainedLoadingIndicator()
    }
}
