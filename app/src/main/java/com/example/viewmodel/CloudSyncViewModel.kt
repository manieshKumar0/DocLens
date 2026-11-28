package com.example.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.cloud.CloudDocument
import com.example.cloud.CloudSyncRepository
import com.example.data.repository.DocumentRepository
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface CloudUiState {
    data object Loading : CloudUiState
    data class Success(val documents: List<CloudDocument>) : CloudUiState
    data class Error(val message: String) : CloudUiState
}

/**
 * Instantiated ONLY when a Google user is signed in (`key(uid)`).
 * Ensures zero Firestore queries/listeners run in offline/unauthenticated mode.
 */
class CloudSyncViewModel(
    private val cloudRepository: CloudSyncRepository,
    private val localRepository: DocumentRepository,
    private val currentUserId: String
) : ViewModel() {

    val cloudState: StateFlow<CloudUiState> = cloudRepository.observeCloudDocuments(currentUserId)
        .map<List<CloudDocument>, CloudUiState> { CloudUiState.Success(it) }
        .catch { error ->
            val firestoreError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            val rootError = firestoreError ?: error
            Log.w(TAG, "Error observing cloud documents", rootError)
            emit(CloudUiState.Error(rootError.localizedMessage ?: "Failed to sync cloud documents."))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000L),
            initialValue = CloudUiState.Loading
        )

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val _syncMessage = MutableStateFlow<String?>(null)
    val syncMessage: StateFlow<String?> = _syncMessage.asStateFlow()

    fun syncAllLocalToCloud() {
        viewModelScope.launch {
            _isSyncing.value = true
            _syncMessage.value = null
            try {
                val localDocs = localRepository.getAllDocuments()
                var synced = 0
                var failed = 0
                for (doc in localDocs) {
                    val result = cloudRepository.upsertDocument(doc)
                    if (result.isSuccess) {
                        localRepository.markSynced(doc.id)
                        synced++
                    } else {
                        failed++
                    }
                }
                _syncMessage.value = when {
                    localDocs.isEmpty() -> "No local documents to sync yet."
                    failed == 0 -> "Synced $synced document(s) to your cloud vault."
                    else -> "Synced $synced, failed $failed. Check connection."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _syncMessage.value = e.localizedMessage ?: "Cloud sync failed."
            } finally {
                _isSyncing.value = false
            }
        }
    }

    fun pullCloudDocumentToDevice(cloudDoc: CloudDocument) {
        viewModelScope.launch {
            _isSyncing.value = true
            try {
                localRepository.importCloudRecordToLocal(cloudDoc)
                _syncMessage.value = "Restored \"${cloudDoc.title}\" to offline library."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _syncMessage.value = e.localizedMessage ?: "Failed to pull cloud document."
            } finally {
                _isSyncing.value = false
            }
        }
    }

    fun deleteFromCloud(docId: String) {
        viewModelScope.launch {
            val res = cloudRepository.deleteCloudDocument(docId)
            _syncMessage.value = if (res.isSuccess) {
                "Removed document from cloud vault."
            } else {
                res.exceptionOrNull()?.localizedMessage ?: "Failed to delete cloud document."
            }
        }
    }

    fun clearMessage() {
        _syncMessage.value = null
    }

    private companion object {
        const val TAG = "CloudSyncVM"
    }
}
