package app.neokit.ui

import android.os.Bundle
import app.neokit.R
import app.neokit.core.DeviceInfo
import app.neokit.link.DongleState

/** Facts about the radio and the dongle, for photos or export. */
class InfoActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        render()
    }

    override fun render() {
        val text = DeviceInfo.text(this) + "\n-- Dongle --\n" +
            "Firmware              : ${DongleState.firmware.ifEmpty { "—" }}\n" +
            "Produkt / HW          : ${DongleState.productType} / ${DongleState.hwVersion}\n" +
            "BT / WLAN-Name        : ${DongleState.btName} / ${DongleState.wifiName}\n" +
            "USB                   : ${DongleState.usbInfo.ifEmpty { "—" }}\n" +
            "Gekoppelte Handys     : ${DongleState.pairedPhones.joinToString { "${it.name} (${it.type})" }.ifEmpty { "—" }}\n"
        val col = ui.page(getString(R.string.title_info), actions = listOf(
            getString(R.string.btn_export) to { Export.pick(this, "neokit-info-${Export.stamp()}.txt", text) },
            getString(R.string.btn_export_downloads) to { Export.toDownloads(this, "neokit-info-${Export.stamp()}.txt", text) }))
        val c = ui.card(col)
        c.addView(ui.text(text, 13f, mono = true))
    }
}
