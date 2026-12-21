package com.fastmask.data.crash

import com.fastmask.domain.crash.CrashReporter

/**
 * Fans the two data-free switches out to every backend. One backend failing (Crashlytics throws where
 * `FirebaseApp` never initialised) must not leave the other one running after an opt-out, so every backend is
 * called and the first failure is rethrown afterwards for [CrashReporting] to report.
 */
class CompositeCrashReporter(private vararg val reporters: CrashReporter) : CrashReporter {

    override fun setCollectionEnabled(enabled: Boolean) = forEachBackend { it.setCollectionEnabled(enabled) }

    override fun deleteUnsentReports() = forEachBackend { it.deleteUnsentReports() }

    private fun forEachBackend(action: (CrashReporter) -> Unit) {
        var first: Throwable? = null
        for (reporter in reporters) {
            try {
                action(reporter)
            } catch (failure: Throwable) {
                if (first == null) first = failure else first.addSuppressed(failure)
            }
        }
        first?.let { throw it }
    }
}
