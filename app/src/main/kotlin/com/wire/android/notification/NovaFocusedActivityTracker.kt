/*
 * Nova E2E
 * Copyright (C) 2026 Avegando AI Labs LLC
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see http://www.gnu.org/licenses/.
 */

package com.wire.android.notification

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.wire.android.ui.AppLockActivity
import com.wire.android.ui.calling.CallActivity
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.lang.ref.WeakReference

/**
 * Nova foreground ringing: which Nova activity is resumed right now. Registered once by the application.
 * Read only on the main thread.
 */
@SingleIn(AppScope::class)
class NovaFocusedActivityTracker @Inject constructor() : Application.ActivityLifecycleCallbacks {

    private var resumed: WeakReference<Activity>? = null

    /**
     * A Nova activity is resumed, its window has the input focus, and it is neither in picture-in-picture nor in
     * multi-window mode (split screen or free-form show other content next to it). Otherwise false.
     */
    fun isNovaWindowFocused(): Boolean {
        val activity = resumed?.get() ?: return false
        if (activity.isFinishing || !activity.hasWindowFocus()) return false
        return !activity.isInPictureInPictureMode && !activity.isInMultiWindowMode
    }

    /** The resumed Nova activity is a call screen (ringing, outgoing, ongoing or an end screen). */
    fun isCallScreenInFront(): Boolean = resumed?.get() is CallActivity

    /** The Nova app lock (PIN) screen is the resumed activity. */
    fun isAppLockInFront(): Boolean = resumed?.get() is AppLockActivity

    override fun onActivityResumed(activity: Activity) {
        resumed = WeakReference(activity)
    }

    override fun onActivityPaused(activity: Activity) {
        if (resumed?.get() === activity) resumed = null
    }

    override fun onActivityDestroyed(activity: Activity) {
        if (resumed?.get() === activity) resumed = null
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
}
