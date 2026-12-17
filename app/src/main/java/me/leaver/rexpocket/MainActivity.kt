package me.leaver.rexpocket

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import me.leaver.rexpocket.alerts.Alerts
import me.leaver.rexpocket.data.AppLocales
import me.leaver.rexpocket.diagnostics.Diagnostics
import me.leaver.rexpocket.terminal.TerminalFrameCache
import me.leaver.rexpocket.ui.RexPocketApp
import me.leaver.rexpocket.ui.RexViewModel

class MainActivity : ComponentActivity() {
    private val modelLazy = viewModels<RexViewModel>()
    private val model: RexViewModel by modelLazy

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocales.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // singleTask covers normal launches; the process gate also guards exceptional intent
        // flags/task recreation. Allow a fresh launch to take over from a finishing instance
        // whose onDestroy() has not run yet, so relaunches and alert taps are never dropped.
        if (!activityOwners.claim(
                candidate = this,
                canReplace = { it.isFinishing || it.isDestroyed },
                onReplace = { it.beginTeardownForReplacement() },
            )
        ) {
            if (savedInstanceState == null) activityOwners.current?.acceptAlert(intent)
            finish()
            return
        }
        enableEdgeToEdge()
        // The journal that holds the last few hours, a recording the last process left running (a
        // bug that kills the app is the one worth recording), and the crash handler that writes a
        // failure into it before the app goes.
        Diagnostics.install(this)
        if (model.alerts.value) Alerts.channels(this) else Alerts.refreshExistingChannels(this)
        // A tapped alert opens its pane; a recreated activity has already acted on its intent.
        if (savedInstanceState == null) acceptAlert(intent)
        setContent { RexPocketApp(model) }
    }

    private fun acceptAlert(intent: Intent) {
        if (activityOwners.current === this && !isFinishing && !isDestroyed) {
            Alerts.consume(intent)?.let(model::openAlert)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        activityOwners.current?.acceptAlert(intent)
    }

    // Leaving the app is the usual trigger for a tunnel that has to find its way back, so the
    // moment it happens belongs in the diagnostics next to the node's own log.
    override fun onStart() {
        super.onStart()
        if (activityOwners.current === this) Diagnostics.event(LIFECYCLE_TAG, "foreground")
    }

    override fun onStop() {
        if (activityOwners.current === this) Diagnostics.event(LIFECYCLE_TAG, "background")
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            TerminalFrameCache.clear()
        }
    }

    private fun beginTeardownForReplacement() {
        if (modelLazy.isInitialized()) model.teardownForReplacement()
    }

    override fun onDestroy() {
        try {
            // A finishing activity's ViewModelStore clears during this call. Its teardown is
            // registered before a new Activity can claim the process gate on Main.
            super.onDestroy()
        } finally {
            activityOwners.release(this)
        }
    }
}

private val activityOwners = ActivityOwnerGate<MainActivity>()

private const val LIFECYCLE_TAG = "RexPocketLife"
