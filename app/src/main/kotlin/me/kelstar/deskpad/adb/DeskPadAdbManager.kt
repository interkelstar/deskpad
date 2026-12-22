package me.kelstar.deskpad.adb

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.Log
import me.kelstar.deskpad.BuildConfig
import me.kelstar.deskpad.R
import me.kelstar.deskpad.pointer.WirelessAdbDaemonLauncher
import me.kelstar.deskpad.uhid.UhidProtocol
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbAuthenticationFailedException
import io.github.muntashirakon.adb.AdbPairingRequiredException
import io.github.muntashirakon.adb.AdbStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLException

/**
 * Self-contained Android 11+ Wireless Debugging ADB manager embedded in DeskPad.
 * Persists a local RSA-2048 key + X.509 certificate in app-private storage so the user
 * only needs to pair once per phone, with zero PC and zero third-party apps (no Shizuku).
 */
class DeskPadAdbManager private constructor(
    private val appContext: Context,
) : WirelessAdbDaemonLauncher {

    private class InternalConnectionManager(
        private val privKey: PrivateKey,
        private val cert: Certificate,
    ) : AbsAdbConnectionManager() {
        init {
            setApi(Build.VERSION.SDK_INT)
            setTimeout(6, TimeUnit.SECONDS)
            setThrowOnUnauthorised(true)
        }

        override fun getPrivateKey(): PrivateKey = privKey
        override fun getCertificate(): Certificate = cert
        override fun getDeviceName(): String = "DeskPad"
    }

    private sealed interface TlsConnectOutcome {
        data object Connected : TlsConnectOutcome
        data class AuthRevoked(val cause: Throwable) : TlsConnectOutcome
        data class PossibleAuthRevoked(val cause: Throwable) : TlsConnectOutcome
        data class NotReachable(val reason: String) : TlsConnectOutcome
    }

    private val connection: InternalConnectionManager
    private val adbMutex = Mutex()

    override val isSupported: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    init {
        val (key, cert) = loadOrGenerateCredentials(appContext)
        connection = InternalConnectionManager(key, cert)
    }

    val hasPairedOnce: Boolean
        get() = hasPairedOnce(appContext)

    override suspend fun pair(host: String, port: Int, pairingCode: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            adbMutex.withLock {
                try {
                    val cleanHost = host.trim().ifEmpty { "127.0.0.1" }
                    val cleanCode = pairingCode.filter { it.isDigit() }
                    if (port !in 1..65535) {
                        return@withLock Result.failure(
                            IllegalArgumentException(appContext.getString(R.string.err_invalid_port, port))
                        )
                    }
                    if (cleanCode.length != 6) {
                        return@withLock Result.failure(
                            IllegalArgumentException(appContext.getString(R.string.err_invalid_code))
                        )
                    }

                    // Pre-check TCP reachability with a bounded timeout so wrong/firewalled ports
                    // never hang for ~127s inside libadb's unbounded Socket(host, port) constructor.
                    Socket().use { probe ->
                        probe.connect(InetSocketAddress(cleanHost, port), PAIR_TCP_PROBE_TIMEOUT_MS)
                    }

                    val ok = runInterruptible(Dispatchers.IO) {
                        connection.pair(cleanHost, port, cleanCode)
                    }
                    if (ok) {
                        Log.i(TAG, "Paired with Wireless Debugging at $cleanHost:$port")
                        runCatching { File(appContext.filesDir, PAIRED_MARKER_FILE).writeText("1") }
                        Result.success(Unit)
                    } else {
                        Result.failure(IllegalStateException(appContext.getString(R.string.err_pair_rejected)))
                    }
                } catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    Log.e(TAG, "Wireless ADB pair interrupted while active: ${e.cause?.message ?: e.message}", e)
                    val detail = e.cause?.message ?: e.message ?: e.javaClass.simpleName
                    Result.failure(IllegalStateException(appContext.getString(R.string.err_pair_exception, detail), e))
                } catch (e: Throwable) {
                    Log.e(TAG, "Wireless ADB pair failed: ${e.message}", e)
                    val detail = e.message ?: e.javaClass.simpleName
                    Result.failure(IllegalStateException(appContext.getString(R.string.err_pair_exception, detail), e))
                }
            }
        }

    class AdbNotReachableException(message: String) : IllegalStateException(message)
    class AdbAuthRevokedException(message: String) : IllegalStateException(message)

    data class DaemonLaunchResult(
        val usbDebuggingEnabled: Boolean?,
    )

    override suspend fun startDaemon(): Result<Unit> = startDaemonWithInfo(
        connectTimeoutMs = 6_000L,
    ).map { Unit }

    suspend fun startDaemonWithInfo(
        connectTimeoutMs: Long = 6_000L,
        knownLocalEndpoint: Pair<String, Int>? = null,
    ): Result<DaemonLaunchResult> = withContext(Dispatchers.IO) {
        adbMutex.withLock {
            try {
                var outcome = attemptTlsConnect(connectTimeoutMs, knownLocalEndpoint)
                if (outcome is TlsConnectOutcome.PossibleAuthRevoked) {
                    // Distinguish genuine cert rejection from a transient Wireless Debugging toggle-off
                    // by retrying once briefly after 250ms with fresh local discovery.
                    delay(250L)
                    outcome = attemptTlsConnect(minOf(connectTimeoutMs, 2_500L), knownLocalEndpoint = null)
                }

                when (outcome) {
                    is TlsConnectOutcome.AuthRevoked,
                    is TlsConnectOutcome.PossibleAuthRevoked -> {
                        runCatching { File(appContext.filesDir, PAIRED_MARKER_FILE).delete() }
                        return@withLock Result.failure(
                            AdbAuthRevokedException(appContext.getString(R.string.err_adb_auth_revoked))
                        )
                    }
                    is TlsConnectOutcome.NotReachable -> {
                        return@withLock Result.failure(
                            AdbNotReachableException(appContext.getString(R.string.err_adb_connect_failed))
                        )
                    }
                    TlsConnectOutcome.Connected -> Unit
                }

                runCatching { File(appContext.filesDir, PAIRED_MARKER_FILE).writeText("1") }

                val launchCmd = buildLaunchShellCommand()
                Log.i(TAG, "Launching UhidDaemonMain via local Wireless ADB...")
                val adbConn = connection.adbConnection
                val shellDone = AtomicBoolean(false)
                val shellTimedOut = AtomicBoolean(false)
                val launchOutput = StringBuilder()

                // libadb's AdbConnection.open() and AdbStream.read() call Object.wait() with no timeout.
                // Guard with a bounded Dispatchers.IO watchdog whose finally block closes adbConn directly
                // (without acquiring AbsAdbConnectionManager.mLock) on BOTH timeout and parent cancellation.
                coroutineScope {
                    val watchdog = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                        try {
                            delay(SHELL_LAUNCH_TIMEOUT_MS)
                            if (!shellDone.get()) {
                                shellTimedOut.set(true)
                                Log.w(TAG, "ADB shell launch timed out after ${SHELL_LAUNCH_TIMEOUT_MS}ms; closing connection")
                            }
                        } finally {
                            if (!shellDone.get()) {
                                runCatching { adbConn?.close() }
                            }
                        }
                    }
                    var stream: AdbStream? = null
                    try {
                        stream = connection.openStream("shell:$launchCmd")
                        // In libadb-android, AdbStream throws IOException("Stream closed.") on normal EOF
                        // once the remote shell command finishes — treat EOF/Stream closed as normal completion.
                        val buf = ByteArray(1024)
                        val input = stream.openInputStream()
                        while (true) {
                            val n = try {
                                input.read(buf)
                            } catch (_: IOException) {
                                -1
                            }
                            if (n <= 0) break
                            launchOutput.append(String(buf, 0, n, Charsets.UTF_8))
                        }
                        Log.i(TAG, "ADB shell launch output: ${launchOutput.toString().trim()}")
                    } finally {
                        shellDone.set(true)
                        watchdog.cancel()
                        runCatching { stream?.close() }
                        runCatching { connection.disconnect() }
                    }
                }
                currentCoroutineContext().ensureActive()

                if (shellTimedOut.get()) {
                    return@withLock Result.failure(
                        IllegalStateException(appContext.getString(R.string.err_daemon_port_timeout))
                    )
                }

                val usbEnabledFromShell = parseLaunchUsbDebugging(launchOutput.toString())

                // Wait up to 4 seconds for UhidDaemonMain to open /dev/uhid and bind 127.0.0.1:41937
                repeat(16) {
                    delay(250L)
                    if (isDaemonListening()) {
                        Log.i(
                            TAG,
                            "Confirmed UhidDaemonMain is listening on ${UhidProtocol.DAEMON_TCP_HOST}:${UhidProtocol.DAEMON_TCP_PORT} (usbAdb=$usbEnabledFromShell)",
                        )
                        return@withLock Result.success(DaemonLaunchResult(usbDebuggingEnabled = usbEnabledFromShell))
                    }
                }

                Result.failure(
                    IllegalStateException(appContext.getString(R.string.err_daemon_port_timeout))
                )
            } catch (e: CancellationException) {
                runCatching { connection.disconnect() }
                throw e
            } catch (e: Throwable) {
                Log.e(TAG, "startDaemon via Wireless ADB failed: ${e.message}", e)
                runCatching { connection.disconnect() }
                val detail = e.message ?: e.javaClass.simpleName
                Result.failure(IllegalStateException(appContext.getString(R.string.err_daemon_launch_exception, detail), e))
            }
        }
    }

    private suspend fun attemptTlsConnect(
        connectTimeoutMs: Long,
        knownLocalEndpoint: Pair<String, Int>? = null,
    ): TlsConnectOutcome {
        // Ensure no stale half-open connection remains before opening a fresh TLS session
        runCatching { connection.disconnect() }
        return try {
            // Resolve local _adb-tls-connect._tcp using DeskPad's own LAN-safe, IPv6-safe,
            // FIFO-queued NsdManager resolver (avoiding libadb's AdbMdns IPv6/multi-device/leak bugs
            // and its InterruptedException-on-timeout clash with runInterruptible).
            var target = knownLocalEndpoint?.let { (host, port) ->
                probeReachableConnectHost(host, port)?.let { it to port }
            }
            if (target == null) {
                val discovered = WirelessPairingCoordinator.discoverLocalAdbConnectEndpoint(
                    appContext,
                    connectTimeoutMs,
                ) ?: return TlsConnectOutcome.NotReachable("Local Wireless Debugging mDNS not found")
                val reachableHost = probeReachableConnectHost(discovered.first, discovered.second)
                    ?: return TlsConnectOutcome.NotReachable("Local ADB port ${discovered.second} unreachable")
                target = reachableHost to discovered.second
            }

            val (connectHost, connectPort) = target
            Log.i(TAG, "Connecting to local Wireless Debugging at $connectHost:$connectPort...")
            // AbsAdbConnectionManager.connect(host, port) builds the exact same AdbConnection as
            // connectTls() and negotiates TLS 1.3 via STLS with our bounded 6s setTimeout().
            val connected = runInterruptible(Dispatchers.IO) {
                connection.connect(connectHost, connectPort)
            }
            if (connected) {
                TlsConnectOutcome.Connected
            } else {
                // Close timed-out socket/connection thread immediately so libadb doesn't leak it
                runCatching { connection.disconnect() }
                TlsConnectOutcome.NotReachable("TLS connect returned false (timeout)")
            }
        } catch (e: CancellationException) {
            runCatching { connection.disconnect() }
            // Only propagate CancellationException if our coroutine was genuinely cancelled;
            // never let an internal InterruptedException masquerade as coroutine cancellation.
            currentCoroutineContext().ensureActive()
            TlsConnectOutcome.NotReachable(e.cause?.message ?: "ADB connect interrupted")
        } catch (e: AdbPairingRequiredException) {
            Log.w(TAG, "Wireless ADB pairing required / revoked: ${e.message}", e)
            runCatching { connection.disconnect() }
            TlsConnectOutcome.AuthRevoked(e)
        } catch (e: AdbAuthenticationFailedException) {
            Log.w(TAG, "Wireless ADB authentication failed: ${e.message}", e)
            runCatching { connection.disconnect() }
            TlsConnectOutcome.AuthRevoked(e)
        } catch (e: SSLException) {
            Log.w(TAG, "Wireless ADB TLS rejected (unpaired or revoked): ${e.message}", e)
            runCatching { connection.disconnect() }
            TlsConnectOutcome.AuthRevoked(e)
        } catch (e: Throwable) {
            runCatching { connection.disconnect() }
            when {
                e.cause is SSLException ||
                    e.cause is AdbPairingRequiredException ||
                    e.cause is AdbAuthenticationFailedException -> {
                    Log.w(TAG, "Wireless ADB auth rejected (cause): ${e.message}", e)
                    TlsConnectOutcome.AuthRevoked(e)
                }
                isLibAdbHandshakeFailure(e) -> {
                    Log.w(TAG, "Wireless ADB connection aborted during handshake (possible revoked cert): ${e.message}", e)
                    TlsConnectOutcome.PossibleAuthRevoked(e)
                }
                else -> {
                    Log.w(TAG, "ADB TLS connect failed: ${e.message}", e)
                    TlsConnectOutcome.NotReachable(e.message ?: e.javaClass.simpleName)
                }
            }
        }
    }

    private fun probeReachableConnectHost(preferredHost: String, port: Int): String? {
        if (port !in 1024..65535) return null
        val candidates = buildList {
            add("127.0.0.1")
            val cleanPreferred = preferredHost.trim()
            if (cleanPreferred.isNotEmpty() && cleanPreferred != "127.0.0.1") {
                add(cleanPreferred)
            }
        }
        for (host in candidates) {
            val ok = try {
                Socket().use { s ->
                    s.connect(InetSocketAddress(host, port), CONNECT_TCP_PROBE_TIMEOUT_MS)
                }
                true
            } catch (_: Throwable) {
                false
            }
            if (ok) return host
        }
        return null
    }

    private fun isDaemonListening(): Boolean {
        return try {
            Socket().use { s ->
                s.connect(
                    InetSocketAddress(UhidProtocol.DAEMON_TCP_HOST, UhidProtocol.DAEMON_TCP_PORT),
                    300,
                )
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun buildLaunchShellCommand(): String {
        val pkg = BuildConfig.APPLICATION_ID
        val fallbackApk = appContext.applicationInfo.sourceDir.replace("'", "'\\''")
        // Portable across Pixel, Samsung One UI, Xiaomi HyperOS/MIUI, OnePlus, Motorola,
        // including secondary users / Work Profile / Private Space:
        // Kill ONLY previously running app_process UhidDaemonMain (never the current sh subshell!),
        // wait until the old daemon's SIGTERM shutdownHook finishes restoring settings and exits
        // (up to 2.5s, then SIGKILL fallback), guard log file writability, then start detached.
        return "PIDS=\$( (ps -Aw -o PID,ARGS 2>/dev/null || ps -A -o PID,ARGS 2>/dev/null || ps -ef) | awk '/app_process/ && /UhidDaemonMain/ && !/awk/ {print \$1}'); " +
            "if [ -n \"\$PIDS\" ]; then " +
            "for p in \$PIDS; do kill \$p 2>/dev/null || true; done; " +
            "i=0; while [ \$i -lt 25 ]; do " +
            "ALIVE=0; for p in \$PIDS; do kill -0 \$p 2>/dev/null && ALIVE=1; done; " +
            "[ \"\$ALIVE\" = \"0\" ] && break; sleep 0.1; i=\$((i+1)); done; " +
            "for p in \$PIDS; do kill -9 \$p 2>/dev/null || true; done; " +
            "fi; " +
            "APK=\$( (pm path --user current $pkg 2>/dev/null || pm path $pkg 2>/dev/null) | head -n 1 | cut -d: -f2); " +
            "[ -z \"\$APK\" ] && APK='$fallbackApk'; " +
            "LOG=/data/local/tmp/deskpad_daemon.log; ( : >>\"\$LOG\" ) 2>/dev/null || LOG=/dev/null; " +
            "if command -v setsid >/dev/null 2>&1; then " +
            "(setsid sh -c \"CLASSPATH=\$APK exec app_process / me.kelstar.deskpad.daemon.UhidDaemonMain </dev/null >\$LOG 2>&1\" </dev/null >/dev/null 2>&1 &); " +
            "else " +
            "(nohup sh -c \"CLASSPATH=\$APK exec app_process / me.kelstar.deskpad.daemon.UhidDaemonMain </dev/null >\$LOG 2>&1\" </dev/null >/dev/null 2>&1 &); " +
            "fi; " +
            "sleep 0.4; echo \"USB_ADB=\$(cmd settings get global adb_enabled 2>/dev/null || settings get global adb_enabled 2>/dev/null)\"; echo STARTED"
    }

    private fun loadOrGenerateCredentials(context: Context): Pair<PrivateKey, Certificate> {
        val keyFile = File(context.filesDir, "deskpad_adb_key.pk8")
        val certFile = File(context.filesDir, "deskpad_adb_cert.der")

        if (keyFile.exists() && certFile.exists()) {
            try {
                val keySpec = PKCS8EncodedKeySpec(keyFile.readBytes())
                val priv = KeyFactory.getInstance("RSA").generatePrivate(keySpec)
                val cert = certFile.inputStream().use { input ->
                    CertificateFactory.getInstance("X.509").generateCertificate(input)
                }
                return priv to cert
            } catch (e: Throwable) {
                Log.w(TAG, "Regenerating ADB credentials after load error: ${e.message}")
            }
        }

        val kpg = KeyPairGenerator.getInstance("RSA").apply {
            initialize(2048, SecureRandom())
        }
        val kp = kpg.generateKeyPair()
        val subject = X500Name("CN=DeskPad")
        val notBefore = Date(System.currentTimeMillis() - 86_400_000L)
        val notAfter = Date(System.currentTimeMillis() + 10L * 365L * 86_400_000L)
        val serial = BigInteger(64, SecureRandom()).abs()
        val certBuilder = JcaX509v3CertificateBuilder(
            subject,
            serial,
            notBefore,
            notAfter,
            subject,
            kp.public,
        )
        val signer = JcaContentSignerBuilder("SHA512withRSA").build(kp.private)
        val x509 = JcaX509CertificateConverter().getCertificate(certBuilder.build(signer))

        keyFile.writeBytes(kp.private.encoded)
        certFile.writeBytes(x509.encoded)
        return kp.private to x509
    }

    companion object {
        private const val TAG = "DeskPadAdb"
        private const val PAIRED_MARKER_FILE = "deskpad_adb_paired"
        private const val PAIR_TCP_PROBE_TIMEOUT_MS = 3_000
        private const val CONNECT_TCP_PROBE_TIMEOUT_MS = 1_500
        private const val SHELL_LAUNCH_TIMEOUT_MS = 8_000L

        @Volatile
        private var instance: DeskPadAdbManager? = null

        fun getInstance(context: Context): DeskPadAdbManager {
            return instance ?: synchronized(this) {
                instance ?: DeskPadAdbManager(context.applicationContext).also { instance = it }
            }
        }

        /**
         * Fast marker check without instantiating DeskPadAdbManager or generating RSA keys on the UI thread.
         */
        fun hasPairedOnce(context: Context): Boolean {
            return runCatching {
                File(context.applicationContext.filesDir, PAIRED_MARKER_FILE).exists()
            }.getOrDefault(false)
        }

        /**
         * In libadb-android 3.1.1, AdbConnection.waitForConnection() swallows non-SSLProtocolException
         * TLS handshake rejections (e.g., SSLHandshakeException / EOFException when adbd rejects an
         * untrusted client certificate) into a bare IOException("Connection failed") with cause == null.
         */
        internal fun isLibAdbHandshakeFailure(e: Throwable): Boolean {
            return e is IOException && e.cause == null && e.message == "Connection failed"
        }

        fun isUsbDebuggingEnabled(context: Context): Boolean? {
            return runCatching {
                val raw = Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0)
                when {
                    raw == 1 -> true
                    // Android 16/17+ redacts ADB_ENABLED to 0 for normal app UIDs; return null so UI
                    // never displays a false "Off" warning before our shell daemon reports the true value.
                    Build.VERSION.SDK_INT >= 36 -> null
                    else -> false
                }
            }.getOrNull()
        }

        internal fun parseLaunchUsbDebugging(shellOutput: String): Boolean? {
            val line = shellOutput
                .lineSequence()
                .map { it.trim() }
                .firstOrNull { it.startsWith("USB_ADB=") }
                ?: return null
            return when (line.removePrefix("USB_ADB=").trim()) {
                "1" -> true
                "0", "null" -> false
                else -> null
            }
        }
    }
}
