package com.github.djbigmuh.minutewatcher.core.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.github.djbigmuh.minutewatcher.core.data.di.DataStoreKeys
import com.github.djbigmuh.minutewatcher.core.model.IdentitySource
import com.github.djbigmuh.minutewatcher.core.model.SimIdentity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class SimIdentityPersistenceConcurrencyTest {
    @get:Rule
    val tmpFolder = TemporaryFolder()

    @Test
    fun `concurrent save waits for migration`() {
        runTest {
            val dataStore =
                PreferenceDataStoreFactory.create(scope = backgroundScope) {
                    tmpFolder.newFile("identity_concurrency_${UUID.randomUUID()}.preferences_pb")
                }
            val migrationService: IdentityMigrationService = mock()
            val persistence = SimIdentityPersistence(dataStore, migrationService)
            val identity = SimIdentity("stable_id", 101, 1, IdentitySource.SUBSCRIPTION_ID, isStable = false)
            val migrationEntered = CountDownLatch(1)
            val finishMigration = CountDownLatch(1)

            whenever(migrationService.migrateLegacyData(identity)).thenAnswer {
                migrationEntered.countDown()
                check(finishMigration.await(5, TimeUnit.SECONDS))
                IdentityMigrationService.MigrationOutcome(migrated = 1)
            }

            val firstSave = async(Dispatchers.IO) { persistence.saveSimIdentitiesInfo(listOf(identity)) }
            assertTrue(withContext(Dispatchers.IO) { migrationEntered.await(5, TimeUnit.SECONDS) })

            val secondSave = async(Dispatchers.IO) { persistence.saveSimIdentitiesInfo(listOf(identity)) }
            delay(150)

            val prefsWhileMigrationBlocked = withContext(Dispatchers.IO) { dataStore.data.first() }
            assertNull(
                "Slot metadata must not be persisted while the identity migration is still running",
                prefsWhileMigrationBlocked[DataStoreKeys.slotIndexKey(identity.stableId)],
            )

            finishMigration.countDown()
            firstSave.await()
            secondSave.await()

            val finalPrefs = withContext(Dispatchers.IO) { dataStore.data.first() }
            assertEquals(1, finalPrefs[DataStoreKeys.slotIndexKey(identity.stableId)])
        }
    }
}
