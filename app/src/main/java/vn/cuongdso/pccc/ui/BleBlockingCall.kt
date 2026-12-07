package vn.cuongdso.pccc.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Runs Espressif's synchronous GATT entry points away from the UI and interrupts them on timeout. */
internal suspend fun <T> runBleBlockingCall(timeoutMillis: Long, call: () -> T): T =
    withTimeout(timeoutMillis) {
        withContext(Dispatchers.IO) {
            runInterruptible(block = call)
        }
    }
