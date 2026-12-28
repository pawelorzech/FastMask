package com.fastmask.ui.auth

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fastmask.domain.auth.TokenFormat
import com.fastmask.domain.share.ShareRequest
import com.fastmask.R
import com.fastmask.ui.common.ContentWidth
import com.fastmask.ui.common.readableWidth
import com.fastmask.ui.common.rememberEchoedText
import com.fastmask.ui.components.expressive.ExpressiveTextField
import com.fastmask.ui.accessibility.expandableStateDescription
import com.fastmask.ui.accessibility.politeLiveRegion
import com.fastmask.ui.accessibility.screenHeading
import com.fastmask.core.platform.openExternalIntent
import com.fastmask.ui.components.ButtonLoadingLabel
import com.fastmask.ui.components.ButtonLoadingStyle
import com.fastmask.ui.theme.FastMaskTheme
import kotlinx.coroutines.launch

@Composable
fun LoginScreen(
    onLoginSuccess: () -> Unit,
    onEnterDemo: () -> Unit,
    isModal: Boolean = false,
    heldShare: ShareRequest? = null,
    onDismissHeldShare: () -> Unit = {},
    onNavigateBack: (() -> Unit)? = null,
    viewModel: LoginViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var showToken by rememberSaveable { mutableStateOf(false) }
    var settingsOpenFailed by remember { mutableStateOf(false) }
    val clipboard = LocalClipboard.current
    val pasteScope = rememberCoroutineScope()
    val context = LocalContext.current
    val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                is LoginEvent.LoginSuccess -> onLoginSuccess()
                is LoginEvent.EnterDemo -> if (!isModal) onEnterDemo()
            }
        }
    }

    LoginContent(
        uiState = uiState,
        showToken = showToken,
        settingsOpenFailed = settingsOpenFailed,
        isModal = isModal,
        heldShare = heldShare,
        onDismissHeldShare = onDismissHeldShare,
        onTokenChange = viewModel::onTokenChange,
        onToggleShowToken = { showToken = !showToken },
        // Reads the clipboard ONLY from this tap: Android 12+ shows a system
        // toast for every read. An empty or non-text clip (no item text)
        // goes to the ViewModel as "" so the tap always gets an answer.
        onPaste = {
            pasteScope.launch {
                val clip = clipboard.getClipEntry()?.clipData
                val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text
                viewModel.onTokenPasted(text?.toString().orEmpty())
            }
        },
        onLogin = { viewModel.login() },
        onOpenTokenSettings = {
            settingsOpenFailed = !openExternalIntent(
                context,
                // BROWSABLE narrows the candidates to real browsers: a bare ACTION_VIEW https
                // intent matches any component declaring that filter, and the destination is
                // the page where the user is about to type their Fastmail password.
                Intent(Intent.ACTION_VIEW, Uri.parse(TOKEN_SETTINGS_URL))
                    .addCategory(Intent.CATEGORY_BROWSABLE),
            )
        },
        onEnterDemo = if (isModal) ({}) else viewModel::enterDemoMode,
        onBack = onNavigateBack ?: if (isModal) ({ backDispatcher?.onBackPressed(); Unit }) else null,
    )
}

