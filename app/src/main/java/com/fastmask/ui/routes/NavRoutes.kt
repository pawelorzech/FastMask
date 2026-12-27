package com.fastmask.ui.routes

import android.net.Uri
import androidx.navigation.NavController
import com.fastmask.domain.share.SharePrefill

enum class SettingsSectionFocus(val routeValue: String) {
    APPEARANCE("appearance"),
    QUICK_ACCESS("quick_access"),
    WATCH_ALERTS("watch_alerts"),
    ;

    companion object {
        fun fromRouteValue(value: String?): SettingsSectionFocus? =
            entries.firstOrNull { it.routeValue == value }
    }
}

object NavRoutes {
    const val ARG_EMAIL_ID = "emailId"
    const val ARG_FOR_DOMAIN = "forDomain"
    const val ARG_EXPAND_CUSTOM = "expandCustom"
    const val ARG_SOURCE = "source"
    const val ARG_LOGIN_MODAL = "modal"
    const val ARG_SETTINGS_SECTION = "section"

    const val WELCOME = "welcome"
    const val LOGIN = "login?$ARG_LOGIN_MODAL={$ARG_LOGIN_MODAL}"
    const val EMAIL_LIST = "email_list"
    const val CREATE_EMAIL = "create_email?$ARG_FOR_DOMAIN={$ARG_FOR_DOMAIN}&$ARG_EXPAND_CUSTOM={$ARG_EXPAND_CUSTOM}"
    const val EMAIL_DETAIL = "email_detail/{$ARG_EMAIL_ID}"
    const val SETTINGS = "settings?$ARG_SETTINGS_SECTION={$ARG_SETTINGS_SECTION}"
    const val BACKUP_RESTORE = "backup_restore"
    const val PRO = "pro?$ARG_SOURCE={$ARG_SOURCE}"

    fun login(modal: Boolean = false): String = "login?$ARG_LOGIN_MODAL=$modal"

    /** Percent-encoded so `/`, `?` and `&` inside a shared origin do not break the route. */
    fun createEmail(prefill: SharePrefill? = null, expandCustom: Boolean = false): String =
        "create_email?$ARG_FOR_DOMAIN=${Uri.encode(prefill?.forDomain.orEmpty())}&$ARG_EXPAND_CUSTOM=$expandCustom"

    fun emailDetail(emailId: String): String = "email_detail/$emailId"

    fun settings(focus: SettingsSectionFocus? = null): String =
        if (focus == null) "settings" else "settings?$ARG_SETTINGS_SECTION=${focus.routeValue}"

    /** @param source paywall entry point for funnel analytics (no user data). */
    fun pro(source: String): String = "pro?$ARG_SOURCE=$source"
}

/** Opens [route] as the only screen, so back leaves the app instead of returning to a previous session. */
fun NavController.resetTo(route: String) {
    navigate(route) {
        popUpTo(0) { inclusive = true }
        launchSingleTop = true
    }
}
