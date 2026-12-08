package dev.zxilly.freeclipfinder.model

import java.io.IOException

sealed interface UiState<out T> {
    data object Idle : UiState<Nothing>
    data object Loading : UiState<Nothing>
    data class Data<T>(val value: T) : UiState<T>
    data class Error(val error: ProtocolException) : UiState<Nothing>
}

fun asProtocol(error: Exception): ProtocolException = when (error) {
    is ProtocolException -> error
    is SecurityException -> ProtocolException("PERMISSION_REQUIRED", Problem.ACCESS)
    is IOException -> ProtocolException("IO", Problem.NETWORK)
    else -> ProtocolException(error.javaClass.simpleName.ifBlank { "LOCAL_ERROR" }, Problem.PROTOCOL, error.message)
}