@Composable
internal fun LoginContent(
    uiState: LoginUiState,
    showToken: Boolean,
    settingsOpenFailed: Boolean,
    onTokenChange: (String) -> Unit,
    onToggleShowToken: () -> Unit,
    onPaste: () -> Unit,
    onLogin: () -> Unit,
    onOpenTokenSettings: () -> Unit,
    onEnterDemo: () -> Unit,
    onBack: (() -> Unit)? = null,
    isModal: Boolean = false,
    heldShare: ShareRequest? = null,
    onDismissHeldShare: () -> Unit = {},
    initiallyExpanded: Boolean = !isModal && uiState.token.isBlank(),
) {
    val haptic = LocalHapticFeedback.current
    val working = stringResource(R.string.state_working)
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val loginBusy = uiState.operation == LoginOperation.LOGIN
    val demoBusy = uiState.operation == LoginOperation.ENTER_DEMO
    val showPromotedTokenSettings = uiState.token.isBlank() && !uiState.missingScope
    val buttonHeight = ButtonDefaults.MediumContainerHeight

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack, shapes = IconButtonDefaults.shapes()) {
                            Icon(
                                imageVector = if (isModal) Icons.Filled.Close else Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(
                                    if (isModal) R.string.action_close else R.string.navigate_back,
                                ),
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                scrollBehavior = scrollBehavior,
            )
        },
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .consumeWindowInsets(paddingValues)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .readableWidth(ContentWidth.Form)
                .padding(horizontal = 24.dp)
                .padding(top = 4.dp, bottom = 32.dp),
        ) {
            // Gaps are padding on each item, not Arrangement.spacedBy: the
            // collapsed AnimatedVisibility items below would still be given a gap.
            LoginHero()

            Text(
                text = stringResource(R.string.login_intro),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(top = 16.dp),
            )

            val liveHeldShare = if (isModal) null else heldShare
            SpringVisibility(visible = liveHeldShare != null) {
                val displayedShare = rememberLast(liveHeldShare)
                val sharedDomain = displayedShare?.prefill?.forDomain
                    ?.removePrefix("https://")
                    ?.removePrefix("http://")
                    ?.takeIf { it.isNotBlank() }
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Share,
                            contentDescription = null,
                        )
                        Text(
                            text = if (sharedDomain != null) {
                                stringResource(R.string.login_pending_share_domain, sharedDomain)
                            } else {
                                stringResource(R.string.login_pending_share_generic)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f).politeLiveRegion(),
                        )
                        IconButton(
                            onClick = onDismissHeldShare,
                            shapes = IconButtonDefaults.shapes(),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(R.string.login_pending_share_dismiss),
                            )
                        }
                    }
                }
            }

            // Token input. Paste and show/hide both live in the field's trailing
            // slot rather than beside the field, so nothing jumps down at exactly
            // the moment the user reaches for Paste to correct the token.
            val typedToken = rememberEchoedText(uiState.token)
            ExpressiveTextField(
                value = typedToken.text,
                onValueChange = {
                    typedToken.type(TokenFormat.sanitizePasted(it))
                    onTokenChange(it)
                },
                modifier = Modifier.fillMaxWidth().padding(top = 28.dp),
                enabled = !uiState.isLoading,
                label = stringResource(R.string.login_api_token_label),
                placeholder = stringResource(R.string.login_api_token_placeholder),
                trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                                onPaste()
                            },
                            enabled = !uiState.isLoading,
                        ) {
                            Text(stringResource(R.string.login_paste_button))
                        }
                        val motion = MaterialTheme.motionScheme
                        val iconFade = motion.fastEffectsSpec<Float>()
                        val iconScale = motion.fastSpatialSpec<Float>()
                        IconButton(
                            onClick = {
                                haptic.performHapticFeedback(
                                    if (showToken) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn,
                                )
                                onToggleShowToken()
                            },
                        ) {
                            AnimatedContent(
                                targetState = showToken,
                                transitionSpec = {
                                    (fadeIn(iconFade) + scaleIn(iconScale, initialScale = 0.9f)) togetherWith
                                        (fadeOut(iconFade) + scaleOut(iconScale, targetScale = 0.9f))
                                },
                                label = "showTokenIcon",
                            ) { visible ->
                                Icon(
                                    imageVector = if (visible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                    contentDescription = stringResource(
                                        if (visible) R.string.login_hide_token else R.string.login_show_token,
                                    ),
                                )
                            }
                        }
                    }
                },
                supportingText = uiState.errorRes?.let { res ->
                    { Text(text = stringResource(res), modifier = Modifier.politeLiveRegion()) }
                },
                isError = uiState.errorRes != null,
                visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onLogin() }),
            )

            SpringVisibility(visible = uiState.missingScope) {
                FilledTonalButton(
                    onClick = onOpenTokenSettings,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.padding(top = 12.dp),
                ) {
                    Text(stringResource(R.string.login_error_missing_scope_action))
                }
            }

            // Shown here, outside HowToCard: the promoted button, the card, and the
            // missing-scope button all open the token page, and any of them can fail.
            SpringVisibility(visible = settingsOpenFailed) {
                Text(
                    text = stringResource(R.string.login_open_browser_failed),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(top = 8.dp).politeLiveRegion(),
                )
            }

            val liveWarning = uiState.warningRes
            SpringVisibility(visible = liveWarning != null) {
                val warningRes = rememberLast(liveWarning)
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Info,
                            contentDescription = null,
                            modifier = Modifier.padding(top = 1.dp),
                        )
                        if (warningRes != null) {
                            Text(
                                text = stringResource(warningRes),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.politeLiveRegion(),
                            )
                        }
                    }
                }
            }

            Button(
                onClick = {
                    if (!loginBusy) onLogin()
                },
                enabled = uiState.token.isNotBlank() && (uiState.operation == null || loginBusy),
                shapes = ButtonDefaults.shapesFor(buttonHeight),
                contentPadding = ButtonDefaults.contentPaddingFor(buttonHeight),
                modifier = Modifier.fillMaxWidth().padding(top = 20.dp).heightIn(min = buttonHeight),
            ) {
                ButtonLoadingLabel(
                    loading = loginBusy,
                    loadingDescription = working,
                    label = stringResource(R.string.login_button),
                    icon = Icons.Filled.Key,
                    iconSize = ButtonDefaults.iconSizeFor(buttonHeight),
                    iconSpacing = ButtonDefaults.iconSpacingFor(buttonHeight),
                    style = ButtonLoadingStyle.Crossfade,
                )
            }

            SpringVisibility(visible = showPromotedTokenSettings) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        onClick = onOpenTokenSettings,
                        enabled = !uiState.isLoading,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.login_open_token_settings))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = stringResource(R.string.login_instructions_step4),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            HowToCard(
                onOpenTokenSettings = onOpenTokenSettings,
                initiallyExpanded = initiallyExpanded,
                showTokenSettingsButton = !showPromotedTokenSettings,
                modifier = Modifier.padding(top = 20.dp),
            )

            if (!isModal) {
                TextButton(
                    onClick = onEnterDemo,
                    enabled = !uiState.isLoading,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                ) {
                    ButtonLoadingLabel(
                        loading = demoBusy,
                        loadingDescription = working,
                        label = stringResource(R.string.login_try_demo),
                        style = ButtonLoadingStyle.Crossfade,
                    )
                }
            }
        }
    }
}

