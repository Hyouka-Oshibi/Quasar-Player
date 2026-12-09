package com.hyouka.quasarplayer.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Swift-friendly facade over [QuasarSyncEngine] so SwiftUI can observe flows and invoke
 * suspend sync methods with simple main-thread callbacks without Obj-C generics friction.
 */
class IosSyncFacade(
    initialIdentity: SyncIdentity,
    bridge: SyncHostBridge
) {
    private val engine = QuasarSyncEngine(initialIdentity = initialIdentity, bridge = bridge)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun start(
        onIdentity: (SyncIdentity) -> Unit,
        onPeers: (List<SyncPeer>) -> Unit,
        onInvites: (List<SyncGroupInvite>) -> Unit,
        onLocalIp: (String) -> Unit,
        onRunning: (Boolean) -> Unit
    ) {
        engine.start()
        scope.launch { engine.identity.collect { onIdentity(it) } }
        scope.launch { engine.peers.collect { onPeers(it) } }
        scope.launch { engine.incomingInvites.collect { onInvites(it) } }
        scope.launch { engine.localIp.collect { onLocalIp(it) } }
        scope.launch { engine.isRunning.collect { onRunning(it) } }
    }

    fun stop() {
        engine.stop()
        scope.cancel()
    }

    fun scanNow() = engine.scanNow()
    fun updateDeviceName(name: String) = engine.updateDeviceName(name)
    fun createGroup(name: String) = engine.createGroup(name)
    fun renameGroup(name: String) = engine.renameGroup(name)
    fun leaveGroup() = engine.leaveGroup()
    fun declineInvite(invite: SyncGroupInvite) = engine.declineInvite(invite)
    fun notifyLocalSleepModeChanged(enabled: Boolean, endTimestampMs: Long) =
        engine.notifyLocalSleepModeChanged(enabled, endTimestampMs)

    fun invitePeer(peer: SyncPeer, onDone: (String?) -> Unit) {
        scope.launch {
            val res = engine.invitePeer(peer)
            onDone(res.exceptionOrNull()?.message)
        }
    }

    fun acceptInvite(invite: SyncGroupInvite, onDone: (String?) -> Unit) {
        scope.launch {
            val res = engine.acceptInvite(invite)
            onDone(res.exceptionOrNull()?.message)
        }
    }

    fun addManualPeer(rawAddress: String, onDone: (SyncPeer?, String?) -> Unit) {
        scope.launch {
            val res = engine.addManualPeer(rawAddress)
            onDone(res.getOrNull(), res.exceptionOrNull()?.message)
        }
    }

    fun sendCommand(peer: SyncPeer, action: SyncCommandAction, onDone: (String?) -> Unit) {
        scope.launch {
            val res = engine.sendCommand(peer, action)
            onDone(res.exceptionOrNull()?.message)
        }
    }

    fun fetchPeerLibrary(peer: SyncPeer, onDone: (SyncRemoteLibrary?, String?) -> Unit) {
        scope.launch {
            val res = engine.fetchPeerLibrary(peer)
            onDone(res.getOrNull(), res.exceptionOrNull()?.message)
        }
    }
}
