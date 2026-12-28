package com.example.appsearch

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class PackageChangeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val pendingResult = goAsync()
        Thread {
            try {
                AppRepository.get(context).refreshBlocking()
            } finally {
                pendingResult.finish()
            }
        }.start()
    }
}
