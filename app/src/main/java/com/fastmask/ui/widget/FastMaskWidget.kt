package com.fastmask.ui.widget

import android.content.Context
import android.content.Intent
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.CircularProgressIndicator
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ColumnScope
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import kotlinx.coroutines.flow.StateFlow
import com.fastmask.R
import com.fastmask.quickmask.ACTION_QUICK_MASK
import com.fastmask.quickmask.QuickMaskActivity
import com.fastmask.ui.util.RelativeTime

/**
 * Single adaptive Jetpack Glance widget scaling from a `2x1` quick-create pill
 * to a `4x2+` recent active masks card.
 *
 * Plaintext masked addresses are never persisted in Glance preferences; every
 * composition loads fresh state from [FastMaskWidgetStateLoader] (gated on
 * [com.fastmask.domain.repository.AppLockSetting] and cached masks from
 * [com.fastmask.domain.repository.MaskedEmailRepository]).
 */
class FastMaskWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val entry = widgetEntryPoint(context)
        val loader = entry.widgetStateLoader()
        val updater = entry.widgetUpdater()
        val initialSnapshot = updater.publishedState.value
        val initialVersion = initialSnapshot?.version ?: updater.refreshVersion.value
        val initialState = initialSnapshot?.state ?: loader.loadState()

        provideContent {
            FastMaskWidgetSessionContent(
                initialState = initialState,
                initialVersion = initialVersion,
                refreshVersionFlow = updater.refreshVersion,
                publishedStateProvider = { updater.publishedState.value },
                loadState = loader::loadState,
            )
        }
    }

    override suspend fun providePreview(context: Context, widgetCategory: Int) {
        provideContent {
            FastMaskWidgetPreviewContent()
        }
    }

    internal companion object {
        val COMPACT_SIZE = DpSize(110.dp, 48.dp)
        val EXPANDED_SIZE = DpSize(250.dp, 140.dp)
    }
}

private const val MIN_TOUCH_TARGET_DP = 48
private const val BASE_HEADER_RESERVED_DP: Float = 80f
private const val ERROR_BANNER_RESERVED_DP: Float = 64f
private const val ROW_HEIGHT_DP: Float = 60f
private const val ROW_DIVIDER_DP: Float = 1f
private const val EXPANDED_VERTICAL_PADDING_DP: Float = 24f
private const val EXPANDED_HORIZONTAL_PADDING_DP: Float = 32f
private const val MIN_HEADER_TITLE_WIDTH_DP: Float = 80f
private const val NEW_MASK_PILL_CHROME_DP: Float = 44f
private const val NEW_MASK_PILL_CHAR_WIDTH_DP: Float = 8.5f

internal fun isExpandedWidgetSize(size: DpSize): Boolean =
    size.width >= FastMaskWidget.EXPANDED_SIZE.width &&
        size.height >= FastMaskWidget.EXPANDED_SIZE.height

@Composable
internal fun FastMaskWidgetSessionContent(
    initialState: FastMaskWidgetState,
    initialVersion: Long,
    refreshVersionFlow: StateFlow<Long>,
    publishedStateProvider: () -> PublishedWidgetState?,
    loadState: suspend () -> FastMaskWidgetState,
    content: @Composable (FastMaskWidgetState) -> Unit = { state ->
        FastMaskWidgetTheme {
            FastMaskWidgetContent(state = state)
        }
    },
) {
    val refreshVersion by refreshVersionFlow.collectAsState()
    val isExpanded = isExpandedWidgetSize(LocalSize.current)
    var widgetState by remember { mutableStateOf(initialState) }
    var loadedVersion by remember { mutableLongStateOf(initialVersion) }
    var lastLoadedExpanded by remember { mutableStateOf(isExpanded) }

    LaunchedEffect(refreshVersion, isExpanded) {
        val becameExpanded = isExpanded && !lastLoadedExpanded
        if (refreshVersion != loadedVersion || becameExpanded) {
            val published = publishedStateProvider()
            if (published != null &&
                published.version >= refreshVersion &&
                (!becameExpanded || published.version > loadedVersion)
            ) {
                widgetState = published.state
                loadedVersion = published.version
            } else {
                widgetState = loadState()
                loadedVersion = refreshVersion
            }
        }
        lastLoadedExpanded = isExpanded
    }

    content(widgetState)
}

