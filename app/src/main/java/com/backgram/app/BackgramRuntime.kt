package com.backgram.app

import android.content.Context
import com.backgram.app.telegram.TdLibManager

/** One process-wide TDLib manager shared by the UI and WorkManager workers. */
object BackgramRuntime {
    @Volatile private var instance: TdLibManager? = null

    fun telegram(context: Context): TdLibManager =
        instance ?: synchronized(this) {
            instance ?: TdLibManager(context.applicationContext).also { instance = it }
        }
}
