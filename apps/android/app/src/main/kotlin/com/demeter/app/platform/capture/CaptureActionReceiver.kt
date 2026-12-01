package com.demeter.app.platform.capture

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.demeter.app.DemeterApp
import com.demeter.app.platform.NotificationHelper
import com.demeter.app.platform.widget.UsageWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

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
                if (app.container.repository.undoImport(importId)) {
                    app.container.reconciler.reconcile("inbox")
                    UsageWidget.refresh(app)
                }
                NotificationHelper.cancel(app, NotificationHelper.importTag(importId))
            } finally {
                pending.finish()
            }
        }
    }
}