@Composable
internal fun FastMaskWidgetContent(state: FastMaskWidgetState) {
    if (isExpandedWidgetSize(LocalSize.current)) {
        ExpandedWidgetContent(state = state)
    } else {
        CompactWidgetContent(state = state)
    }
}

/**
 * Header and padding (plus inline error strip when shown), then one 60dp row with 1dp dividers
 * between rows; the list does not scroll. Returns 0 when actual widget height cannot fit a full
 * row without clipping its 48dp touch targets.
 */
internal fun widgetRowCount(height: Dp, hasErrorBanner: Boolean = false): Int {
    val reserved = if (hasErrorBanner) BASE_HEADER_RESERVED_DP + ERROR_BANNER_RESERVED_DP else BASE_HEADER_RESERVED_DP
    val available = height.value - reserved
    if (available < ROW_HEIGHT_DP) return 0
    val rows = 1 + ((available - ROW_HEIGHT_DP) / (ROW_HEIGHT_DP + ROW_DIVIDER_DP)).toInt()
    return rows.coerceIn(0, MAX_WIDGET_MASKS)
}

internal fun shouldShowHeaderNewMaskLabel(
    width: Dp,
    fontScale: Float,
    labelLength: Int,
    showRefresh: Boolean,
): Boolean {
    val innerWidth = width.value - EXPANDED_HORIZONTAL_PADDING_DP
    val iconButtonsWidth = (if (showRefresh) MIN_TOUCH_TARGET_DP else 0) + MIN_TOUCH_TARGET_DP
    val estimatedPillWidth = NEW_MASK_PILL_CHROME_DP +
        labelLength * NEW_MASK_PILL_CHAR_WIDTH_DP * fontScale.coerceAtLeast(1f)
    return innerWidth - iconButtonsWidth - estimatedPillWidth >= MIN_HEADER_TITLE_WIDTH_DP
}

/** The same activity and action as the launcher shortcut: sign-in and App Lock rules included. */
private fun createMaskAction(context: Context) = actionStartActivity(
    Intent(context, QuickMaskActivity::class.java).setAction(ACTION_QUICK_MASK),
)

@Composable
// Through the hop: Glance stamps a data URI on the intent it sends, which would stop a plain
// launcher intent from matching the running task and stack a second MainActivity.
private fun openAppAction() = actionStartActivity(WidgetOpenMaskActivity.intent(LocalContext.current, maskId = null))

@Composable
private fun openWidgetOptInAction() = actionStartActivity(WidgetOptInActivity.intent(LocalContext.current))

@Composable
private fun openCustomCreateAction() = actionStartActivity(WidgetOpenMaskActivity.createMaskIntent(LocalContext.current))

@Composable
private fun openSignInAction() = actionStartActivity(WidgetOpenMaskActivity.signInIntent(LocalContext.current))

@Composable
internal fun FastMaskWidgetPreviewContent() {
    FastMaskWidgetTheme {
        CompactWidgetPill(
            markIcon = R.drawable.ic_quick_mask,
            markAction = null,
            pillLabel = LocalContext.current.getString(R.string.widget_new_mask),
            pillIconRes = R.drawable.ic_widget_add,
            pillAction = null,
        )
    }
}

