/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.plugin.handwriting_mlkit

/**
 * Pure request lifecycle tracker for one provider client session.
 *
 * The service records a request before launching recognition work, marks it
 * cancelled when the client calls `cancelWait`, and asks
 * [takeRecognitionDelivery] when the result/error is ready. A request whose
 * delivery is suppressed (cancelled or session closed) never invokes the
 * client callback. This also covers the race where `cancelWait` arrives before
 * the backend has enqueued the request.
 */
internal class HandwritingRequestTracker {
    private val lock = Any()
    private var closed = false
    private val activeRequests = mutableSetOf<Long>()
    private val suppressedRequests = mutableSetOf<Long>()

    /**
     * Records a new recognition request for this session.
     *
     * @param requestId request id scoped to the session
     */
    fun start(requestId: Long) {
        synchronized(lock) {
            if (!closed) {
                activeRequests.add(requestId)
            }
        }
    }

    /**
     * Marks [requestId] as cancelled and suppresses its late callback.
     *
     * Unknown or already delivered ids are ignored so the suppression set
     * cannot grow without bound.
     *
     * @param requestId request id to cancel
     */
    fun cancel(requestId: Long) {
        synchronized(lock) {
            if (!closed && requestId in activeRequests) {
                suppressedRequests.add(requestId)
            }
        }
    }

    /**
     * Marks [requestId] finished and decides whether its callback may be sent.
     *
     * @param requestId request id whose callback is ready
     * @return true only when the session is open and the request was neither
     *   cancelled nor already finished
     */
    fun takeRecognitionDelivery(requestId: Long): Boolean = synchronized(lock) {
        val wasActive = activeRequests.remove(requestId)
        val wasSuppressed = suppressedRequests.remove(requestId)
        !closed && wasActive && !wasSuppressed
    }

    /**
     * Returns whether model download callbacks may still be sent to the client.
     *
     * @return false once the session is closed
     */
    fun acceptModelCallback(): Boolean = synchronized(lock) { !closed }

    /** Suppresses every future callback for this session. */
    fun close() {
        synchronized(lock) {
            closed = true
            activeRequests.clear()
            suppressedRequests.clear()
        }
    }
}

/**
 * Registry isolating provider state per client session token.
 *
 * Blank tokens are rejected. Closing a session removes and disposes only that
 * session; closing all sessions is used when the service is unbound/destroyed.
 *
 * @param create factory invoked lazily for a new non-blank token
 * @param dispose disposer invoked once when a session is removed
 */
internal class HandwritingSessionRegistry<T : Any>(
    private val create: (String) -> T,
    private val dispose: (T) -> Unit,
) {
    private val lock = Any()
    private val sessions = mutableMapOf<String, T>()

    /**
     * Returns the session for [token], creating it lazily.
     *
     * @param token client session token
     * @return session, or null for a blank token
     */
    fun getOrCreate(token: String): T? {
        if (token.isBlank()) return null
        return synchronized(lock) {
            sessions[token] ?: create(token).also { sessions[token] = it }
        }
    }

    /**
     * Returns an existing session without creating one.
     *
     * @param token client session token
     * @return session or null
     */
    fun get(token: String): T? {
        if (token.isBlank()) return null
        return synchronized(lock) { sessions[token] }
    }

    /**
     * Removes and disposes only the session for [token].
     *
     * @param token client session token
     */
    fun closeSession(token: String) {
        if (token.isBlank()) return
        val session = synchronized(lock) { sessions.remove(token) } ?: return
        disposeSafely(session)
    }

    /** Removes and disposes every session. */
    fun closeAll() {
        val snapshot = synchronized(lock) {
            sessions.values.toList().also { sessions.clear() }
        }
        snapshot.forEach { session -> disposeSafely(session) }
    }

    /**
     * Disposes one session without letting one failure prevent cleanup of the
     * others.
     *
     * @param session session to dispose
     */
    private fun disposeSafely(session: T) {
        try {
            dispose(session)
        } catch (e: Exception) {
            // A failing close must not block cleanup of the remaining sessions.
        }
    }
}
