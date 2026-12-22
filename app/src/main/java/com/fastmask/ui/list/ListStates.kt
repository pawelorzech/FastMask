package com.fastmask.ui.list

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.Button
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.ui.accessibility.politeLiveRegion
import com.fastmask.ui.components.StateBlock

private val ListStatePadding = PaddingValues(horizontal = 32.dp, vertical = 48.dp)

/** The empty account: offers inline create and random-mask actions while CreateFab is hidden. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun EmptyBlock(
    onCreateMask: () -> Unit,
    onRandomMask: () -> Unit,
    isCreatingRandom: Boolean = false,
) {
    val workingDescription = stringResource(R.string.state_working)
    StateBlock(
        icon = Icons.Filled.Inbox,
        title = stringResource(R.string.email_list_empty),
        body = stringResource(R.string.email_list_empty_sub),
        contentPadding = ListStatePadding,
        action = {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(onClick = onCreateMask) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.create_email_button))
                }
                FilledTonalButton(
                    onClick = onRandomMask,
                    enabled = !isCreatingRandom,
                    modifier = Modifier.semantics {
                        if (isCreatingRandom) {
                            stateDescription = workingDescription
                        }
                    },
                ) {
                    if (isCreatingRandom) {
                        LoadingIndicator(
                            modifier = Modifier.size(18.dp),
                            color = LocalContentColor.current,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Casino,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.list_random_mask))
                }
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NoMatchesBlock(
    hasQuery: Boolean,
    onClearSearch: () -> Unit,
    query: String = "",
    onCreateForQuery: ((String) -> Unit)? = null,
    selectedFilter: EmailFilter = EmailFilter.ALL,
    allMatchesCount: Int = 0,
    onShowAll: () -> Unit = {},
) {
    if (selectedFilter == EmailFilter.PINNED && !hasQuery) {
        StateBlock(
            icon = Icons.Filled.PushPin,
            title = stringResource(R.string.email_list_no_pinned_title),
            body = stringResource(R.string.email_list_no_pinned_body),
            contentPadding = ListStatePadding,
            action = {
                FilledTonalButton(onClick = onShowAll) {
                    Text(stringResource(R.string.email_list_show_all))
                }
            },
        )
        return
    }
    val trimmedQuery = query.trim()
    val hasFilter = selectedFilter != EmailFilter.ALL
    val filterLabel = stringResource(selectedFilter.labelRes)
    val body = when {
        hasQuery && hasFilter && allMatchesCount > 0 ->
            pluralStringResource(
                R.plurals.email_list_no_matches_other_statuses,
                allMatchesCount,
                filterLabel,
                allMatchesCount,
            )
        hasQuery && hasFilter ->
            stringResource(R.string.email_list_no_matches_query_any)
        hasQuery ->
            stringResource(R.string.email_list_no_matches_query)
        hasFilter ->
            stringResource(R.string.email_list_no_matches_filter, filterLabel)
        else ->
            stringResource(R.string.email_list_no_matches_sub)
    }
    val createForQuery: (@Composable () -> Unit)? =
        if (hasQuery && trimmedQuery.isNotEmpty() && onCreateForQuery != null) {
            { CreateForQueryButton(trimmedQuery) { onCreateForQuery(trimmedQuery) } }
        } else {
            null
        }

    StateBlock(
        icon = Icons.Filled.SearchOff,
        title = stringResource(R.string.email_list_no_matches),
        body = body,
        contentPadding = ListStatePadding,
        action = when {
            hasQuery && hasFilter && allMatchesCount > 0 -> {
                {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(onClick = onShowAll) {
                            Text(stringResource(R.string.email_list_show_all_matches, allMatchesCount))
                        }
                        createForQuery?.invoke()
                        FilledTonalButton(onClick = onClearSearch) {
                            Text(stringResource(R.string.email_list_clear_search))
                        }
                    }
                }
            }
            hasQuery && hasFilter -> {
                {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        createForQuery?.invoke()
                        FilledTonalButton(onClick = onClearSearch) {
                            Text(stringResource(R.string.email_list_clear_search))
                        }
                        OutlinedButton(onClick = onShowAll) {
                            Text(stringResource(R.string.email_list_show_all))
                        }
                    }
                }
            }
            hasQuery -> {
                {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        createForQuery?.invoke()
                        FilledTonalButton(onClick = onClearSearch) {
                            Text(stringResource(R.string.email_list_clear_search))
                        }
                    }
                }
            }
            hasFilter -> {
                {
                    FilledTonalButton(onClick = onShowAll) {
                        Text(stringResource(R.string.email_list_show_all))
                    }
                }
            }
            else -> null
        },
    )
}

@Composable
private fun CreateForQueryButton(query: String, onClick: () -> Unit) {
    val createLabel = stringResource(R.string.email_list_create_for_query, query)
    Button(
        onClick = onClick,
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