@Composable
internal fun CompactWidgetContent(state: FastMaskWidgetState) {
    val context = LocalContext.current
    val markIcon = if (state is FastMaskWidgetState.Locked) {
        R.drawable.ic_widget_lock
    } else {
        R.drawable.ic_quick_mask
    }
    val (pillLabel, pillIconRes, pillAction) = when (state) {
        FastMaskWidgetState.Locked -> Triple(
            context.getString(R.string.app_lock_unlock),
            null,
            openAppAction(),
        )
        FastMaskWidgetState.SignedOut -> Triple(
            context.getString(R.string.widget_sign_in_action),
            null,
            openAppAction(),
        )
        FastMaskWidgetState.Demo -> Triple(
            context.getString(R.string.widget_sign_in_action),
            null,
            openSignInAction(),
        )
        FastMaskWidgetState.CreateOnly,
        is FastMaskWidgetState.Empty,
        is FastMaskWidgetState.Populated -> Triple(
            context.getString(R.string.widget_new_mask),
            R.drawable.ic_widget_add,
            createMaskAction(context),
        )
    }
    CompactWidgetPill(
        markIcon = markIcon,
        markAction = openAppAction(),
        pillLabel = pillLabel,
        pillIconRes = pillIconRes,
        pillAction = pillAction,
    )
}

@Composable
private fun CompactWidgetPill(
    @DrawableRes markIcon: Int,
    markAction: androidx.glance.action.Action?,
    pillLabel: String,
    @DrawableRes pillIconRes: Int?,
    pillAction: androidx.glance.action.Action?,
) {
    val context = LocalContext.current
    Row(
        modifier = GlanceModifier
            .fillMaxSize()
            .cornerRadius(28.dp)
            .background(GlanceTheme.colors.widgetBackground)
            .padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = GlanceModifier
                .size(MIN_TOUCH_TARGET_DP.dp)
                .let { base -> if (markAction != null) base.clickable(markAction) else base },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = GlanceModifier
                    .size(36.dp)
                    .cornerRadius(18.dp)
                    .background(GlanceTheme.colors.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    provider = ImageProvider(markIcon),
                    contentDescription = context.getString(R.string.app_name),
                    colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
                    modifier = GlanceModifier.size(20.dp),
                )
            }
        }

        Spacer(modifier = GlanceModifier.width(2.dp))

        CompactPrimaryPill(
            label = pillLabel,
            iconRes = pillIconRes,
            action = pillAction,
            modifier = GlanceModifier.defaultWeight(),
        )
    }
}

