package com.toonvank.crate

import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.midi.MidiDeviceInfo
import android.os.Build
import fm1.core.BackupMeta
import fm1.core.BackupStore
import fm1.core.Probe
import fm1.core.RomBackup
import fm1.core.RomEndpoint
import fm1.core.RomIdentity
import fm1.core.RomImage
import fm1.core.RomTransition
import fm1.core.JieLi
import fm1.core.looksLikeFm1
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** One ROM operation's result and the fresh backups touched along the way. */
data class RestoreOutcome(val meta: BackupMeta, val preRestore: BackupMeta)

/**
 * Talks to an FM-1 in JieLi USB ROM mode: switches it from MIDI, requests Android USB permission,
 * reads verified 1 MiB images and writes same-device restores.
 *
 * The ROM transition command and loader protocol are ported from FM-1 Flasher (MIT, ekim.pl@gmail.com).
 */
class RomBackupManager(
    private val app: Application,
    private val midi: MidiTransport,
    val store: BackupStore,
    private val probe: () -> Probe?,
) {
    private val usb get() = app.getSystemService(UsbManager::class.java)
    private val pendingPermission = AtomicReference<Pair<String, CompletableDeferred<Boolean>>?>(null)

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_USB_PERMISSION) return
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            @Suppress("DEPRECATION")
            val device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE) as? UsbDevice
            val pending = pendingPermission.get() ?: return
            if (device == null || device.deviceName == pending.first) {
                if (pendingPermission.compareAndSet(pending, null)) pending.second.complete(granted)
            }
        }
    }

    init {
        val filter = IntentFilter(ACTION_USB_PERMISSION)
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(permissionReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") app.registerReceiver(permissionReceiver, filter)
    }

    /** Reads a full, double-verified backup from the connected FM-1 and saves it atomically. */
    suspend fun backup(firmwareName: String, product: String, onProgress: (String, Float?) -> Unit): BackupMeta =
        withContext(Dispatchers.IO) {
            val device = enterRom(onProgress)
            UsbBootConnection.open(usb, device, app.assets).use { flash ->
                check(flash.flashId in RomImage.SUPPORTED_FLASH_IDS && flash.chipKey == RomImage.CHIP_KEY) {
                    "This FM-1 uses an unsupported flash chip (JEDEC ${ChipDetector.flashHex(flash.flashId)}, chip key ${flash.chipKey}); no backup was saved."
                }
                val bytes = RomBackup.readVerified(flash, { text, percent -> onProgress(text, percent / 100f) })
                val meta = store.save(
                    bytes = bytes,
                    firmwareName = firmwareName,
                    product = product,
                    createdAt = System.currentTimeMillis(),
                    flashId = flash.flashId,
                    chipKey = flash.chipKey,
                    uid = flash.uid,
                )
                // Try to leave ROM mode so the unit comes back as MIDI. A failed reset does not undo the backup.
                runCatching { flash.restart() }
                meta
            }
        }

    /** Restores [meta] onto the connected unit only when flash id, chip key and UID all match. */
    suspend fun restore(
        meta: BackupMeta,
        currentFirmwareName: String,
        currentProduct: String,
        onProgress: (String, Float?) -> Unit,
    ): RestoreOutcome = withContext(Dispatchers.IO) {
        val image = store.loadForWrite(meta)
        val device = enterRom(onProgress)
        UsbBootConnection.open(usb, device, app.assets).use { flash ->
            val flashUid = flash.uid
            check(flash.flashId == meta.flashId && flash.chipKey == meta.chipKey &&
                meta.uid != null && flashUid != null && flashUid.equals(meta.uid, ignoreCase = true)) {
                "This backup belongs to another FM-1 (flash id, chip key or unit UID differs). Nothing was written."
            }
            onProgress("Reading the current flash before restoring", 0f)
            val before = RomBackup.readVerified(flash, { text, percent -> onProgress(text, percent / 100f) })
            val preRestore = store.save(
                bytes = before,
                firmwareName = (currentFirmwareName.ifBlank { meta.firmwareName }.take(160)) + " (before restore)",
                product = currentProduct.ifBlank { meta.product },
                createdAt = System.currentTimeMillis(),
                flashId = flash.flashId,
                chipKey = flash.chipKey,
                uid = flashUid,
            )
            val plan = RomBackup.planRestore(meta, image, before, RomIdentity(flash.flashId, flash.chipKey, flashUid))
            RomBackup.apply(flash, plan, { text, percent -> onProgress(text, percent / 100f) })
            runCatching { flash.restart() }
            RestoreOutcome(meta, preRestore)
        }
    }

    /** Finds a ROM-mode unit, or switches the connected MIDI FM-1 into ROM mode. */
    private suspend fun enterRom(onProgress: (String, Float?) -> Unit): UsbDevice {
        val manager = usb
        val existing = manager.deviceList.values.filter(ChipDetector::supports)
        check(existing.size <= 1) { "Several FM-1 units in ROM mode are connected. Connect only one." }
        existing.singleOrNull()?.let { return withPermission(it) }

        // Switching to ROM mode needs a running FM-1 that answers MIDI.
        val state = probe()
        check(state is Probe.Running) {
            "The FM-1 is not answering over MIDI. Connect it, switch it on, and tap Check again."
        }
        val peers = midi.devices.value.filter { (_, desc) ->
            (desc.name.contains("FM-1", ignoreCase = true) || desc.looksLikeFm1()) && !desc.isLoader &&
                !desc.name.contains("Update", ignoreCase = true)
        }
        val peer = peers.singleOrNull() ?: run {
            check(peers.isEmpty()) { "Several MIDI devices are connected. Connect only one FM-1." }
            error("The FM-1 is not available over USB MIDI. Unplug and reconnect the cable, then try again.")
        }
        val (info, desc) = peer
        onProgress("Switching the FM-1 to ROM mode", null)
        val link = midi.open(5000) { it.id == desc.id }
            ?: error("Could not open the FM-1 MIDI port. Unplug and reconnect the cable, then try again.")
        link.use { it.send(JieLi.ROM_MODE_COMMAND) }

        val deadline = System.currentTimeMillis() + 18_000L
        val transition = RomTransition()
        var found: UsbDevice? = null
        while (System.currentTimeMillis() < deadline) {
            delay(300)
            val attached = manager.deviceList
            val rom = attached.values.filter(ChipDetector::supports)
            val midiPresent = midi.devices.value.any { it.second.id == desc.id }
            val endpoints = rom.map { RomEndpoint(it.deviceId, it.deviceName) }
            if (transition.observe(midiPresent, endpoints)) {
                found = rom.single()
                break
            }
        }
        val device = found ?: error("The FM-1 did not enter ROM mode. Some firmwares do not support this command; power-cycle the unit and try again.")
        check(manager.deviceList[device.deviceName]?.deviceId == device.deviceId) {
            "The FM-1 disconnected while entering ROM mode."
        }
        return withPermission(device)
    }

    /** Requests Android USB permission with a BroadcastReceiver + PendingIntent and waits for the answer. */
    private suspend fun withPermission(device: UsbDevice): UsbDevice {
        val manager = usb
        if (manager.hasPermission(device)) return device
        val deferred = CompletableDeferred<Boolean>()
        val request = device.deviceName to deferred
        check(pendingPermission.compareAndSet(null, request)) { "A USB permission dialog is already open. Answer it first." }
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(app.packageName)
        val pending = PendingIntent.getBroadcast(
            app, 1, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        try {
            manager.requestPermission(device, pending)
            val granted = withTimeoutOrNull(30_000) { deferred.await() }
                ?: error("No answer to the USB permission request. Try again.")
            check(granted) { "USB access to the FM-1 was denied." }
            check(manager.deviceList[device.deviceName]?.deviceId == device.deviceId) {
                "The FM-1 disconnected before the operation started."
            }
            // The permission result can arrive with a fresh UsbDevice instance for the same attachment.
            return manager.deviceList[device.deviceName] ?: device
        } finally {
            pendingPermission.compareAndSet(request, null)
        }
    }

    companion object {
        private const val ACTION_USB_PERMISSION = "com.toonvank.crate.USB_PERMISSION"
    }
}