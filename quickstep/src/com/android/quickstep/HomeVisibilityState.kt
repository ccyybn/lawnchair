/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.quickstep

import android.os.IBinder
import android.os.Parcel
import android.os.RemoteException
import android.util.Log
import android.view.InsetsState
import android.view.WindowInsets
import com.android.launcher3.Utilities
import com.android.launcher3.config.FeatureFlags
import com.android.launcher3.util.Executors
import com.android.wm.shell.shared.IHomeTransitionListener
import com.android.wm.shell.shared.IHomeTransitionListener.Stub
import com.android.wm.shell.shared.IShellTransitions
import java.util.concurrent.CopyOnWriteArrayList

/** Class to track visibility state of Launcher */
class HomeVisibilityState {

    @Volatile
    var isHomeVisible = true
        private set

    @Volatile
    var isHomeBehindDesktop = false
        private set

    @Volatile var navbarInsetPosition = 0

    private var listeners = CopyOnWriteArrayList<VisibilityChangeListener>()

    fun addListener(l: VisibilityChangeListener) = listeners.add(l)

    fun removeListener(l: VisibilityChangeListener) = listeners.remove(l)

    fun init(transitions: IShellTransitions?) {
        if (!FeatureFlags.enableHomeTransitionListener()) return
        try {
            transitions?.setHomeTransitionListener(
                object : Stub() {
                    override fun onTransact(
                        code: Int,
                        data: Parcel,
                        reply: Parcel?,
                        flags: Int,
                    ): Boolean {
                        if (android.os.Build.VERSION.SDK_INT >= 37
                                && code == IBinder.FIRST_CALL_TRANSACTION) {
                            // LC-Note: Android 17 adds two more booleans to this callback.
                            data.enforceInterface(IHomeTransitionListener.DESCRIPTOR)
                            val isVisible = data.readBoolean()
                            val keyguardGoingAwayOrWaking = data.readBoolean()
                            val behindDesktop = data.readBoolean()
                            data.enforceNoDataAvail()
                            handleHomeVisibilityChanged(
                                isVisible,
                                keyguardGoingAwayOrWaking,
                                behindDesktop,
                            )
                            return true
                        }
                        return super.onTransact(code, data, reply, flags)
                    }

                    override fun onHomeVisibilityChanged(isVisible: Boolean) {
                        // Android 16 and earlier only send the visibility bit.
                        handleHomeVisibilityChanged(
                            isVisible,
                            keyguardGoingAwayOrWaking = false,
                            behindDesktop = false,
                        )
                    }

                    private fun handleHomeVisibilityChanged(
                        isVisible: Boolean,
                        keyguardGoingAwayOrWaking: Boolean,
                        behindDesktop: Boolean,
                    ) {
                        Utilities.postAsyncCallback(Executors.MAIN_EXECUTOR.handler) {
                            val homeVisibilityChanged = isHomeVisible != isVisible
                            isHomeVisible = isVisible
                            isHomeBehindDesktop = behindDesktop
                            listeners.forEach {
                                if (homeVisibilityChanged ||
                                    it.handleDesktopVisibilityOnlyChanges()
                                ) {
                                    it.onHomeVisibilityChanged(
                                        isVisible,
                                        keyguardGoingAwayOrWaking,
                                        behindDesktop,
                                    )
                                }
                            }
                        }
                    }

                    override fun onDisplayInsetsChanged(insetsState: InsetsState) {
                        val displayFrame = insetsState.displayFrame
                        val bottomInset =
                            if (Utilities.ATLEAST_BAKLAVA_1) {
                                insetsState
                                    .calculateInsets(
                                        displayFrame,
                                        displayFrame,
                                        WindowInsets.Type.navigationBars(),
                                        false,
                                    )
                                    .bottom
                            } else {
                                // pE-TODO(QuickSwitch-Baklava): Investigate
                                val method = InsetsState::class.java.getMethod(
                                    "calculateInsets",
                                    android.graphics.Rect::class.java,
                                    Integer.TYPE,
                                    java.lang.Boolean.TYPE
                                )
                                val insets = method.invoke(insetsState, displayFrame, WindowInsets.Type.navigationBars(), false) as android.graphics.Insets
                                insets.bottom
                            }
                        navbarInsetPosition = displayFrame.bottom - bottomInset
                    }
                }
            )
        } catch (e: RemoteException) {
            Log.w(TAG, "Failed call setHomeTransitionListener", e)
        }
    }

    interface VisibilityChangeListener {
        /** Whether this listener needs callbacks when only the desktop visibility changes. */
        fun handleDesktopVisibilityOnlyChanges(): Boolean

        fun onHomeVisibilityChanged(
            isVisible: Boolean,
            keyguardGoingAwayOrWaking: Boolean,
            behindDesktop: Boolean,
        )
    }

    override fun toString() = "{HomeVisibilityState isHomeVisible=$isHomeVisible}"

    companion object {

        private const val TAG = "HomeVisibilityState"
    }
}
