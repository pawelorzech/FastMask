package com.fastmask.ui.navigation

import androidx.compose.animation.AnimatedContentScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NamedNavArgument
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.navArgument
import com.fastmask.domain.share.SharePrefill
import com.fastmask.domain.share.ShareRequest
import com.fastmask.quickmask.QuickMaskPostUnlockState
import com.fastmask.ui.adaptive.FastMaskAdaptiveRules
import com.fastmask.ui.adaptive.currentFastMaskAdaptiveInfo
import com.fastmask.ui.auth.LoginScreen
import com.fastmask.ui.create.CreateMaskedEmailScreen
import com.fastmask.ui.detail.MaskedEmailDetailScreen
import com.fastmask.ui.detail.consumeRotationNotice
import com.fastmask.ui.detail.pendingRotationNotice
import com.fastmask.ui.detail.postRotationNotice
import com.fastmask.ui.list.ListResult
import com.fastmask.ui.list.MaskedEmailListScreen
import com.fastmask.ui.list.consumeListResult
import com.fastmask.ui.list.consumePendingHygieneAudit
import com.fastmask.ui.list.pendingHygieneAudit
import com.fastmask.ui.list.pendingListResult
import com.fastmask.ui.list.postListResult
import com.fastmask.ui.list.postPendingHygieneAudit
import com.fastmask.ui.list.toArchivedResult
import com.fastmask.ui.pro.PRO_SOURCE_SETTINGS
import com.fastmask.ui.pro.ProScreen
import com.fastmask.ui.routes.NavRoutes
import com.fastmask.ui.routes.SettingsSectionFocus
import com.fastmask.ui.routes.resetTo
import com.fastmask.ui.settings.SettingsScreen
import com.fastmask.ui.welcome.WelcomeScreen
import com.fastmask.ui.workspace.MasksWorkspace
import com.fastmask.ui.workspace.consumePendingWorkspaceCreate
import com.fastmask.ui.workspace.consumePendingWorkspaceDetail
import com.fastmask.ui.workspace.pendingWorkspaceCreate
import com.fastmask.ui.workspace.pendingWorkspaceDetail
import com.fastmask.ui.workspace.postPendingWorkspaceCreate
import com.fastmask.ui.workspace.postPendingWorkspaceDetail

/**
 * Hands [result] to the list entry wherever it sits in the back stack: a share can
 * open Create on top of Settings, Pro or Detail, so `previousBackStackEntry` is not
 * always the list. No list entry on the stack means nothing is shown.
 */
private fun NavController.postToList(result: ListResult) {
    val list = try {
        getBackStackEntry(NavRoutes.EMAIL_LIST)
    } catch (_: IllegalArgumentException) {
        return
    }
    list.savedStateHandle.postListResult(result)
}

internal fun NavController.openMaskHygieneFromSettings() {
    val listEntry = try {
        getBackStackEntry(NavRoutes.EMAIL_LIST)
    } catch (_: IllegalArgumentException) {
        null
    }
    if (listEntry != null) {
        listEntry.savedStateHandle.postPendingHygieneAudit()
        // No fallback pop: on a second tap the list is already on top and popping it would leave a blank screen.
        popBackStack(NavRoutes.EMAIL_LIST, inclusive = false)
    } else {
        popBackStack()
    }
}

/**
 * Routes an external mask detail handoff (such as a Quick Mask notification tap)
 * into [MasksWorkspace] on expanded screens by popping back to [NavRoutes.EMAIL_LIST]
 * and posting [maskId] to its [androidx.lifecycle.SavedStateHandle], or navigates
 * directly to [NavRoutes.emailDetail] on compact screens.
 */
internal fun NavController.openMaskDetail(
    maskId: String,
    useWorkspace: Boolean,
) {
    if (useWorkspace) {
        if (currentDestination?.route != NavRoutes.EMAIL_LIST) {
            val popped = popBackStack(NavRoutes.EMAIL_LIST, inclusive = false)
            if (!popped) {
                navigate(NavRoutes.EMAIL_LIST) {
                    launchSingleTop = true
                }
            }
        }
        val listEntry = try {
            getBackStackEntry(NavRoutes.EMAIL_LIST)
        } catch (_: IllegalArgumentException) {
            null
        }
        if (listEntry != null) {
            listEntry.savedStateHandle.postPendingWorkspaceDetail(maskId)
            return
        }
    }
    navigate(NavRoutes.emailDetail(maskId)) {
        launchSingleTop = true
    }
}

