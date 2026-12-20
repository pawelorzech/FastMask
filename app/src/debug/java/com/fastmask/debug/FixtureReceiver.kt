package com.fastmask.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.fastmask.data.repository.DemoMaskedEmailRepositoryImpl
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Debug-only switch for the break-UI fixtures, at the repository boundary (demo mode only):
 * `adb shell am broadcast -n com.fastmask/.debug.FixtureReceiver --es fixture worst`
 * Values: demo, worst, empty, one, two, five, twenty_two, thousand.
 * `--ez cache true` makes demo mode expose its list as the cached list (create screen duplicate warning).
 */
@AndroidEntryPoint
class FixtureReceiver : BroadcastReceiver() {
    @Inject lateinit var demoRepository: DemoMaskedEmailRepositoryImpl

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.hasExtra("cache")) {
            demoRepository.exposeCache = intent.getBooleanExtra("cache", false)
            Log.i("FixtureReceiver", "cache ${demoRepository.exposeCache}")
        }
        val name = intent.getStringExtra("fixture")?.uppercase() ?: return
        val fixture = runCatching { DemoFixture.valueOf(name) }.getOrNull() ?: run {
            Log.w("FixtureReceiver", "unknown fixture $name")
            return
        }
        demoRepository.seed = { now -> fixtureMasks(fixture, now) }
        demoRepository.reseed()
        Log.i("FixtureReceiver", "fixture $fixture")
    }
}
