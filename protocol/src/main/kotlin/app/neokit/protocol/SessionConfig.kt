package app.neokit.protocol

/** Everything the host tells the dongle at session start. */
data class SessionConfig(
    val width: Int = 1280,
    val height: Int = 720,
    val fps: Int = 30,
    val dpi: Int = 160,
    val nightMode: Boolean = false,
    val rightHandDrive: Boolean = false,
    val wifi5g: Boolean = true,
    val micSource: MicSource = MicSource.CAR,
    val boxName: String = "NeoKit",
    val mediaDelayMs: Int = 300,
    /** Size of the Android Auto UI the dongle requests from the phone; null = same as video. */
    val aaWidth: Int? = null,
    val aaHeight: Int? = null,
    /** Write /etc/android_work_mode = 1 (node-carplay option). null = don't send. */
    val androidWorkMode: Boolean? = true,
    val audioTransferToCar: Boolean = false,
    val chargeMode: Boolean = true,
    /** Extra BoxSettings keys (experiments only). */
    val extraBoxSettings: Map<String, Any> = emptyMap(),
) {
    enum class MicSource { CAR, BOX }
}

object InitSequence {
    /**
     * Ordered start messages. Order follows node-carplay's start() (docs/protokoll.md 5.1);
     * node-carplay sends them concurrently, we send strictly in this order.
     */
    fun build(c: SessionConfig, nowMs: Long): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        out += Outgoing.sendInt(DongleFile.DPI, c.dpi)
        out += Outgoing.open(c.width, c.height, c.fps)
        out += Outgoing.sendInt(DongleFile.NIGHT_MODE, if (c.nightMode) 1 else 0)
        out += Outgoing.sendInt(DongleFile.HAND_DRIVE, if (c.rightHandDrive) 1 else 0)
        out += Outgoing.sendInt(DongleFile.CHARGE_MODE, if (c.chargeMode) 1 else 0)
        out += Outgoing.sendString(DongleFile.BOX_NAME, c.boxName.take(16))
        out += Outgoing.boxSettings(boxSettingsJson(c, nowMs))
        out += Outgoing.command(Cmd.WIFI_ENABLE)
        out += Outgoing.command(if (c.wifi5g) Cmd.WIFI_5G else Cmd.WIFI_24G)
        out += Outgoing.command(if (c.micSource == SessionConfig.MicSource.BOX) Cmd.MIC_BOX else Cmd.MIC_CAR)
        out += Outgoing.command(if (c.audioTransferToCar) Cmd.AUDIO_TRANSFER_ON else Cmd.AUDIO_TRANSFER_OFF)
        c.androidWorkMode?.let { out += Outgoing.sendInt(DongleFile.ANDROID_WORK_MODE, if (it) 1 else 0) }
        return out
    }

    /** Sent ~1 s after the start messages (node-carplay does the same). */
    fun followUp(): List<ByteArray> = listOf(Outgoing.command(Cmd.WIFI_CONNECT))

    fun boxSettingsJson(c: SessionConfig, nowMs: Long): String {
        val pairs = mutableListOf<Pair<String, Any?>>(
            "mediaDelay" to c.mediaDelayMs,
            "syncTime" to nowMs / 1000,
            "androidAutoSizeW" to (c.aaWidth ?: c.width),
            "androidAutoSizeH" to (c.aaHeight ?: c.height),
        )
        c.extraBoxSettings.forEach { (k, v) -> pairs += k to v }
        return Json.obj(*pairs.toTypedArray())
    }
}