@Composable
private fun CompactPrimaryPill(
    label: String,
    iconRes: Int?,
    action: androidx.glance.action.Action?,
    modifier: GlanceModifier = GlanceModifier,
) {
    Box(
        modifier = modifier
            .height(MIN_TOUCH_TARGET_DP.dp)
            .let { base -> if (action != null) base.clickable(action) else base }
            .padding(end = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .height(36.dp)
                .cornerRadius(18.dp)
                .background(GlanceTheme.colors.primary)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (iconRes != null) {
                Image(
                    provider = ImageProvider(iconRes),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(GlanceTheme.colors.onPrimary),
                    modifier = GlanceModifier.size(16.dp),
                )
                Spacer(modifier = GlanceModifier.width(4.dp))
            }
            Text(
                text = label,
                style = TextStyle(
                    color = GlanceTheme.colors.onPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun ExpandedWidgetContent(state: FastMaskWidgetState) {
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .cornerRadius(24.dp)
            .background(GlanceTheme.colors.widgetBackground)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        when (state) {
            FastMaskWidgetState.Locked -> ExpandedStatusCard(
                iconRes = R.drawable.ic_widget_lock,
                titleRes = R.string.widget_locked_title,
                subtitleRes = R.string.widget_locked_subtitle,
                actionLabelRes = R.string.app_lock_prompt_title,
            )
            FastMaskWidgetState.SignedOut -> ExpandedStatusCard(
                iconRes = R.drawable.ic_quick_mask,
                titleRes = R.string.widget_signed_out_title,
                subtitleRes = R.string.widget_signed_out_subtitle,
                actionLabelRes = R.string.widget_sign_in_action,
            )
            FastMaskWidgetState.Demo -> ExpandedStatusCard(
                iconRes = R.drawable.ic_quick_mask,
                titleRes = R.string.widget_signed_out_title,
                subtitleRes = R.string.widget_signed_out_subtitle,
                actionLabelRes = R.string.widget_sign_in_action,
                action = openSignInAction(),
            )
            FastMaskWidgetState.CreateOnly -> {
                // No refresh here: there is no list to refresh.
                ExpandedMessageState(
                    titleRes = R.string.widget_hidden_title,
                    subtitleRes = R.string.widget_hidden_subtitle,
                    showRefresh = false,
                    actionLabelRes = R.string.widget_show_addresses_action,
                    action = openWidgetOptInAction(),
                )
            }
            is FastMaskWidgetState.Empty -> {
                val context = LocalContext.current
                val updatedLabel = state.cachedAt?.let {
                    context.getString(R.string.widget_updated_label, RelativeTime.format(context, it))
                }
                ExpandedMessageState(
                    titleRes = R.string.widget_empty_title,
                    subtitleRes = R.string.widget_empty_subtitle,
                    isRefreshing = state.refreshStatus.isRefreshing,
                    updatedLabel = updatedLabel,
                    refreshError = state.refreshStatus.error,
                    actionLabelRes = R.string.widget_new_mask,
                    action = createMaskAction(context),
                )
            }
            is FastMaskWidgetState.Populated -> {
                val context = LocalContext.current
                val updatedLabel = state.cachedAt?.let {
                    context.getString(R.string.widget_updated_label, RelativeTime.format(context, it))
                }
                ExpandedWidgetHeader(
                    isRefreshing = state.refreshStatus.isRefreshing,
                    updatedLabel = updatedLabel,
                )
                val error = state.refreshStatus.error
                val rows = state.masks.take(
                    widgetRowCount(
                        height = LocalSize.current.height,
                        hasErrorBanner = error != null,
                    ),
                )
                if (error != null) {
                    Spacer(modifier = GlanceModifier.height(8.dp))
                    InlineRefreshErrorStrip(
                        error = error,
                        isRefreshing = state.refreshStatus.isRefreshing,
                    )
                }
                if (rows.isNotEmpty()) {
                    Spacer(modifier = GlanceModifier.height(8.dp))
                    // A plain Column, not a LazyColumn: Glance backs collection rows with a mutable,
                    // empty-intent PendingIntent template that the widget host could fill in.
                    Column(modifier = GlanceModifier.fillMaxWidth()) {
                        rows.forEachIndexed { index, item ->
                            Column(modifier = GlanceModifier.fillMaxWidth()) {
                                MaskRowItem(item = item)
                                if (index < rows.lastIndex) {
                                    Box(
                                        modifier = GlanceModifier
                                            .fillMaxWidth()
                                            .height(1.dp)
                                            .background(GlanceTheme.colors.outline),
                                    ) {}
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExpandedWidgetHeader(
    showRefresh: Boolean = true,
    isRefreshing: Boolean = false,
    updatedLabel: String? = null,
) {
    val context = LocalContext.current
    Row(
        modifier = GlanceModifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = GlanceModifier
                .defaultWeight()
                .height(MIN_TOUCH_TARGET_DP.dp)
                .clickable(openAppAction()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = GlanceModifier
                    .size(32.dp)
                    .cornerRadius(10.dp)
                    .background(GlanceTheme.colors.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_quick_mask),
                    contentDescription = context.getString(R.string.app_name),
                    colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
                    modifier = GlanceModifier.size(18.dp),
                )
            }
            Spacer(modifier = GlanceModifier.width(10.dp))
            Column(modifier = GlanceModifier.defaultWeight()) {
                Text(
                    text = context.getString(R.string.app_name),
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurface,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    maxLines = 1,
                )
                if (updatedLabel != null) {
                    Text(
                        text = updatedLabel,
                        style = TextStyle(
                            color = GlanceTheme.colors.onSurfaceVariant,
                            fontSize = 11.sp,
                        ),
                        maxLines = 1,
                    )
                }
            }
        }

        if (showRefresh) {
            val refreshModifier = GlanceModifier
                .size(MIN_TOUCH_TARGET_DP.dp)
                .let { base ->
                    if (isRefreshing) {
                        base.semantics {
                            contentDescription = context.getString(R.string.widget_refreshing_cd)
                        }
                    } else {
                        base.clickable(actionRunCallback<RefreshWidgetAction>())
                    }
                }
            Box(
                modifier = refreshModifier,
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = GlanceModifier
                        .size(36.dp)
                        .cornerRadius(18.dp)
                        .background(GlanceTheme.colors.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isRefreshing) {
                        CircularProgressIndicator(
                            modifier = GlanceModifier.size(18.dp),
                            color = GlanceTheme.colors.primary,
                        )
                    } else {
                        Image(
                            provider = ImageProvider(R.drawable.ic_widget_refresh),
                            contentDescription = context.getString(R.string.widget_refresh_cd),
                            colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurfaceVariant),
                            modifier = GlanceModifier.size(18.dp),
                        )
                    }
                }
            }
        }

        Box(
            modifier = GlanceModifier
                .size(MIN_TOUCH_TARGET_DP.dp)
                .clickable(openCustomCreateAction()),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = GlanceModifier
                    .size(36.dp)
                    .cornerRadius(18.dp)
                    .background(GlanceTheme.colors.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_widget_custom_mask),
                    contentDescription = context.getString(R.string.widget_custom_mask_cd),
                    colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
                    modifier = GlanceModifier.size(18.dp),
                )
            }
        }

        val newMaskLabel = context.getString(R.string.widget_new_mask)
        val showNewMaskLabel = shouldShowHeaderNewMaskLabel(
            width = LocalSize.current.width,
            fontScale = context.resources.configuration.fontScale,
            labelLength = newMaskLabel.length,
            showRefresh = showRefresh,
        )
        if (showNewMaskLabel) {
            Box(
                modifier = GlanceModifier
                    .height(MIN_TOUCH_TARGET_DP.dp)
                    .clickable(createMaskAction(context)),
                contentAlignment = Alignment.Center,
            ) {
                Spacer(modifier = GlanceModifier.size(MIN_TOUCH_TARGET_DP.dp))
                Row(
                    modifier = GlanceModifier
                        .height(36.dp)
                        .cornerRadius(18.dp)
                        .background(GlanceTheme.colors.primary)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Image(
                        provider = ImageProvider(R.drawable.ic_widget_add),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(GlanceTheme.colors.onPrimary),
                        modifier = GlanceModifier.size(16.dp),
                    )
                    Spacer(modifier = GlanceModifier.width(4.dp))
                    Text(
                        text = newMaskLabel,
                        style = TextStyle(
                            color = GlanceTheme.colors.onPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        maxLines = 1,
                    )
                }
            }
        } else {
            Box(
                modifier = GlanceModifier
                    .size(MIN_TOUCH_TARGET_DP.dp)
                    .clickable(createMaskAction(context)),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = GlanceModifier
                        .size(36.dp)
                        .cornerRadius(18.dp)
                        .background(GlanceTheme.colors.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        provider = ImageProvider(R.drawable.ic_widget_add),
                        contentDescription = newMaskLabel,
                        colorFilter = ColorFilter.tint(GlanceTheme.colors.onPrimary),
                        modifier = GlanceModifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun InlineRefreshErrorStrip(
    error: WidgetRefreshError,
    isRefreshing: Boolean,
) {
    val context = LocalContext.current
    val actionLabel = when (error.action) {
        WidgetRefreshErrorAction.RETRY -> context.getString(R.string.error_retry)
        WidgetRefreshErrorAction.SIGN_IN -> context.getString(R.string.widget_sign_in_action)
    }
    val actionWrapperModifier = GlanceModifier
        .height(MIN_TOUCH_TARGET_DP.dp)
        .let { base ->
            when (error.action) {
                WidgetRefreshErrorAction.RETRY ->
                    if (isRefreshing) base else base.clickable(actionRunCallback<RefreshWidgetAction>())
                WidgetRefreshErrorAction.SIGN_IN ->
                    base.clickable(actionStartActivity(WidgetOpenMaskActivity.signInIntent(context)))
            }
        }

    Row(
        modifier = GlanceModifier
            .fillMaxWidth()
            .cornerRadius(12.dp)
            .background(GlanceTheme.colors.errorContainer)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val errorMaxLines = if (
            context.resources.configuration.fontScale > 1.3f &&
            LocalSize.current.height < 160.dp
        ) {
            1
        } else {
            2
        }
        Text(
            text = context.getString(error.messageRes),
            style = TextStyle(
                color = GlanceTheme.colors.onErrorContainer,
                fontSize = 12.sp,
            ),
            maxLines = errorMaxLines,
            modifier = GlanceModifier.defaultWeight(),
        )
        Spacer(modifier = GlanceModifier.width(8.dp))
        Box(
            modifier = actionWrapperModifier,
            contentAlignment = Alignment.Center,
        ) {
            Spacer(modifier = GlanceModifier.size(MIN_TOUCH_TARGET_DP.dp))
            Box(
                modifier = GlanceModifier
                    .height(30.dp)
                    .cornerRadius(15.dp)
                    .background(GlanceTheme.colors.error)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = actionLabel,
                    style = TextStyle(
                        color = GlanceTheme.colors.onError,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun MaskRowItem(item: FastMaskWidgetMaskItem) {
    val context = LocalContext.current
    Row(
        modifier = GlanceModifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = GlanceModifier
                .defaultWeight()
                .height(MIN_TOUCH_TARGET_DP.dp)
                .clickable(actionStartActivity(WidgetOpenMaskActivity.intent(context, item.id))),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (item.isPinned) {
                    Image(
                        provider = ImageProvider(R.drawable.ic_widget_pin),
                        contentDescription = context.getString(R.string.list_section_pinned),
                        colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
                        modifier = GlanceModifier.size(13.dp),
                    )
                    Spacer(modifier = GlanceModifier.width(4.dp))
                }
                Text(
                    text = item.label,
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurface,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    maxLines = 1,
                )
            }
            Spacer(modifier = GlanceModifier.height(2.dp))
            Text(
                text = item.email,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = 13.sp,
                ),
                maxLines = 1,
            )
        }

        Spacer(modifier = GlanceModifier.width(6.dp))

        Box(
            modifier = GlanceModifier
                .size(MIN_TOUCH_TARGET_DP.dp)
                .clickable(
                    actionRunCallback<CopyMaskAction>(
                        actionParametersOf(PARAM_MASK_ID to item.id),
                    ),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = GlanceModifier
                    .size(40.dp)
                    .cornerRadius(12.dp)
                    .background(GlanceTheme.colors.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_widget_copy),
                    contentDescription = context.getString(R.string.widget_copy_cd, item.label),
                    colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurfaceVariant),
                    modifier = GlanceModifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun ColumnScope.ExpandedMessageState(
    @StringRes titleRes: Int,
    @StringRes subtitleRes: Int,
    showRefresh: Boolean = true,
    isRefreshing: Boolean = false,
    updatedLabel: String? = null,
    refreshError: WidgetRefreshError? = null,
    @StringRes actionLabelRes: Int? = null,
    action: androidx.glance.action.Action? = null,
) {
    val context = LocalContext.current
    val hasAction = actionLabelRes != null && action != null
    val fontScale = context.resources.configuration.fontScale.coerceAtLeast(1f)
    val reservedHeight = EXPANDED_VERTICAL_PADDING_DP + MIN_TOUCH_TARGET_DP +
        if (refreshError != null) ERROR_BANNER_RESERVED_DP else 0f
    val availableBodyHeight = LocalSize.current.height.value - reservedHeight
    ExpandedWidgetHeader(
        showRefresh = showRefresh,
        isRefreshing = isRefreshing,
        updatedLabel = updatedLabel,
    )
    if (refreshError != null) {
        Spacer(modifier = GlanceModifier.height(8.dp))
        InlineRefreshErrorStrip(
            error = refreshError,
            isRefreshing = isRefreshing,
        )
    }
    val minBodyHeight = if (hasAction) MIN_TOUCH_TARGET_DP.toFloat() else 24f
    if (availableBodyHeight < minBodyHeight) {
        return
    }
    val showTitle = !hasAction || availableBodyHeight >= MIN_TOUCH_TARGET_DP + 28f * fontScale
    val showSubtitle = if (hasAction) {
        availableBodyHeight >= MIN_TOUCH_TARGET_DP + 64f * fontScale
    } else {
        availableBodyHeight >= 56f * fontScale
    }
    if (showTitle || showSubtitle) {
        Spacer(modifier = GlanceModifier.height(if (hasAction) 4.dp else 12.dp))
    }
    val bodyModifier = GlanceModifier
        .fillMaxWidth()
        .defaultWeight()
    Box(
        modifier = bodyModifier,
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (showTitle) {
                Text(
                    text = context.getString(titleRes),
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurface,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    maxLines = 1,
                )
            }
            if (showSubtitle) {
                Spacer(modifier = GlanceModifier.height(if (hasAction) 2.dp else 4.dp))
                Text(
                    text = context.getString(subtitleRes),
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurfaceVariant,
                        fontSize = 13.sp,
                    ),
                    maxLines = 2,
                )
            }
            if (actionLabelRes != null && action != null) {
                if (showTitle || showSubtitle) {
                    Spacer(modifier = GlanceModifier.height(4.dp))
                }
                ExpandedPrimaryPill(
                    labelRes = actionLabelRes,
                    action = action,
                )
            }
        }
    }
}

@Composable
private fun ExpandedStatusCard(
    @DrawableRes iconRes: Int,
    @StringRes titleRes: Int,
    @StringRes subtitleRes: Int,
    @StringRes actionLabelRes: Int,
    action: androidx.glance.action.Action = openAppAction(),
) {
    val context = LocalContext.current
    val availableHeight = LocalSize.current.height.value - EXPANDED_VERTICAL_PADDING_DP
    val fontScale = context.resources.configuration.fontScale.coerceAtLeast(1f)
    val showIcon = availableHeight >= 156f
    val showSubtitle = availableHeight >= MIN_TOUCH_TARGET_DP + 28f * fontScale + 40f * fontScale
    Column(
        modifier = GlanceModifier
            .fillMaxSize(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (showIcon) {
            Box(
                modifier = GlanceModifier
                    .size(40.dp)
                    .cornerRadius(20.dp)
                    .background(GlanceTheme.colors.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    provider = ImageProvider(iconRes),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
                    modifier = GlanceModifier.size(20.dp),
                )
            }
            Spacer(modifier = GlanceModifier.height(8.dp))
        }
        Text(
            text = context.getString(titleRes),
            style = TextStyle(
                color = GlanceTheme.colors.onSurface,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
        )
        if (showSubtitle) {
            Spacer(modifier = GlanceModifier.height(4.dp))
            Text(
                text = context.getString(subtitleRes),
                style = TextStyle(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = 13.sp,
                ),
                maxLines = 2,
            )
        }
        Spacer(modifier = GlanceModifier.height(6.dp))
        ExpandedPrimaryPill(
            labelRes = actionLabelRes,
            action = action,
        )
    }
}

@Composable
private fun ExpandedPrimaryPill(
    @StringRes labelRes: Int,
    action: androidx.glance.action.Action,
) {
    val context = LocalContext.current
    Box(
        modifier = GlanceModifier
            .height(MIN_TOUCH_TARGET_DP.dp)
            .clickable(action),
        contentAlignment = Alignment.Center,
    ) {
        Spacer(modifier = GlanceModifier.size(MIN_TOUCH_TARGET_DP.dp))
        Box(
            modifier = GlanceModifier
                .height(36.dp)
                .cornerRadius(18.dp)
                .background(GlanceTheme.colors.primary)
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = context.getString(labelRes),
                style = TextStyle(
                    color = GlanceTheme.colors.onPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
            )
        }
    }
}
