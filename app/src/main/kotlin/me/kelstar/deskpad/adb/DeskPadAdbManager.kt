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
import io.github.muntashirakon.adb.AdbPairingRequiredException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
        }

        override fun getPrivateKey(): PrivateKey = privKey
        override fun getCertificate(): Certificate = cert
        override fun getDeviceName(): String = "DeskPad"
    }

    private val connection: InternalConnectionManager

    override val isSupported: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    init {
        val (key, cert) = loadOrGenerateCredentials(appContext)
        connection = InternalConnectionManager(key, cert)
    }

    val hasPairedOnce: Boolean
        get() = File(appContext.filesDir, PAIRED_MARKER_FILE).exists()

    override suspend fun pair(host: String, port: Int, pairingCode: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                val cleanHost = host.trim().ifEmpty { "127.0.0.1" }
                val cleanCode = pairingCode.filter { it.isDigit() }
                if (port !in 1..65535) {
                    return@withContext Result.failure(
                        IllegalArgumentException(appContext.getString(R.string.err_invalid_port, port))
                    )
                }
                if (cleanCode.length != 6) {
                    return@withContext Result.failure(
                        IllegalArgumentException(appContext.getString(R.string.err_invalid_code))
                    )
                }
                val ok = connection.pair(cleanHost, port, cleanCode)
                if (ok) {
                    Log.i(TAG, "Paired with Wireless Debugging at $cleanHost:$port")
                    runCatching { File(appContext.filesDir, PAIRED_MARKER_FILE).writeText("1") }
                    Result.success(Unit)
                } else {
                    Result.failure(IllegalStateException(appContext.getString(R.string.err_pair_rejected)))
                }
            } catch (e: Throwable) {
                Log.e(TAG, "Wireless ADB pair failed: ${e.message}", e)
                val detail = e.message ?: e.javaClass.simpleName
                Result.failure(IllegalStateException(appContext.getString(R.string.err_pair_exception, detail), e))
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
    ): Result<DaemonLaunchResult> = withContext(Dispatchers.IO) {
        try {
            // Ensure no stale half-open connection blocks libadb's isConnected() guard
            runCatching { connection.disconnect() }

            var authRevoked = false
            val connected = try {
                // ALWAYS use TLS 1.3 Wireless Debugging connection (connect(host, port) in
                // libadb-android opens legacy non-TLS TCP and hangs indefinitely on TLS ports!)
                connection.connectTls(appContext, connectTimeoutMs)
            } catch (e: AdbPairingRequiredException) {
                Log.w(TAG, "Wireless ADB pairing required / revoked: ${e.message}", e)
                authRevoked = true
                false
            } catch (e: SSLException) {
                Log.w(TAG, "Wireless ADB TLS rejected (unpaired or revoked): ${e.message}", e)
                authRevoked = true
                false
            } catch (e: Throwable) {
                if (e.cause is SSLException || e.cause is AdbPairingRequiredException) {
                    Log.w(TAG, "Wireless ADB auth rejected (cause): ${e.message}", e)
                    authRevoked = true
                } else {
                    Log.w(TAG, "ADB TLS connect failed: ${e.message}", e)
                }
                false
            }
            if (authRevoked) {
                runCatching { File(appContext.filesDir, PAIRED_MARKER_FILE).delete() }
                return@withContext Result.failure(
                    AdbAuthRevokedException(appContext.getString(R.string.err_adb_auth_revoked))
                )
            }
            if (!connected) {
                return@withContext Result.failure(
                    AdbNotReachableException(appContext.getString(R.string.err_adb_connect_failed))
                )
            }
            runCatching { File(appContext.filesDir, PAIRED_MARKER_FILE).writeText("1") }

            val launchCmd = buildLaunchShellCommand()
            Log.i(TAG, "Launching UhidDaemonMain via local Wireless ADB...")
            val stream = connection.openStream("shell:$launchCmd")
            val launchOutput = StringBuilder()
            try {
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
                runCatching { stream.close() }
                runCatching { connection.disconnect() }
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
                    return@withContext Result.success(DaemonLaunchResult(usbDebuggingEnabled = usbEnabledFromShell))
                }
            }

            Result.failure(
                IllegalStateException(appContext.getString(R.string.err_daemon_port_timeout))
            )
        } catch (e: Throwable) {
            Log.e(TAG, "startDaemon via Wireless ADB failed: ${e.message}", e)
            runCatching { connection.disconnect() }
            val detail = e.message ?: e.javaClass.simpleName
            Result.failure(IllegalStateException(appContext.getString(R.string.err_daemon_launch_exception, detail), e))
        }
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
        // Portable across Pixel, Samsung One UI, Xiaomi HyperOS/MIUI, OnePlus, Motorola:
        // Kill ONLY previously running app_process UhidDaemonMain (never the current sh subshell!),
        // then start a fully detached session via setsid (with nohup fallback).
        return "for p in \$( (ps -A -o PID,ARGS 2>/dev/null || ps -ef) | awk '/app_process/ && /UhidDaemonMain/ && !/awk/ {print \$1}'); do kill \$p 2>/dev/null || true; done; " +
            "APK=\$(pm path $pkg | head -n 1 | cut -d: -f2); " +
            "if command -v setsid >/dev/null 2>&1; then " +
            "(setsid sh -c \"CLASSPATH=\$APK exec app_process / me.kelstar.deskpad.daemon.UhidDaemonMain </dev/null >/data/local/tmp/deskpad_daemon.log 2>&1\" </dev/null >/dev/null 2>&1 &); " +
            "else " +
            "(nohup sh -c \"CLASSPATH=\$APK exec app_process / me.kelstar.deskpad.daemon.UhidDaemonMain </dev/null >/data/local/tmp/deskpad_daemon.log 2>&1\" </dev/null >/dev/null 2>&1 &); " +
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
                val cert = CertificateFactory.getInstance("X.509")
                    .generateCertificate(certFile.inputStream())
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

        @Volatile
        private var instance: DeskPadAdbManager? = null

        fun getInstance(context: Context): DeskPadAdbManager {
            return instance ?: synchronized(this) {
                instance ?: DeskPadAdbManager(context.applicationContext).also { instance = it }
            }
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
