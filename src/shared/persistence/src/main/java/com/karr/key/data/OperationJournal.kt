package com.karr.key.data

import com.karr.key.core.UserRole

/** The write side of a host's operation store. */
interface OperationJournal {
    fun enqueue(role: UserRole, type: String, scope: String, payload: String): LocalOperation

    fun updateState(id: String, state: LocalOperationState, attempts: Int, lastError: String? = null)
}
