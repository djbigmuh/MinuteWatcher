package com.github.djbigmuh.minutewatcher.core.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.github.djbigmuh.minutewatcher.core.common.di.SimDataStore
import com.github.djbigmuh.minutewatcher.core.common.util.AppLogger
import com.github.djbigmuh.minutewatcher.core.common.util.firstWithTimeout
import com.github.djbigmuh.minutewatcher.core.data.SimIdentityPersistence.Companion.SAVE_TIMEOUT_MS
import com.github.djbigmuh.minutewatcher.core.data.di.DataStoreKeys
import com.github.djbigmuh.minutewatcher.core.model.SimIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.milliseconds

/**
 * Handles persistence of SIM identities and operator info using [DataStore].
 * Also orchestrates legacy data migrations via [IdentityMigrationService].
 *
 * **Persistence Contract:**
 * - Identifiers are deduplicated by [SimIdentity.stableId].
 * - Slot indices and subscription IDs are persisted atomically under mutex synchronization.
 * - Unmigrated SIMs trigger [IdentityMigrationService.migrateLegacyData] before slot info is written.
 * - Operations enforce a 60-second timeout ([SAVE_TIMEOUT_MS]) to prevent thread starvation under load.
 *
 * **Thread Safety:** Fully safe for concurrent calls across any coroutine context.
 */
@Singleton
class SimIdentityPersistence
    @Inject
    constructor(
        @SimDataStore dataStore: DataStore<Preferences>,
        private val migrationService: IdentityMigrationService,
    ) : BaseDataStoreRepository(dataStore) {
        private val saveMutex = Mutex()
        private val migratedIdentities = ConcurrentHashMap.newKeySet<String>()
        private val migrationLocks = Array(MIGRATION_LOCK_COUNT) { Mutex() }

        /**
         * Saves SIM identities to DataStore and executes required legacy migrations.
         *
         * @param identities List of SIM identities to save.
         * @throws IOException If DataStore read/write times out or fails.
         * @throws CancellationException If caller coroutine scope is canceled.
         */
        suspend fun saveSimIdentitiesInfo(identities: List<SimIdentity>) {
            val validIdentities = filterValidIdentities(identities)
            if (validIdentities.isEmpty()) return

            try {
                withTimeout(SAVE_TIMEOUT_MS.milliseconds) {
                    val preEditPrefs = fetchCurrentPrefs()
                    val toMigrate = validIdentities.filter { isMigrationRequired(it, preEditPrefs) }
                    val failedIds = performMigrations(toMigrate)

                    saveMutex.withLock {
                        val anyUpdateRequired = validIdentities.any { isIdentityUpdateRequired(it, preEditPrefs) }
                        if (!anyUpdateRequired && toMigrate.isEmpty()) return@withLock

                        dataStore.edit { prefs ->
                            val toUpdate = validIdentities.filter { isIdentityUpdateRequired(it, prefs) }
                            val filteredUpdates = recordMigratedStatusAndFilterUpdates(toUpdate, prefs)
                            if (filteredUpdates.isEmpty()) return@edit

                            val toActuallyUpdate = filteredUpdates.filter { it.stableId !in failedIds }
                            writeIdentityPreferences(toActuallyUpdate, prefs)
                        }
                    }
                }
            } catch (e: TimeoutCancellationException) {
                AppLogger.e("SimIdentityPersistence: Save operation timed out (mutex, migration or IO)")
                throw IOException("Save operation timed out", e)
            }
        }

        private fun filterValidIdentities(identities: List<SimIdentity>): List<SimIdentity> =
            identities
                .asSequence()
                .distinctBy { it.stableId }
                .toList()

        private fun recordMigratedStatusAndFilterUpdates(
            identities: List<SimIdentity>,
            prefs: MutablePreferences,
        ): List<SimIdentity> =
            identities.filter { identity ->
                if (prefs[DataStoreKeys.slotIndexKey(identity.stableId)] != null) {
                    migratedIdentities.add(identity.stableId)
                }
                isIdentityUpdateRequired(identity, prefs)
            }

        private fun writeIdentityPreferences(
            identities: List<SimIdentity>,
            prefs: MutablePreferences,
        ) {
            identities.forEach { identity ->
                identity.slotIndex?.let { slot ->
                    prefs[DataStoreKeys.slotIndexKey(identity.stableId)] = slot
                }
                identity.subscriptionId?.let { subId ->
                    prefs[DataStoreKeys.subscriptionIdKey(identity.stableId)] = subId
                }
            }
        }

        private suspend fun fetchCurrentPrefs(): Preferences =
            dataStore.data.firstWithTimeout() ?: throw IOException("DataStore read timeout")

        private fun isIdentityUpdateRequired(
            identity: SimIdentity,
            prefs: Preferences,
        ): Boolean {
            val slotKey = DataStoreKeys.slotIndexKey(identity.stableId)
            val subKey = DataStoreKeys.subscriptionIdKey(identity.stableId)
            val currentSlot = prefs[slotKey]
            val currentSub = prefs[subKey]
            return (currentSlot != identity.slotIndex) || (currentSub != identity.subscriptionId)
        }

        private fun isMigrationRequired(
            identity: SimIdentity,
            prefs: Preferences,
        ): Boolean {
            val currentSlot = prefs[DataStoreKeys.slotIndexKey(identity.stableId)]
            return (currentSlot == null) && !migratedIdentities.contains(identity.stableId)
        }

        private suspend fun performMigrations(toMigrate: List<SimIdentity>): Set<String> {
            if (toMigrate.isEmpty()) return emptySet()
            val failed = mutableSetOf<String>()
            toMigrate.forEach { identity ->
                @Suppress("TooGenericExceptionCaught")
                try {
                    migrateSingle(identity)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Operation must complete without propagating exception for identity migration iteration.
                    AppLogger.e("Migration failed for ${identity.stableId} in SimIdentityPersistence", e)
                    failed.add(identity.stableId)
                }
            }
            return failed
        }

        private suspend fun migrateSingle(identity: SimIdentity) {
            // Concurrent saves for the same identity must wait for the in-flight migration.
            // Returning early when another caller is migrating allows the waiting caller to
            // persist slot metadata before legacy data has been moved.
            val lock = migrationLocks[(identity.stableId.hashCode() and Int.MAX_VALUE) % MIGRATION_LOCK_COUNT]
            lock.withLock {
                if (identity.stableId in migratedIdentities) return
                val outcome = migrationService.migrateLegacyData(identity)
                if (outcome.partialFailure) {
                    throw IOException("Migration failed for some keys of ${identity.stableId} (partialFailure=true)")
                }
                migratedIdentities.add(identity.stableId)
            }
        }

        /**
         * Retains migration status cache for the provided active identities.
         * Prunes stale entries for removed SIMs.
         */
        fun retainMigrated(currentIdentities: Set<String>) {
            migratedIdentities.retainAll(currentIdentities)
        }

        /**
         * Persists human-readable operator name and brand key for a given SIM identity.
         */
        suspend fun setSimOperator(
            identity: String,
            name: String,
            brandKey: String? = null,
        ) {
            dataStore.edit { prefs ->
                prefs[DataStoreKeys.simOperatorKey(identity)] = name
                if (brandKey != null) {
                    prefs[DataStoreKeys.simOperatorBrandKeyKey(identity)] = brandKey
                } else {
                    prefs.remove(DataStoreKeys.simOperatorBrandKeyKey(identity))
                }
            }
        }

        companion object {
            private const val SAVE_TIMEOUT_MS = 60_000L
            private const val MIGRATION_LOCK_COUNT = 16
        }
    }
