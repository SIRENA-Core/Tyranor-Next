package com.tyranor.next.core.game.launch

import com.tyranor.next.core.game.save.sync.SaveSyncLaunchAdmission
import com.tyranor.next.core.game.save.sync.withSaveSyncLaunchAdmission
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** JVM coverage of the admission and completion boundaries, without an Android Activity. */
class BuiltinLaunchAdmissionTest {
    private val directory = SaveSyncLaunchAdmission.Directory("builtin-launch-directory")
    private val admissions = listOf(
        directory,
        SaveSyncLaunchAdmission.Disabled,
        SaveSyncLaunchAdmission.Unresolved,
        SaveSyncLaunchAdmission.Unmanaged,
    )

    @Test
    fun successfulAdmissionCompletesExactlyOnceOnTheSelectedPath() = runBlocking {
        for (admission in admissions) {
            val events = mutableListOf<String>()
            val result = withSaveSyncLaunchAdmission(
                resolve = { admission },
                managed = { admitted ->
                    assertEquals(admission as? SaveSyncLaunchAdmission.Directory, admitted)
                    completeDispatchedGameLaunch(
                        onDispatched = { events += "managed" },
                        recordRecent = { events += "recent" },
                    )
                },
                unmanaged = {
                    completeDispatchedGameLaunch(
                        onDispatched = { events += "unmanaged" },
                        recordRecent = { events += "recent" },
                    )
                },
            )
            val path = if (admission == SaveSyncLaunchAdmission.Unmanaged) "unmanaged" else "managed"
            assertSame(LaunchResult.Success, result)
            assertEquals(listOf(path, "recent"), events)
        }
    }

    @Test
    fun preparationFailureIsReturnedOnceWithoutTryingAnotherPath() = runBlocking {
        val failure = LaunchResult.Failure.EngineLibraryPackFailed("fvp")
        for (admission in admissions) {
            val attempts = mutableListOf<String>()
            val result = withSaveSyncLaunchAdmission<LaunchResult>(
                resolve = { admission },
                managed = {
                    attempts += "managed"
                    failure
                },
                unmanaged = {
                    attempts += "unmanaged"
                    failure
                },
            )
            assertSame(failure, result)
            val path = if (admission == SaveSyncLaunchAdmission.Unmanaged) "unmanaged" else "managed"
            assertEquals(listOf(path), attempts)
        }
    }

    @Test
    fun cancellationInsideAdmissionPropagatesAndReleasesTheDirectoryForRetry() = runBlocking {
        for (admission in admissions) {
            val cancelled = CancellationException("cancel before dispatch")
            var attempts = 0
            try {
                withSaveSyncLaunchAdmission<Unit>(
                    resolve = { admission },
                    managed = {
                        attempts++
                        throw cancelled
                    },
                    unmanaged = {
                        attempts++
                        throw cancelled
                    },
                )
                throw AssertionError("Cancellation was swallowed")
            } catch (observed: CancellationException) {
                assertSame(cancelled, observed)
            }
            assertEquals(1, attempts)
            val retried = withTimeout(5_000) {
                withSaveSyncLaunchAdmission(
                    resolve = { directory },
                    managed = { it },
                    unmanaged = { error("Expected directory admission") },
                )
            }
            assertEquals(directory, retried)
        }
    }

    @Test
    fun systemNnnResourceRetrySignalReturnsWithoutRedispatchingUnderTheLock() = runBlocking {
        var attempts = 0
        val result = withTimeout(5_000) {
            withSaveSyncLaunchAdmission<LaunchResult?>(
                resolve = { directory },
                managed = {
                    check(++attempts == 1) { "Only the caller may retry resource preparation" }
                    null
                },
                unmanaged = { error("Expected directory admission") },
            )
        }
        assertNull(result)
        assertEquals(1, attempts)
    }
}
