package org.jellyfin.mobile.romeserver

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.work.Worker
import androidx.work.WorkerParameters

/** Romeserver: Pausen-Zeitgeber über Android – weckt auch eine eingefrorene App ([SplashHandoff.idleFire]). */
class RsIdleWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        Handler(Looper.getMainLooper()).post { SplashHandoff.idleFire() }
        return Result.success()
    }
}