/**
 * login_hero pre-joins the prefix and accent per locale (a Kotlin join breaks
 * ja/zh spacing and Arabic proclitics). login_hero_accent carries the
 * "masked mail" fragment verbatim, only so it can be located here and coloured.
 */
@Composable
private fun LoginHero() {
    val heroCombined = stringResource(R.string.login_hero)
    val heroAccent = stringResource(R.string.login_hero_accent)
    val heroSuffix = stringResource(R.string.login_hero_suffix)
    val accentColor = MaterialTheme.colorScheme.primary
    val accentStart = heroCombined.indexOf(heroAccent)
    val annotated = buildAnnotatedString {
        if (heroAccent.isNotEmpty() && accentStart >= 0) {
            val accentEnd = accentStart + heroAccent.length
            append(heroCombined.substring(0, accentStart))
            withStyle(SpanStyle(color = accentColor)) {
                append(heroCombined.substring(accentStart, accentEnd))
            }
            append(heroCombined.substring(accentEnd))
        } else {
            // A translation edit broke containment of the accent fragment
            // inside login_hero. Render the whole line plain rather than crash
            // or highlight the wrong text.
            append(heroCombined)
        }
        append(heroSuffix)
    }
    Text(
        text = annotated,
        style = MaterialTheme.typography.headlineLargeEmphasized,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.screenHeading(),
    )
}

