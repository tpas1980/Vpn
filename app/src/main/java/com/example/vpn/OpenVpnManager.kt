package com.example.vpn

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.TrafficStats
import android.os.IBinder
import android.os.Process
import com.tim.basevpn.IConnectionStateListener
import com.tim.basevpn.IVPNService
import com.tim.basevpn.state.ConnectionState
import com.tim.openvpn.OpenVPNConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

class OpenVpnManager(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var vpnService: IVPNService? = null
    private var isBound = false
    private var statsJob: Job? = null
    private var connectDeferred: CompletableDeferred<Result<Unit>>? = null

    private val _state = MutableStateFlow(ConnectionState.IDLE)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private val _rxBps = MutableStateFlow(0L)
    val rxBps: StateFlow<Long> = _rxBps.asStateFlow()

    private val _txBps = MutableStateFlow(0L)
    val txBps: StateFlow<Long> = _txBps.asStateFlow()

    private val _totalRx = MutableStateFlow(0L)
    val totalRx: StateFlow<Long> = _totalRx.asStateFlow()

    private val _totalTx = MutableStateFlow(0L)
    val totalTx: StateFlow<Long> = _totalTx.asStateFlow()

    private val stateListener = object : IConnectionStateListener.a() {
        override fun stateChanged(newState: ConnectionState?) {
            val mapped = newState ?: ConnectionState.IDLE
            _state.value = mapped
            when (mapped) {
                ConnectionState.CONNECTED -> {
                    connectDeferred?.complete(Result.success(Unit))
                    startStatsMonitor()
                }
                ConnectionState.DISCONNECTED -> {
                    statsJob?.cancel()
                    _rxBps.value = 0L
                    _txBps.value = 0L
                    connectDeferred?.complete(Result.failure(IllegalStateException("OpenVPN disconnected")))
                }
                else -> Unit
            }
        }
    }

    private var activeConnection: ServiceConnection? = null

    suspend fun startOpenVpn(config: OpenVPNConfig, timeoutMs: Long = 18000L): Result<Unit> {
        stopOpenVpn()
        val deferred = CompletableDeferred<Result<Unit>>()
        connectDeferred = deferred

        val boundSignal = CompletableDeferred<IVPNService>()
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (service == null) {
                    boundSignal.completeExceptionally(IllegalStateException("OpenVPN binder is null"))
                    return
                }
                val iface = runCatching {
                    (service.queryLocalInterface("com.tim.basevpn.IVPNService") as? IVPNService)
                        ?: Class.forName("com.tim.basevpn.IVPNService\$a\$a")
                            .getConstructor(IBinder::class.java)
                            .newInstance(service) as IVPNService
                }.getOrElse { err ->
                    boundSignal.completeExceptionally(err)
                    return
                }
                vpnService = iface
                isBound = true
                runCatching { iface.registerCallback(stateListener) }
                boundSignal.complete(iface)
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                isBound = false
                vpnService = null
                _state.value = ConnectionState.DISCONNECTED
            }
        }
        activeConnection = conn

        return try {
            val intent = Intent().apply {
                setClassName(context, "com.tim.openvpn.service.OpenVPNService")
                putExtra("CONFIG_EXTRA", config)
            }
            val bindOk = context.bindService(intent, conn, Context.BIND_AUTO_CREATE)
            if (!bindOk) {
                return Result.failure(IllegalStateException("Unable to bind OpenVPNService"))
            }
            val svc = withTimeout(5000L) { boundSignal.await() }
            svc.startVPN()
            withTimeout(timeoutMs) { deferred.await() }
        } catch (e: Exception) {
            stopOpenVpn()
            Result.failure(e)
        }
    }

    fun stopOpenVpn() {
        statsJob?.cancel()
        statsJob = null
        connectDeferred = null
        runCatching {
            vpnService?.unregisterCallback(stateListener)
            vpnService?.stopVPN()
        }
        if (isBound) {
            activeConnection?.let { conn ->
                runCatching { context.unbindService(conn) }
            }
        }
        isBound = false
        vpnService = null
        activeConnection = null
        _state.value = ConnectionState.DISCONNECTED
        _rxBps.value = 0L
        _txBps.value = 0L
    }

    private fun startStatsMonitor() {
        statsJob?.cancel()
        statsJob = scope.launch {
            val uid = Process.myUid()
            var prevRx = TrafficStats.getUidRxBytes(uid).coerceAtLeast(0L)
            var prevTx = TrafficStats.getUidTxBytes(uid).coerceAtLeast(0L)
            val baseRx = prevRx
            val baseTx = prevTx

            while (isActive && _state.value == ConnectionState.CONNECTED) {
                delay(1000L)
                val curRx = TrafficStats.getUidRxBytes(uid).coerceAtLeast(0L)
                val curTx = TrafficStats.getUidTxBytes(uid).coerceAtLeast(0L)
                _rxBps.value = (curRx - prevRx).coerceAtLeast(0L)
                _txBps.value = (curTx - prevTx).coerceAtLeast(0L)
                _totalRx.value = (curRx - baseRx).coerceAtLeast(0L)
                _totalTx.value = (curTx - baseTx).coerceAtLeast(0L)
                prevRx = curRx
                prevTx = curTx
            }
        }
    }
}
