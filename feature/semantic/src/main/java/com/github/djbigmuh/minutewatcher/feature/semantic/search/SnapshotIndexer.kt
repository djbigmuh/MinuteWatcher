package com.github.djbigmuh.minutewatcher.feature.semantic.search

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.github.djbigmuh.minutewatcher.core.common.di.AppDataStore
import com.github.djbigmuh.minutewatcher.core.common.util.AppLogger
import com.github.djbigmuh.minutewatcher.core.common.util.firstWithTimeout
import com.github.djbigmuh.minutewatcher.core.model.Constants
import com.github.djbigmuh.minutewatcher.core.model.Constants.SimConstants
import com.github.djbigmuh.minutewatcher.core.model.GlobalSnapshot
import com.github.djbigmuh.minutewatcher.core.model.PackageType
import com.github.djbigmuh.minutewatcher.core.model.TrackingStatus
import com.github.djbigmuh.minutewatcher.core.model.util.SemanticMapper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.milliseconds

/**
 * Handles snapshot indexing and stale package type cleanup.
 *
 * Safe to call from any coroutine context.
 */
@Singleton
class SnapshotIndexer
    @Inject
    constructor(
        private val appSearchWrapper: AppSearchWrapper,
        private val errorHandler: AppSearchErrorHandler,
        @AppDataStore
        private val dataStore: DataStore<Preferences>,
    ) {
        /**
         * Updates the AppSearch index based on the given snapshot.
         *
         * **Contract:** A snapshot with [Constants.Data.EMPTY_TIMESTAMP] is ignored to prevent
         * accidental index wipes during initialization.
         *
         * @return `true` if documents were indexed but removal of stale documents failed
         * (partial success; the caller must not treat the indexed content as fully committed
         * and must retry on the next attempt); `false` if the update completed fully or was
         * skipped because the snapshot is not loaded yet.
         */
        suspend fun performIndexUpdate(
            session: AppSearchSessionWrapper,
            snapshot: GlobalSnapshot,
            updateStatus: (TrackingStatus) -> Unit = {},
        ): Boolean {
            if (snapshot.timestamp == Constants.Data.EMPTY_TIMESTAMP) {
                AppLogger.d("SnapshotIndexer: snapshot not loaded yet, skipping index update (no wipe)")
                return false
            }

            val documents = UsageDocument.fromGlobalSnapshot(snapshot)
            val currentIds = documents.asSequence().map { it.id }.toSet()

            val staleIds = mutableSetOf<String>()
            SimConstants.SUPPORTED_SLOT_INDICES.forEach { slot ->
                val possibleIds =
                    listOf(
                        SemanticMapper.getDocumentId(slot, PackageType.MINUTES),
                        SemanticMapper.getDocumentId(slot, PackageType.DATA),
                    )
                staleIds.addAll(possibleIds.filter { it !in currentIds })
            }

            var putException: Exception? = null
            if (documents.isNotEmpty()) {
                @Suppress("TooGenericExceptionCaught")
                try {
                    session.putDocuments(appSearchWrapper.createPutRequest(documents))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Operation must complete without propagating exception for document indexing reliability.
                    AppLogger.e("SnapshotIndexer: failure during putDocuments", e)
                    putException = e
                }
            }

            errorHandler.throwIfErrors(putException, null)

            var removeFailed = false
            if (staleIds.isNotEmpty()) {
                @Suppress("TooGenericExceptionCaught")
                try {
                    session.removeByDocumentId(appSearchWrapper.createRemoveRequest(staleIds))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Operation must complete without propagating exception for document indexing reliability.
                    AppLogger.e("SnapshotIndexer: failure during removeByDocumentId", e)
                    removeFailed = true
                    updateStatus(
                        TrackingStatus.Error(
                            TrackingStatus.ErrorType.DATABASE_ERROR,
                            e.message ?: "Stale document removal failed",
                        ),
                    )
                }
            }
            return removeFailed
        }

        suspend fun cleanupStalePackageTypes(
            sessionManager: AppSearchSessionManager,
            updateStatus: (TrackingStatus) -> Unit,
        ) {
            val currentTypes =
                PackageType.entries
                    .asSequence()
                    .map { it.name }
                    .toSet()

            val prefs =
                dataStore.data.firstWithTimeout(Constants.Flow.SHORT_TIMEOUT_MS) ?: run {
                    AppLogger.w("SnapshotIndexer: DataStore read timeout during cleanupStalePackageTypes")
                    return
                }
            val savedTypes = prefs[KEY_PACKAGE_TYPES] ?: emptySet()

            val staleTypes = savedTypes - currentTypes
            var cleanupSucceeded = true
            if (staleTypes.isNotEmpty()) {
                AppLogger.d("SnapshotIndexer: cleaning up stale package types: $staleTypes")
                if (sessionManager.ensureSession(updateStatus)) {
                    val staleIds = getStaleIds(currentTypes, savedTypes)
                    if (staleIds.isNotEmpty()) {
                        val session = sessionManager.session
                        if (session == null) {
                            cleanupSucceeded = false
                            AppLogger.w("SnapshotIndexer: session unavailable after ensureSession during stale cleanup")
                        } else {
                            @Suppress("TooGenericExceptionCaught")
                            try {
                                session.removeByDocumentId(appSearchWrapper.createRemoveRequest(staleIds))
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                // Keep stale types recorded so the next initialization retries cleanup.
                                cleanupSucceeded = false
                                AppLogger.w("SnapshotIndexer: failed to remove stale documents", e)
                            }
                        }
                    }
                } else {
                    // Do not mark stale types as handled when AppSearch could not be initialized.
                    cleanupSucceeded = false
                }
            }

            if (cleanupSucceeded) {
                updateSavedTypes(currentTypes, savedTypes)
            }
        }

        private suspend fun updateSavedTypes(
            currentTypes: Set<String>,
            savedTypes: Set<String>,
        ) {
            if (savedTypes != currentTypes) {
                @Suppress("TooGenericExceptionCaught")
                try {
                    val updated =
                        withTimeoutOrNull(Constants.Flow.SHORT_TIMEOUT_MS.milliseconds) {
                            dataStore.edit { prefs ->
                                prefs[KEY_PACKAGE_TYPES] = currentTypes
                            }
                        }
                    if (updated == null) {
                        AppLogger.w("SnapshotIndexer: DataStore write timeout during updateSavedTypes")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Operation must complete without propagating exception for DataStore write stability.
                    AppLogger.w("SnapshotIndexer: DataStore write failed during updateSavedTypes", e)
                }
            }
        }

        private fun getStaleIds(
            currentTypes: Set<String>,
            savedTypes: Set<String>,
        ): Set<String> {
            val staleTypes = savedTypes - currentTypes
            if (staleTypes.isEmpty()) return emptySet()

            val staleIds = mutableSetOf<String>()
            SimConstants.SUPPORTED_SLOT_INDICES.forEach { slot ->
                staleTypes.forEach { typeName ->
                    staleIds.add(SemanticMapper.getDocumentId(slot, typeName))
                }
            }
            return staleIds
        }

        companion object {
            private val KEY_PACKAGE_TYPES = stringSetPreferencesKey("appsearch_package_types")
        }
    }