/**
 * Routes an external mask create handoff (such as an incoming share) into
 * [MasksWorkspace] on expanded screens by popping back to [NavRoutes.EMAIL_LIST]
 * and posting [prefill]'s domain to its [androidx.lifecycle.SavedStateHandle], or
 * navigates directly to [NavRoutes.createEmail] on compact screens.
 */
internal fun NavController.openMaskCreate(
    prefill: SharePrefill? = null,
    expandCustom: Boolean = false,
    useWorkspace: Boolean,
) {
    if (useWorkspace) {
        if (currentDestination?.route != NavRoutes.EMAIL_LIST) {
            val popped = popBackStack(NavRoutes.EMAIL_LIST, inclusive = false)
            if (!popped) {
                navigate(NavRoutes.EMAIL_LIST) {
                    launchSingleTop = true
                }
            }
        }
        val listEntry = try {
            getBackStackEntry(NavRoutes.EMAIL_LIST)
        } catch (_: IllegalArgumentException) {
            null
        }
        if (listEntry != null) {
            listEntry.savedStateHandle.postPendingWorkspaceCreate(
                forDomain = if (expandCustom) prefill?.forDomain else prefill?.forDomain.orEmpty(),
                expandCustom = expandCustom,
            )
            return
        }
    }
    navigate(NavRoutes.createEmail(prefill = prefill, expandCustom = expandCustom)) {
        launchSingleTop = true
    }
}

private fun NavGraphBuilder.appScreen(
    route: String,
    layerRoles: MutableMap<String, TransitionLayerRole>,
    arguments: List<NamedNavArgument> = emptyList(),
    content: @Composable AnimatedContentScope.(NavBackStackEntry) -> Unit,
) = screen(
    route = route,
    arguments = arguments,
    layerRole = { id -> layerRoles[id] ?: TransitionLayerRole.NONE },
    onDisposeEntry = { id -> layerRoles.remove(id) },
    content = content,
)

