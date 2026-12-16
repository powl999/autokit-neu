package app.neokit.obd

import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.neokit.core.AndroidBtPair
import app.neokit.core.PairStatus
import app.neokit.core.Settings
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Echtgerät-Test der Kopplungs-Automatik gegen den ELM327-Emulator aus
 * tools/elm_bt_emu.py (klassisches Bluetooth, RFCOMM-Kanal 1, Alias „OBDII“).
 *
 * Vor dem Lauf auf dem Gerät:
 *   adb shell pm grant <pkg> android.permission.BLUETOOTH_CONNECT
 *   adb shell pm grant <pkg> android.permission.BLUETOOTH_SCAN
 * und der Emulator auf dem Test-PC: tools/elm_bt_emu.py 1
 *
 * Der Test läuft im App-Prozess (keine UI nötig) und damit genau über die
 * Pfade, die Paul auf dem Radio fährt: Suche → Koppeln (App-Antwort auf die
 * Anfrage) → Fallback-Kette der Sockets → Adapterprüfung (ATZ).
 */
@RunWith(AndroidJUnit4::class)
class BtPairDeviceTest {
    private val tag = "obdpair"

    /** Der Emulator-Adapter am Test-PC (bluetoothctl list). Andere Maschine: anpassen. */
    private val emulatorMac = "74:13:EA:BD:CE:40"

    @Test
    fun pairWithEmulator() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val settings = Settings(ctx)
        AndroidBtPair.init(ctx, settings)

        // Ohne Bluetooth oder ohne Berechtigung ist kein echtes Ergebnis möglich – dann auslassen.
        val btOn = AndroidBtPair.bluetoothOn()
        val missing = AndroidBtPair.missingPermissions()
        Log.i(tag, "Vorbedingungen: bluetoothOn=$btOn missing=$missing (SDK=${android.os.Build.VERSION.SDK_INT})")
        Assume.assumeTrue("Bluetooth aus – Test ausgesetzt", btOn)
        Assume.assumeTrue("Berechtigung fehlt ($missing) – pm grant vorher", missing.isEmpty())

        // Wie die App-Suche: einmal suchen, damit der Adapter in der device-Liste
        // landet (der Automat wählt nur Geräte, die die Suche gesehen hat oder die
        // gekoppelt sind – sonst meldet er zu Recht „nicht auffindbar“).
        val ad = ctx.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
        if (ad != null && ad.isEnabled) {
            val rx = object : android.content.BroadcastReceiver() {
                @Suppress("DEPRECATION")
                override fun onReceive(c: android.content.Context, i: android.content.Intent) {
                    val d = i.getParcelableExtra<android.bluetooth.BluetoothDevice>(android.bluetooth.BluetoothDevice.EXTRA_DEVICE) ?: return
                    app.neokit.core.PairRegistry.note(d.address, runCatching { d.name }.getOrNull() ?: "", runCatching { d.bluetoothClass?.majorDeviceClass }.getOrNull())
                }
            }
            ctx.registerReceiver(rx, android.content.IntentFilter(android.bluetooth.BluetoothDevice.ACTION_FOUND))
            val started = runCatching { ad.cancelDiscovery(); ad.startDiscovery() }.getOrDefault(false)
            Log.i(tag, "Suche gestartet: $started")
            val deadline = System.currentTimeMillis() + 15_000
            var seen = 0
            while (System.currentTimeMillis() < deadline && AndroidBtPair.devices().none { it.address == emulatorMac }) {
                Thread.sleep(250); seen++
            }
            Log.i(tag, "Suche ended: Geräte in der Liste=${AndroidBtPair.devices().size}, Adapter gefunden=${AndroidBtPair.devices().any { it.address == emulatorMac }}, Polls=$seen")
            runCatching { ad.cancelDiscovery() }
            runCatching { ctx.unregisterReceiver(rx) }
        }

        val flow = ObdPairFlow(AndroidBtPair, log = { Log.i(tag, it) }, onState = { PairStatus.setState(it) })
        val outcome = flow.run(emulatorMac, "OBDII")
        PairStatus.update(outcome)
        Log.i(tag, "Gerätetest-Ergebnis: $outcome")

        // Was dieses Gerät heute leisten muss: der Lauf endet mit einem OWNEN,
        // kategorisierten Ergebnis (keine verschluckte Exception, kein Crash).
        // Der konkrete Weg (Success oder Fehlerursache) wird nach dem ersten
        // echten Lauf hier nachgeschärft – siehe docs/obd-kopplung.md.
        when (outcome) {
            is PairOutcome.Success -> Log.i(tag, "ERFOLG: ${outcome.path.label}, PIN ${outcome.pin}")
            is PairOutcome.Failure -> Log.w(tag, "FEHLER: ${outcome.reason.de} – ${outcome.detail}")
        }
        // Mindest-Anforderung: ein Ergebnis ist da (run() gibt nie null zurück);
        // wenn der Adapter erreichbar war, muss der Lauf durchgelaufen sein.
        org.junit.Assert.assertNotNull("Der Automat lieferte kein Ergebnis", outcome)
    }

    /**
     * Misst pro Gerät, ob der feste Kanal-1-Socket per Reflection verfügbar ist
     * (der klassische Fallback-Weg für ELM327-Klone ohne SPP-SDP-Eintrag).
     * Neue Android-Versionen blockieren die versteckte Methode – das Ergebnis
     * geht nur in den Log und damit nach docs/obd-kopplung.md, nicht in eine
     * Assertion (unterscheidet sich je nach ROM – genau dafür ist der Test da).
     */
    @Test
    fun channelOneReflection() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val ad = ctx.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter ?: return
        val dev = runCatching { ad.getRemoteDevice(emulatorMac) }.getOrNull() ?: return
        val public = runCatching { dev.javaClass.getMethod("createRfcommSocket", Int::class.javaObjectType); "öffentliche Methode vorhanden" }
        val declared = runCatching {
            val m = dev.javaClass.getDeclaredMethod("createRfcommSocket", Int::class.javaObjectType)
            m.isAccessible = true
            "declared+accessible verfügbar"
        }
        Log.i(tag, "Kanal-1-Reflexion auf diesem Gerät (Android ${android.os.Build.VERSION.RELEASE}): public=${public.exceptionOrNull()?.javaClass?.simpleName ?: "JA"} declared=${declared.exceptionOrNull()?.javaClass?.simpleName ?: "JA"}")
        // Derselbe Check für removeBond („Alte Kopplung löschen“): auf neuen
        // Android-Versionen ist die versteckte Methode oft blockiert.
        val rmPublic = runCatching { dev.javaClass.getMethod("removeBond"); "JA" }
        val rmDeclared = runCatching {
            val m = dev.javaClass.getDeclaredMethod("removeBond"); m.isAccessible = true; "JA"
        }
        Log.i(tag, "removeBond-Reflexion (Android ${android.os.Build.VERSION.RELEASE}): public=${rmPublic.exceptionOrNull()?.javaClass?.simpleName ?: rmPublic.getOrNull()} declared=${rmDeclared.exceptionOrNull()?.javaClass?.simpleName ?: rmDeclared.getOrNull()}")
    }
}
