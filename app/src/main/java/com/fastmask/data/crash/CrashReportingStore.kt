package com.fastmask.data.crash

import android.content.Context
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import com.fastmask.data.local.BooleanPreferenceMigration
import com.fastmask.data.local.settingsDataStore

val Context.crashReportingDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "crash_reporting",
    corruptionHandler = CrashReporting.OPTED_OUT_ON_CORRUPTION,
    produceMigrations = { context -> listOf(CrashOptOutMigration(context.settingsDataStore)) },
)

/**
 * A user who opted out before the update is still opted out after it. The old key
 * is removed in [cleanUp], which DataStore runs only after the migrated data has
 * been persisted: a crash in between repeats the migration rather than losing the
 * choice.
 */
internal class CrashOptOutMigration(
    oldStore: DataStore<Preferences>,
) : DataMigration<Preferences> by BooleanPreferenceMigration(oldStore, CrashReporting.KEY)
