@file:OptIn(ExperimentalForeignApi::class)

package dev.claudefleet.mobile.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.cinterop.ExperimentalForeignApi
import platform.LocalAuthentication.LAContext
import platform.LocalAuthentication.LAPolicyDeviceOwnerAuthentication
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * LocalAuthentication: Touch ID or Face ID, whichever the phone has, and the
 * phone's passcode behind them. The policy is the device owner's, not the
 * biometric-only one: that one answers "cannot ask" after five failed matches
 * or once Face ID is switched off for the app in iOS Settings, neither of
 * which needs the passcode, and a lock that cannot ask is not shown — anyone
 * holding the phone could turn it off (review w38-1). This one is available
 * whenever a passcode is set and falls back to it. Face ID
 * needs `NSFaceIDUsageDescription` in `Info.plist`, which the app declares.
 * A fresh `LAContext` per ask, so one pass is never reused for the next ask.
 * The answer arrives on a private queue and goes back to the main one.
 */
@Composable
internal actual fun rememberBiometricGate(): BiometricGate = remember { IosBiometricGate() }

private class IosBiometricGate : BiometricGate {
    override val available: Boolean =
        LAContext().canEvaluatePolicy(LAPolicyDeviceOwnerAuthentication, error = null)

    override val hint: String get() = "Use Face ID, Touch ID or the phone's passcode to open it."

    override fun ask(reason: String, onResult: (Boolean) -> Unit) {
        LAContext().evaluatePolicy(LAPolicyDeviceOwnerAuthentication, localizedReason = reason) { ok, _ ->
            dispatch_async(dispatch_get_main_queue()) { onResult(ok) }
        }
    }
}
