package vn.cuongdso.pccc

import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import vn.cuongdso.pccc.ui.runBleBlockingCall

class BleBlockingCallTest {
    @Test
    fun timeoutInterruptsBlockingGattCall() = runBlocking {
        val entered = CountDownLatch(1)
        val interrupted = AtomicBoolean(false)
        try {
            runBleBlockingCall(100) {
                entered.countDown()
                try {
                    CountDownLatch(1).await()
                } catch (e: InterruptedException) {
                    interrupted.set(true)
                    throw e
                }
            }
            throw AssertionError("Expected the BLE call to time out")
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            assertTrue(entered.await(1, TimeUnit.SECONDS))
            assertTrue(interrupted.get())
        }
    }

    @Test
    fun callerCancellationInterruptsBlockingGattCall() = runBlocking {
        val entered = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val operation = async(Dispatchers.Default) {
            runBleBlockingCall(30_000) {
                entered.countDown()
                try {
                    CountDownLatch(1).await()
                } catch (e: InterruptedException) {
                    interrupted.countDown()
                    throw e
                }
            }
        }
        assertTrue(entered.await(1, TimeUnit.SECONDS))
        operation.cancelAndJoin()
        assertTrue(interrupted.await(1, TimeUnit.SECONDS))
    }

    @Test
    fun blockingGattFailurePropagates() = runBlocking {
        val expected = IllegalStateException("gatt write rejected")
        val actual = runCatching { runBleBlockingCall(1_000) { throw expected } }.exceptionOrNull()
        assertTrue(actual is IllegalStateException && actual.message == expected.message)
    }
}