@Composable
private fun HowToCard(
    onOpenTokenSettings: () -> Unit,
    initiallyExpanded: Boolean,
    showTokenSettingsButton: Boolean,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable { mutableStateOf(initiallyExpanded) }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val motion = MaterialTheme.motionScheme
    val corner by androidx.compose.animation.core.animateDpAsState(
        targetValue = if (pressed) 8.dp else 20.dp,
        animationSpec = motion.fastSpatialSpec<Dp>(),
        label = "howToCorner",
    )
    val chevron by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = motion.defaultSpatialSpec<Float>(),
        label = "howToChevron",
    )

    Surface(
        shape = RoundedCornerShape(corner.coerceAtLeast(0.dp)),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column {
            val expandedLabel = stringResource(R.string.state_expanded)
            val collapsedLabel = stringResource(R.string.state_collapsed)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable(
                        interactionSource = interaction,
                        indication = LocalIndication.current,
                        role = Role.Button,
                        onClick = { expanded = !expanded },
                    )
                    .expandableStateDescription(
                        expanded = expanded,
                        expandedLabel = expandedLabel,
                        collapsedLabel = collapsedLabel,
                    )
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.HelpOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = stringResource(R.string.login_instructions_title),
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.Filled.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.graphicsLayer { rotationZ = chevron },
                )
            }

            SpringVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val steps = listOf(
                        stringResource(R.string.login_instructions_step1),
                        stringResource(R.string.login_instructions_step2),
                        stringResource(R.string.login_instructions_step3),
                        stringResource(R.string.login_instructions_step4),
                        stringResource(R.string.login_instructions_step5),
                    )
                    steps.forEachIndexed { index, step ->
                        Row {
                            Text(
                                text = "${index + 1}.",
                                style = MaterialTheme.typography.labelLargeEmphasized,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.width(28.dp),
                            )
                            Text(
                                text = step,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (showTokenSettingsButton) {
                        TextButton(
                            onClick = onOpenTokenSettings,
                            shapes = ButtonDefaults.shapes(),
                        ) {
                            Text(stringResource(R.string.login_open_token_settings))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SpringVisibility(visible: Boolean, content: @Composable () -> Unit) {
    val motion = MaterialTheme.motionScheme
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
        exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
    ) {
        content()
    }
}

@Composable
private fun <T : Any> rememberLast(value: T?): T? {
    var last by remember { mutableStateOf(value) }
    if (value != null && value != last) last = value
    return value ?: last
}

private val previewIdle = LoginUiState()

@Composable
private fun LoginPreviewHost(
    state: LoginUiState,
    showToken: Boolean = false,
    isModal: Boolean = false,
    initiallyExpanded: Boolean = !isModal && state.token.isBlank(),
    settingsOpenFailed: Boolean = false,
    dark: Boolean = false,
) {
    FastMaskTheme(darkTheme = dark) {
        LoginContent(
            uiState = state,
            showToken = showToken,
            settingsOpenFailed = settingsOpenFailed,
            onTokenChange = {},
            onToggleShowToken = {},
            onPaste = {},
            onLogin = {},
            onOpenTokenSettings = {},
            onEnterDemo = {},
            onBack = if (isModal) ({}) else null,
            isModal = isModal,
            initiallyExpanded = initiallyExpanded,
        )
    }
}

@Preview(name = "Login empty light", showBackground = true, widthDp = 360, heightDp = 800)
@Composable
private fun LoginEmptyLightPreview() = LoginPreviewHost(previewIdle)

@Preview(name = "Login empty dark", showBackground = true, widthDp = 360, heightDp = 800)
@Composable
private fun LoginEmptyDarkPreview() = LoginPreviewHost(previewIdle, dark = true)

@Preview(name = "Login shape warning + steps", showBackground = true, widthDp = 360, heightDp = 1000)
@Composable
private fun LoginWarningPreview() = LoginPreviewHost(
    LoginUiState(token = "abcd-not-a-token", warningRes = R.string.login_token_warning_shape),
    showToken = true,
    initiallyExpanded = true,
)

@Preview(name = "Login missing scope error", showBackground = true, widthDp = 360, heightDp = 800)
@Composable
private fun LoginScopeErrorPreview() = LoginPreviewHost(
    LoginUiState(
        token = "fmu1-0000",
        error = LoginError.MissingScope,
    ),
)

@Preview(name = "Login loading", showBackground = true, widthDp = 360, heightDp = 800)
@Composable
private fun LoginLoadingPreview() = LoginPreviewHost(
    LoginUiState(token = "fmu1-0000", operation = LoginOperation.LOGIN),
)