@Composable
fun FastMaskNavHost(
    navController: NavHostController,
    startDestination: String,
    modifier: Modifier = Modifier,
    quickMaskPostUnlockState: QuickMaskPostUnlockState = QuickMaskPostUnlockState.Idle,
    onQuickMaskPostUnlockStateConsumed: (QuickMaskPostUnlockState) -> Boolean = { true },
    heldShare: ShareRequest? = null,
    onDismissHeldShare: () -> Unit = {},
) {
    val specs = rememberNavMotionSpecs()
    val layerRoles = remember { mutableMapOf<String, TransitionLayerRole>() }

    // Keep the current entry under Login so cancelling returns to the user's filters,
    // scroll position or draft; login success still replaces the stack with a fresh list.
    val onReauthenticate: () -> Unit = {
        navController.navigate(NavRoutes.login(modal = true)) { launchSingleTop = true }
    }

    NavHost(
        navController = navController,
        startDestination = startDestination,
        modifier = modifier,
        enterTransition = {
            val style = resolveStyle(isPop = false)
            layerRoles[targetState.id] = style.enterLayerRole()
            enterTransitionFor(style, specs)
        },
        exitTransition = {
            val style = resolveStyle(isPop = false)
            layerRoles[initialState.id] = style.exitLayerRole()
            exitTransitionFor(style, specs)
        },
        popEnterTransition = {
            val style = resolveStyle(isPop = true)
            layerRoles[targetState.id] = style.enterLayerRole()
            enterTransitionFor(style, specs)
        },
        popExitTransition = {
            val style = resolveStyle(isPop = true)
            layerRoles[initialState.id] = style.exitLayerRole()
            exitTransitionFor(style, specs)
        },
    ) {
        appScreen(route = NavRoutes.WELCOME, layerRoles = layerRoles) {
            WelcomeScreen(
                onSignIn = {
                    navController.navigate(NavRoutes.login(modal = false)) { launchSingleTop = true }
                },
                onEnterDemo = {
                    navController.resetTo(NavRoutes.EMAIL_LIST)
                },
            )
        }

        appScreen(
            route = NavRoutes.LOGIN,
            layerRoles = layerRoles,
            arguments = listOf(
                navArgument(NavRoutes.ARG_LOGIN_MODAL) {
                    type = NavType.BoolType
                    defaultValue = false
                },
            ),
        ) { entry ->
            val isModal = entry.arguments?.getBoolean(NavRoutes.ARG_LOGIN_MODAL) == true
            val canNavigateBack = remember(entry) { navController.previousBackStackEntry != null }
            LoginScreen(
                onLoginSuccess = {
                    navController.resetTo(NavRoutes.EMAIL_LIST)
                },
                onEnterDemo = if (isModal) {
                    {}
                } else {
                    { navController.resetTo(NavRoutes.EMAIL_LIST) }
                },
                isModal = isModal,
                heldShare = if (isModal) null else heldShare,
                onDismissHeldShare = onDismissHeldShare,
                onNavigateBack = if (isModal || canNavigateBack) {
                    {
                        if (navController.previousBackStackEntry != null) {
                            navController.popBackStack()
                        } else {
                            navController.resetTo(NavRoutes.WELCOME)
                        }
                    }
                } else {
                    null
                },
            )
        }

        appScreen(route = NavRoutes.EMAIL_LIST, layerRoles = layerRoles) { entry ->
            val pendingResult by entry.savedStateHandle.pendingListResult().collectAsStateWithLifecycle()
            val pendingHygieneAudit by entry.savedStateHandle.pendingHygieneAudit().collectAsStateWithLifecycle()
            val pendingDetailId by entry.savedStateHandle.pendingWorkspaceDetail().collectAsStateWithLifecycle()
            val pendingCreate by entry.savedStateHandle.pendingWorkspaceCreate().collectAsStateWithLifecycle()
            val adaptiveInfo = currentFastMaskAdaptiveInfo()
            if (FastMaskAdaptiveRules.usesWorkspace(adaptiveInfo)) {
                MasksWorkspace(
                    onNavigateToSettings = {
                        navController.navigate(NavRoutes.settings()) { launchSingleTop = true }
                    },
                    onNavigateToSettingsSection = { section ->
                        navController.navigate(NavRoutes.settings(section)) { launchSingleTop = true }
                    },
                    onSignInFromBanner = {
                        navController.resetTo(NavRoutes.login(modal = false))
                    },
                    onReauthenticate = onReauthenticate,
                    externalPendingResult = pendingResult,
                    onExternalResultConsumed = { entry.savedStateHandle.consumeListResult(it) },
                    externalPendingHygieneAudit = pendingHygieneAudit,
                    onExternalHygieneAuditConsumed = { entry.savedStateHandle.consumePendingHygieneAudit() },
                    externalPendingDetailId = pendingDetailId,
                    onExternalDetailConsumed = { entry.savedStateHandle.consumePendingWorkspaceDetail(it) },
                    externalPendingCreate = pendingCreate,
                    onExternalCreateConsumed = { entry.savedStateHandle.consumePendingWorkspaceCreate(it) },
                    quickMaskPostUnlockState = quickMaskPostUnlockState,
                    onQuickMaskPostUnlockStateConsumed = onQuickMaskPostUnlockStateConsumed,
                )
            } else {
                MaskedEmailListScreen(
                    onNavigateToCreate = {
                        navController.navigate(NavRoutes.createEmail()) { launchSingleTop = true }
                    },
                    onNavigateToCreateForQuery = { query ->
                        navController.navigate(NavRoutes.createEmail(SharePrefill(forDomain = query))) {
                            launchSingleTop = true
                        }
                    },
                    onNavigateToDetail = { emailId ->
                        navController.navigate(NavRoutes.emailDetail(emailId)) { launchSingleTop = true }
                    },
                    onNavigateToSettings = {
                        navController.navigate(NavRoutes.settings()) { launchSingleTop = true }
                    },
                    onNavigateToSettingsSection = { section ->
                        navController.navigate(NavRoutes.settings(section)) { launchSingleTop = true }
                    },
                    onSignInFromBanner = {
                        navController.resetTo(NavRoutes.login(modal = false))
                    },
                    onReauthenticate = onReauthenticate,
                    pendingResult = pendingResult,
                    onResultConsumed = { entry.savedStateHandle.consumeListResult(it) },
                    pendingHygieneAudit = pendingHygieneAudit,
                    onHygieneAuditConsumed = { entry.savedStateHandle.consumePendingHygieneAudit() },
                    quickMaskPostUnlockState = quickMaskPostUnlockState,
                    onQuickMaskPostUnlockStateConsumed = onQuickMaskPostUnlockStateConsumed,
                )
            }
        }

        appScreen(
            route = NavRoutes.SETTINGS,
            layerRoles = layerRoles,
            arguments = listOf(
                navArgument(NavRoutes.ARG_SETTINGS_SECTION) {
                    type = NavType.StringType
                    defaultValue = ""
                },
            ),
        ) { entry ->
            val focusSection = SettingsSectionFocus.fromRouteValue(
                entry.arguments?.getString(NavRoutes.ARG_SETTINGS_SECTION),
            )
            SettingsScreen(
                onNavigateBack = {
                    navController.popBackStack()
                },
                onLogout = {
                    navController.resetTo(NavRoutes.WELCOME)
                },
                onSignInFromDemo = {
                    navController.resetTo(NavRoutes.login(modal = false))
                },
                onNavigateToPro = { source ->
                    navController.navigate(NavRoutes.pro(source)) { launchSingleTop = true }
                },
                onOpenMaskHygiene = {
                    navController.openMaskHygieneFromSettings()
                },
                focusSection = focusSection,
            )
        }

        appScreen(
            route = NavRoutes.PRO,
            layerRoles = layerRoles,
            arguments = listOf(
                navArgument(NavRoutes.ARG_SOURCE) {
                    type = NavType.StringType
                    defaultValue = PRO_SOURCE_SETTINGS
                },
            ),
        ) {
            ProScreen(
                onNavigateBack = {
                    navController.popBackStack()
                },
            )
        }

        appScreen(
            route = NavRoutes.CREATE_EMAIL,
            layerRoles = layerRoles,
            arguments = listOf(
                navArgument(NavRoutes.ARG_FOR_DOMAIN) {
                    type = NavType.StringType
                    defaultValue = ""
                },
                navArgument(NavRoutes.ARG_EXPAND_CUSTOM) {
                    type = NavType.BoolType
                    defaultValue = false
                },
            ),
        ) { entry ->
            val expandCustom = entry.arguments?.getBoolean(NavRoutes.ARG_EXPAND_CUSTOM) == true
            CreateMaskedEmailScreen(
                onNavigateBack = {
                    navController.popBackStack()
                },
                onCreated = { created ->
                    navController.postToList(
                        ListResult.Created(
                            email = created.email,
                            session = created.session,
                            accountGeneration = created.accountGeneration,
                            accountOwner = created.accountOwner,
                            processNonce = created.processNonce,
                        ),
                    )
                    navController.popBackStack()
                },
                onOpenExistingMask = { emailId ->
                    navController.navigate(NavRoutes.emailDetail(emailId)) {
                        popUpTo(NavRoutes.CREATE_EMAIL) { inclusive = true }
                        launchSingleTop = true
                    }
                },
                onSignInFromBanner = {
                    navController.resetTo(NavRoutes.login(modal = false))
                },
                onReauthenticate = onReauthenticate,
                expandCustom = expandCustom,
            )
        }

        appScreen(
            route = NavRoutes.EMAIL_DETAIL,
            layerRoles = layerRoles,
            arguments = listOf(
                navArgument(NavRoutes.ARG_EMAIL_ID) { type = NavType.StringType },
            ),
        ) { entry ->
            val pendingRotationNotice by entry.savedStateHandle.pendingRotationNotice().collectAsStateWithLifecycle()
            MaskedEmailDetailScreen(
                onNavigateBack = {
                    navController.popBackStack()
                },
                onArchived = { id, previousState, removedWatch ->
                    navController.postToList(removedWatch.toArchivedResult(id, previousState))
                    navController.popBackStack()
                },
                onPermanentlyDeleted = { id ->
                    navController.postToList(ListResult.PermanentlyDeleted(id))
                    navController.popBackStack()
                },
                onNavigateToSettings = {
                    navController.navigate(NavRoutes.settings()) { launchSingleTop = true }
                },
                onRotated = { notice ->
                    navController.navigate(NavRoutes.emailDetail(notice.newEmailId)) {
                        popUpTo(NavRoutes.EMAIL_DETAIL) { inclusive = true }
                        launchSingleTop = true
                    }
                    navController.currentBackStackEntry?.savedStateHandle?.postRotationNotice(notice)
                },
                pendingRotationNotice = pendingRotationNotice,
                onRotationNoticeConsumed = { entry.savedStateHandle.consumeRotationNotice(it) },
                onSignInFromBanner = {
                    navController.resetTo(NavRoutes.login(modal = false))
                },
                onReauthenticate = onReauthenticate,
            )
        }
    }
}
