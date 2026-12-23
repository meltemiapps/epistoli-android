package com.meltemiapps.epistoli

import android.content.Intent

/** Nothing: the shipping build has no test or demo switches. */
object TestHooks {
    const val isDemo = false
    fun strictMode() {}
    @Suppress("UNUSED_PARAMETER") suspend fun beforeOpen(intent: Intent, app: EpistoliApp) {}
}
