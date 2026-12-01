package com.demeter.app.platform.capture

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.demeter.app.DemeterApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Handles "Undo" on an automatic-import notification. Not exported: only our own PendingIntent reaches it. */
class CaptureActionReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_UNDO_IMPORT = "com.demeter.app.UNDO_IMPORT"
        const val EXTRA_IMPORT_ID = "importId"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_UNDO_IMPORT) return
        val importId = intent.getStringExtra(EXTRA_IMPORT_ID) ?: return
        val app = context.applicationContext as DemeterApp
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (!ImportUndo.undo(app, importId)) {
                    // The notification goes either way, so say that nothing changed rather
                    // than let the tap pass for a successful Undo.
                    withContext(Dispatchers.Main) {
                        Toast.makeText(app, "Nothing to undo: this update is no longer the latest reading.", Toast.LENGTH_LONG).show()
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }
}
