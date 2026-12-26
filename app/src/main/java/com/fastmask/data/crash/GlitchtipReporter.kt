package com.fastmask.data.crash

import android.content.Context
import android.os.Build
import com.fastmask.BuildConfig
import com.fastmask.domain.crash.CrashReporter
import io.sentry.Sentry
import io.sentry.android.core.SentryAndroid

/**
 * The Sentry SDK pointed at the developer's self-hosted GlitchTip (https://errors.orzech.me), next to Crashlytics.
 * Same seam as [FirebaseCrashlyticsReporter]: two data-free switches, no way to pass data into a report.
 *
 * The SDK never starts on its own (`io.sentry.auto-init` is off in the manifest): it starts here only when the user
 * allows crash reports and a non-debug build carries a DSN, and it closes when they switch them off. A report holds the stack
 * trace, device model, Android and app version and the build id; `beforeSend` nulls `user`, so no installation id either: no PII, no breadcrumbs, no tracing, no
 * sessions, no screenshots, view hierarchy or thread dump, no replay.
 *
 * [deleteUnsentReports] is a no-op: the Sentry SDK offers no public call to purge its offline queue.
 */
class GlitchtipReporter(
    private val context: Context,
    private val dsn: String,
) : CrashReporter {

    override fun setCollectionEnabled(enabled: Boolean) {
        if (shouldRun(enabled, dsn)) start() else Sentry.close()
    }

    override fun deleteUnsentReports() = Unit

    private fun start() {
        // Robolectric tests run the real app class; their failures must not reach the production GlitchTip.
        if (Sentry.isEnabled() || Build.FINGERPRINT == "robolectric") return
        SentryAndroid.init(context.applicationContext) { options ->
            options.dsn = dsn
            options.environment = "production"
            // Errors and ANRs only.
            options.isSendDefaultPii = false
            options.tracesSampleRate = null
            options.isEnableAutoSessionTracking = false
            options.isAttachScreenshot = false
            options.isAttachViewHierarchy = false
            options.isAttachThreads = false
            options.sessionReplay.sessionSampleRate = null
            options.sessionReplay.onErrorSampleRate = null
            // No breadcrumbs: screen names, taps and system events stay on the device.
            options.maxBreadcrumbs = 0
            options.isEnableActivityLifecycleBreadcrumbs = false
            options.isEnableAppComponentBreadcrumbs = false
            options.isEnableSystemEventBreadcrumbs = false
            options.isEnableAppLifecycleBreadcrumbs = false
            options.isEnableNetworkEventBreadcrumbs = false
            options.isEnableUserInteractionBreadcrumbs = false
            options.isEnableUserInteractionTracing = false
            options.setBeforeSend { event, _ ->
                event.user = null
                // The SDK also puts its installation id on the device context.
                event.contexts.device?.id = null
                event.serverName = null
                event
            }
        }
    }

    internal companion object {
        fun shouldRun(enabled: Boolean, dsn: String, debugBuild: Boolean = BuildConfig.DEBUG): Boolean =
            enabled && !debugBuild && dsn.isNotBlank()
    }
}
