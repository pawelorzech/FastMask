package com.fastmask.data.crash

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.preferencesOf
import com.fastmask.core.runSuspendCatching
import com.fastmask.domain.crash.CrashReporter
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

/**
 * **Preference.** Opt-out: no key means ENABLED, which is what a fresh install
 * and every installation updating into the version that introduced the key get.
 * The key name is a contract with already-installed copies; renaming it silently
 * re-enables collection for everyone who opted out.
 *
 * **Policy.** Debug builds never collect, whatever the user says, so a
 * development crash cannot reach the production console.
 *
 * **Unreadable is not a decision.** "No key" (default on) and "the store could
 * not be read" are kept apart internally. A failed read says nothing about what
 * the user chose, and Crashlytics persists its own collection flag, so at
 * startup an unreadable preference leaves the SDK alone. Collapsing the two
 * would let a transient DataStore failure re-enable collection for someone who
 * had opted out.
 *
 * Construction does no I/O and touches no SDK: Hilt injects this object on the
 * main thread, before `super.onCreate()`.
 */
class CrashReporting(
    private val dataStore: DataStore<Preferences>,
    private val reporter: CrashReporter,
    private val isDebugBuild: Boolean,
    private val onFailure: (Throwable) -> Unit = {},
) {
    private sealed interface Stored {
        data class Value(
            val enabled: Boolean,
        ) : Stored

        data object Missing : Stored

        data object Unreadable : Stored
    }

    private val Stored.enabledOrDefault: Boolean
        get() = if (this is Stored.Value) enabled else DEFAULT_ENABLED

    @Volatile
    private var lastKnown: Stored? = null

    /**
     * Serialises [applyAtStartup] and [setEnabled]: a slow startup read must not
     * apply the old value to the SDK after the user has already switched it.
     */
    private val applyLock = Mutex()

    private val stored: Flow<Stored>
        get() =
            dataStore.data
                .map { preferences ->
                    // asMap() rather than the get operator: Preferences.Key equality is
                    // by name alone, so a value of the wrong type under this name would
                    // make preferences[KEY] an unchecked cast whose ClassCastException
                    // surfaces at an unpredictable point downstream.
                    when (val value = preferences.asMap()[KEY]) {
                        null -> Stored.Missing
                        is Boolean -> Stored.Value(value)
                        else -> Stored.Unreadable
                    }
                }
                // A corrupt or unreadable file surfaces as an IOException on the data
                // flow. Anything else (including cancellation) is a real bug.
                .catch { throwable ->
                    if (throwable is IOException) emit(Stored.Unreadable) else throw throwable
                }.onEach { if (it != Stored.Unreadable) lastKnown = it }

    /**
     * An unreadable store shows the last definite answer when there is one: a
     * transient read failure must not flip a known opt-out back to "enabled".
     * With no prior answer it falls back to the default.
     */
    val enabled: Flow<Boolean>
        get() =
            stored.map { current ->
                if (current == Stored.Unreadable) {
                    (lastKnown ?: current).enabledOrDefault
                } else {
                    current.enabledOrDefault
                }
            }

    fun enabledBlocking(): Boolean =
        lastKnown?.enabledOrDefault
            ?: runCatching { runBlocking { enabled.first() } }.getOrDefault(DEFAULT_ENABLED)

    /**
     * Crashlytics auto-initialises with collection on, so the stored opt-out has
     * to be re-applied on every start. Never throws except `CancellationException`:
     * the SDK throws `IllegalStateException` where `FirebaseInitProvider` never ran.
     */
    suspend fun applyAtStartup() {
        applyLock.withLock {
            val current =
                runSuspendCatching { stored.first() }.getOrElse {
                    onFailure(it)
                    return@withLock
                }
            if (current == Stored.Unreadable) return@withLock

            runSuspendCatching { applyToSdk(current.enabledOrDefault) }.onFailure(onFailure)
        }
    }

    /**
     * Applies the SDK first and persists second, on purpose: a write that fails
     * (full disk) still leaves collection stopped for this session instead of
     * turning the opt-out into a silent no-op.
     */
    suspend fun setEnabled(enabled: Boolean) {
        applyLock.withLock {
            runSuspendCatching { applyToSdk(enabled) }.onFailure(onFailure)
            dataStore.edit { preferences -> preferences[KEY] = enabled }
            lastKnown = Stored.Value(enabled)
        }
    }

    /**
     * Firebase persists a runtime opt-out immediately but applies `false` on the
     * next app run, so the privacy policy must not claim the current process
     * stops instantly. Collection is switched off *before* queued reports are
     * dropped; the other way round, a crash landing in between is written back
     * after the purge. Deletion follows the preference, not the policy result:
     * a debug build collects nothing, but an explicit opt-out still has to drop
     * whatever an earlier release build left queued.
     */
    private fun applyToSdk(userEnabled: Boolean) {
        reporter.setCollectionEnabled(!isDebugBuild && userEnabled)
        if (!userEnabled) reporter.deleteUnsentReports()
    }

    companion object {
        private const val KEY_NAME = "crash_reporting_enabled"
        internal val KEY = booleanPreferencesKey(KEY_NAME)

        /**
         * What a corrupt store becomes: an explicit opt-out. An empty store would
         * read as "never set", which is ENABLED.
         */
        internal val OPTED_OUT_ON_CORRUPTION: ReplaceFileCorruptionHandler<Preferences> =
            ReplaceFileCorruptionHandler { preferencesOf(KEY to false) }

        private const val DEFAULT_ENABLED = true
    }
}
