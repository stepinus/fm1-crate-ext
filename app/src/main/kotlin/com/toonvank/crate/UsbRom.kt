package com.toonvank.crate

import android.content.res.AssetManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import fm1.core.JieLi
import fm1.core.RomFlash
import fm1.core.RomImage
import fm1.core.sha256Hex
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import java.util.concurrent.TimeUnit

/**
 * USB ROM mode bulk-only SCSI transport and the M-Flasher RAM loader 1.5.
 *
 * Ported from FM-1 Flasher (MIT, Copyright (c) 2026 ekim.pl@gmail.com), itself adapted from
 * jvitkauskas/m-flasher (MIT, Copyright (c) 2026 Julius Vitkauskas). See NOTICE.md.
 */
class UsbBootConnection private constructor(
    private val connection: UsbDeviceConnection,
    private val iface: UsbInterface,
    private val input: UsbEndpoint,
    private val output: UsbEndpoint,
) : RomFlash, Closeable {
    private class Refused : Exception("USB command refused")

    private var tag = Random().nextInt()
    private val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(12)

    override var flashId: Long = 0L; private set
    override var chipKey: Int = 0; private set
    override var uid: String? = null; private set
    var loader: String? = null; private set

    companion object {
        fun open(manager: UsbManager, device: UsbDevice, assets: AssetManager): UsbBootConnection {
            require(ChipDetector.supports(device)) { "Not a JieLi ROM device (4C4A:8057)" }
            val iface = (0 until device.interfaceCount).map(device::getInterface).single {
                it.interfaceClass == 8 && it.interfaceSubclass == 6 && it.interfaceProtocol == 80
            }
            val endpoints = (0 until iface.endpointCount).map(iface::getEndpoint)
                .filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
            val input = endpoints.single { it.direction == UsbConstants.USB_DIR_IN }
            val output = endpoints.single { it.direction == UsbConstants.USB_DIR_OUT }
            val connection = checkNotNull(manager.openDevice(device)) { "USB open failed" }
            val session = UsbBootConnection(connection, iface, input, output)
            try {
                check(connection.claimInterface(iface, true)) { "USB interface busy" }
                session.start(assets)
                return session
            } catch (failure: Exception) {
                session.close()
                throw failure
            }
        }
    }

    private fun execute(command: ByteArray, data: ByteArray, read: Boolean = true): ByteArray {
        check(!Thread.currentThread().isInterrupted && System.nanoTime() < deadline) { "USB session timeout" }
        val currentTag = ++tag
        val cbw = ByteBuffer.allocate(31).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0x43425355).putInt(currentTag).putInt(data.size)
            .put(if (read) 0x80.toByte() else 0).put(0).put(command.size.toByte()).put(command).array()
        check(connection.bulkTransfer(output, cbw, cbw.size, 3000) == cbw.size) { "USB command failed" }
        val buffer = if (read) ByteArray(maxOf(input.maxPacketSize, data.size)) else data
        val count = connection.bulkTransfer(if (read) input else output, buffer, buffer.size, 5000)
        if (read && count < 0) connection.controlTransfer(2, 1, 0, input.address, null, 0, 1000)
        val earlyStatus = read && count == 13 && JieLi.uint(buffer, 0, 4) == 0x53425355L &&
            JieLi.uint(buffer, 4, 4) == (currentTag.toLong() and 0xFFFFFFFFL)
        val status = if (earlyStatus) buffer else ByteArray(maxOf(64, input.maxPacketSize))
        if (!earlyStatus) check(connection.bulkTransfer(input, status, status.size, 5000) == 13) { "USB status missing" }
        check(JieLi.uint(status, 0, 4) == 0x53425355L &&
            JieLi.uint(status, 4, 4) == (currentTag.toLong() and 0xFFFFFFFFL)) { "USB status mismatch" }
        if (status[12] == 1.toByte()) throw Refused()
        check(status[12] == 0.toByte() && JieLi.uint(status, 8, 4) == 0L) { "USB command failed" }
        check(count == data.size) { "USB data: $count/${data.size}" }
        return if (read) buffer.copyOf(count) else data
    }

    // Keep the complete reply (including the two-byte opcode echo).
    private fun call(command: Int, args: ByteArray = ByteArray(0)): ByteArray {
        val reply = execute(JieLi.cdb(command, args), ByteArray(16))
        check(reply[0] == (command shr 8).toByte() && reply[1] == command.toByte()) { "Loader reply mismatch" }
        return reply
    }

    private fun start(assets: AssetManager, retry: Boolean = true) {
        val inquiry = execute(byteArrayOf(0x12, 0, 0, 0, 36, 0), ByteArray(36))
        check(String(inquiry, 8, 8).trim() == "WL82" && String(inquiry, 16, 16).trim() == "UBOOT1.00") {
            "Not a JieLi download device"
        }
        val running = try {
            call(0xFC40).also { check(String(it, 2, 4) == "MFLR") }
        } catch (_: Refused) { null }
        if (running == null) {
            val other = try { call(0xFC0A); true } catch (_: Refused) { false }
            check(!other) { "Another loader is running; power cycle in download mode" }
        }
        val slotB = running != null &&
            JieLi.uint(running.copyOfRange(10, 14).reversedArray(), 0, 4) != 0x01C28000L
        val address = if (slotB) 0x01C28000 else 0x01C20000
        val image = assets.open(if (slotB) "mflr-loader-b.bin" else "mflr-loader-a.bin").use { it.readBytes() }
        val hash = if (slotB) JieLi.LOADER_B_SHA256 else JieLi.LOADER_A_SHA256
        check(sha256Hex(image) == hash) { "Loader integrity failure" }
        for (offset in image.indices step 512) {
            val data = JieLi.scramble(image.copyOfRange(offset, minOf(offset + 512, image.size)))
            execute(JieLi.cdb(0xFB06, JieLi.writeArgs(address + offset, data)), data, false)
        }
        call(0xFB08, JieLi.be(address, 4) + JieLi.be(1, 2))
        Thread.sleep(150)
        val identity = call(0xFC40)
        JieLi.checkLoader(identity, address)
        val online = call(0xFC0A)
        if (online[2] != 3.toByte()) {
            if (retry) { start(assets, false); return }
            error("Flash unavailable: ${ChipDetector.flashHex(JieLi.uint(online, 4, 4))}")
        }
        flashId = JieLi.uint(online, 4, 4)
        val key = call(0xFC09, JieLi.be(0xAC6900, 4))
        chipKey = JieLi.uint(JieLi.scramble(byteArrayOf(key[7], key[6])), 0, 2).toInt()
        uid = JieLi.uidOf(call(0xFC42).copyOfRange(2, 10))
        loader = String(identity, 6, 3)
    }

    override fun read(address: Int, length: Int): ByteArray {
        require(address >= 0 && length > 0 && address.toLong() + length <= RomImage.SIZE) { "Read outside flash" }
        val result = ByteArray(length)
        for (offset in 0 until length step 4096) {
            val size = minOf(4096, length - offset)
            execute(JieLi.cdb(0xFD05, JieLi.be(address + offset, 4) + JieLi.be(size, 2)), ByteArray(size))
                .copyInto(result, offset)
        }
        return result
    }

    override fun eraseSector(address: Int) {
        require(address >= 0 && address % RomImage.SECTOR == 0 && address < RomImage.SIZE) { "Wrong flash sector" }
        call(0xFB01, JieLi.be(address, 4))
    }

    override fun programSector(address: Int, data: ByteArray) {
        require(address >= 0 && address % RomImage.SECTOR == 0 && address < RomImage.SIZE) { "Wrong flash sector" }
        require(data.size == RomImage.SECTOR) { "Sector must be ${RomImage.SECTOR} bytes" }
        // 256-byte writes fit the loader's minimum supported buffer and NOR page size.
        for (offset in data.indices step 256) {
            val block = data.copyOfRange(offset, offset + 256)
            if (block.any { it != 0xFF.toByte() })
                execute(JieLi.cdb(0xFB04, JieLi.writeArgs(address + offset, block)), block, false)
        }
    }

    /** Position-independent reset from M-Flasher jl.rs, sent only to the inactive RAM slot. */
    fun restart() {
        val running = call(0xFC40)
        val address = if (running.copyOfRange(10, 14).contentEquals(JieLi.be(0x01C28000, 4))) 0x01C20000 else 0x01C28000
        val reset = JieLi.scramble(JieLi.hexBytes(
            "c4 ff 80 fd c7 01 41 20 c1 60 c1 61 c1 62 c1 63 20 00 60 e0 80 4b 41 60 42 30 21 19 c1 60 20 00 f7 9f"))
        execute(JieLi.cdb(0xFB06, JieLi.writeArgs(address, reset)), reset, false)
        // The jump may reset USB before the status arrives. Only a new MIDI endpoint counts as a return.
        runCatching { call(0xFB08, JieLi.be(address, 4) + JieLi.be(1, 2)) }
    }

    override fun close() {
        runCatching { connection.releaseInterface(iface) }
        runCatching { connection.close() }
    }
}

object ChipDetector {
    fun supports(device: UsbDevice) = JieLi.supports(device.vendorId, device.productId)
    fun flashHex(id: Long) = "0x" + id.toString(16).uppercase().padStart(6, '0')
}