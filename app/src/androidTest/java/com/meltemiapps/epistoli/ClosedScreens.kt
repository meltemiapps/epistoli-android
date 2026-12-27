package com.meltemiapps.epistoli

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.SystemClock
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList

/** Every closed main screen, held weakly: one that stays in memory is a leak. Look before a test, not after: Compose's test rule keeps its own screen until the test is over. */
object ClosedScreens : Application.ActivityLifecycleCallbacks {
    private val closed = CopyOnWriteArrayList<WeakReference<Activity>>()
    private var watching = false

    fun watch(app: Application) { if (!watching) { watching = true; app.registerActivityLifecycleCallbacks(this) } }

    /** How many are still in memory once they have had [patience] ms to go. Android lets go of a closed screen in its own time. */
    fun left(patience: Long = 10_000): Int {
        val start = SystemClock.uptimeMillis()
        while (true) {
            Runtime.getRuntime().gc(); System.runFinalization()
            closed.removeAll { it.get() == null }
            val took = SystemClock.uptimeMillis() - start
            if (closed.isEmpty() || took > patience) return closed.size.also { closed.clear() }
            Thread.sleep(50)
        }
    }

    override fun onActivityDestroyed(activity: Activity) { if (activity is MainActivity) closed += WeakReference(activity) }
    override fun onActivityCreated(activity: Activity, state: Bundle?) {}
    override fun onActivityStarted(activity: Activity) {}
    override fun onActivityResumed(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivityStopped(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
}
