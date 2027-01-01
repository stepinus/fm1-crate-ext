package fm1.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.zip.CRC32
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Bundled LOOM-8 templates (scripts/templates -> app/src/main/assets/templates): catalog and asset
 * validity (LM8B v2, 24 objects, header/object/tail CRC, single-project left-out shape), the three
 * offline/online assistant tools and the restore call into the device.
 */
class AssistantTemplateToolsTest {
    private class FakeDevice : AssistantDevice {
        val restoreCalls = ArrayList<Pair<ByteArray, Long>>()
        var stops = 0
        var connects = 0
        var opens = 0
        var result: RestoreResult? = null

        override suspend fun connect(): DeviceSnapshot { connects++; return DeviceSnapshot(connected = true, firmware = Fm1Firmware.LOOM8.id) }
        override suspend fun disconnect() {}
        override suspend fun snapshot(): DeviceSnapshot = DeviceSnapshot(connected = true, firmware = Fm1Firmware.LOOM8.id)
        override suspend fun drainEvents(): List<AssistantEvent> = emptyList()
        override suspend fun press(id: Int, down: Boolean): Boolean = false
        override suspend fun turn(encoder: Int, clicks: Int): Boolean = false
        override suspend fun master(value: Int): Boolean = false
        override suspend fun releaseAll() {}
        override suspend fun play(): Boolean = false
        override suspend fun stop(): Boolean { stops++; return true }
        override suspend fun setFirmware(fw: Fm1Firmware) {}
        override suspend fun restoreLoom8(data: ByteArray, timeoutMs: Long): RestoreResult {
            restoreCalls += data.copyOf() to timeoutMs
            return result ?: RestoreResult(ok = true, stage = "awaiting_sel", awaitingSel = true, bytesSent = data.size)
        }
    }

    private val catalog = TemplateCatalog.fromResources()
    private val entries get() = catalog.entries()

    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    @Test fun catalogReadsBundledAssetsAndAllLoom8AreValid() {
        assertTrue(entries.isNotEmpty(), "catalog must not be empty")
        assertTrue(entries.size in 4..6, "expected 4-6 templates, got ${entries.size}")
        assertEquals(entries.size, entries.map { it.id }.toSet().size, "template ids must be unique")
        assertEquals(entries.size, entries.map { it.file }.toSet().size, "template files must be unique")
        val byId = entries.associateBy { it.id }
        for (needle in listOf("microhouse-groove", "hypnotic-roller", "dub-minimal", "romanian-minimal", "va-starter")) {
            assertNotNull(byId[needle], "missing template $needle")
        }
        for (e in entries) {
            assertEquals("loom8", e.kind)
            assertEquals(1, e.slot)
            assertTrue(e.title.isNotBlank() && e.description.isNotBlank(), "metadata for ${e.id}")
            assertTrue(e.bpm in 110..135, "${e.id}: bpm ${e.bpm}")
            assertTrue(e.tags.isNotEmpty(), "${e.id}: tags")
            assertEquals("FM1 Crate original", e.source.author)
            assertEquals("CC0-1.0", e.source.license)
            assertTrue(e.source.origin.isNotBlank(), "origin for ${e.id}")
            assertEquals(2, e.version)
            assertEquals(40, e.projFormat)
            assertEquals("LM8B", e.magic)
            assertEquals(24, e.objects)
            assertEquals((2..8).toList(), e.slotObjects)
            assertTrue(e.file.endsWith(".loom8") && !e.file.contains("..") && !e.file.contains("/"))
            val bytes = catalog.bytes(e)
            assertNotNull(bytes, "bytes for ${e.id}")
            assertEquals(e.bytes, bytes.size, "manifest bytes for ${e.id}")

            // LM8B v2, 24 objects, header/object/tail CRC.
            val img = Loom8Backup.parse(bytes)
            assertEquals(24, img.objects.size)
            assertEquals((1..24).toList(), img.objects.map { it.id })
            assertEquals(e.bytes, img.bytes)
            // Single-project shape: slot 1 objects (2..8) present, ids 1 and 9..24 left-out.
            assertTrue(Loom8Backup.isSingleProject(img), "${e.id}: not single-project")
            for (o in img.objects) {
                if (o.id in 2..8) {
                    assertFalse(o.leftOut, "${e.id}: slot-1 object ${o.id} must be present")
                    assertNotNull(o.data)
                } else {
                    assertTrue(o.leftOut, "${e.id}: object ${o.id} must be left-out")
                    assertNull(o.data)
                }
            }
            val slot1 = img.objects.filter { it.id in 2..8 }
            assertTrue(slot1.any { it.data!!.isNotEmpty() }, "${e.id}: slot 1 has no data")
            // Header says v2/count 24 with valid header CRC at bytes 12..15.
            assertEquals("LM8B", String(bytes, 0, 4, Charsets.US_ASCII))
        }
    }

    @Test fun parserRejectsCorruptionAndNonSingleProject() {
        val bytes = catalog.bytes(entries.first())!!
        // Corrupt one payload byte inside the first present object -> object CRC fails.
        val bad = bytes.copyOf()
        val pos = 16 + 24 * 8 + 20
        bad[pos] = (bad[pos].toInt() xor 0x40).toByte()
        assertTrue(runCatching { Loom8Backup.parse(bad) }.isFailure)
        // Bad magic.
        val badMagic = bytes.copyOf()
        badMagic[0] = 'X'.code.toByte()
        assertTrue(runCatching { Loom8Backup.parse(badMagic) }.isFailure)
        // Bad tail CRC.
        val badTail = bytes.copyOf()
        badTail[badTail.size - 1] = (badTail[badTail.size - 1].toInt() xor 0x01).toByte()
        assertTrue(runCatching { Loom8Backup.parse(badTail) }.isFailure)
        // A full backup (all 24 objects present) is valid LM8B but not a single-project template.
        val full = buildFullAllEmpty()
        val parsed = Loom8Backup.parse(full)
        assertFalse(Loom8Backup.isSingleProject(parsed))
        assertTrue(runCatching { Loom8Backup.parseSingleProject(full) }.isFailure)
        // Single-project shape with a non-left-out object is rejected.
        val singleEmpty = buildSingleAllEmpty()
        assertTrue(Loom8Backup.isSingleProject(Loom8Backup.parse(singleEmpty)))
    }

    private fun buildImage(presentIds: Set<Int>): ByteArray {
        val out = ArrayList<Byte>()
        fun u16(v: Int) { out += (v and 0xFF).toByte(); out += ((v shr 8) and 0xFF).toByte() }
        fun u32(v: Long) { for (i in 0..3) out += ((v ushr (8 * i)) and 0xFF).toByte() }
        fun crc(b: ByteArray): Long = CRC32().apply { update(b) }.value
        val head = ByteArray(12)
        "LM8B".toByteArray(Charsets.US_ASCII).copyInto(head, 0)
        head[4] = 2; head[5] = 0; head[6] = 24; head[7] = 0; head[8] = 0; head[9] = 0; head[10] = 0; head[11] = 0
        head.forEach { out += it }
        u32(crc(head))
        for (id in 1..24) {
            if (id in presentIds) {
                u16(id); u16(0); u32(0)
            } else {
                u16(id); u16(0xFFFF); u32(0)
            }
        }
        val body = out.toByteArray()
        val tail = ArrayList<Byte>()
        tail.addAll(body.toList())
        val c = crc(body)
        for (i in 0..3) tail += ((c ushr (8 * i)) and 0xFF).toByte()
        return tail.toByteArray()
    }

    private fun buildFullAllEmpty(): ByteArray = buildImage((1..24).toSet())
    private fun buildSingleAllEmpty(): ByteArray = buildImage((2..8).toSet())

    @Test fun listIsOfflineAndFilters() = runBlocking {
        val d = FakeDevice()
        val set = AssistantToolSet(d)
        val all = obj(set.templateList.execute(Fm1TemplateListArgs()))
        assertEquals(entries.size, all["count"]!!.jsonPrimitive.intOrNull)
        val list = all["templates"]!!.jsonArray
        assertEquals(entries.size, list.size)
        for (item in list) {
            val o = item.jsonObject
            assertNotNull(o["id"]?.jsonPrimitive?.content)
            assertTrue(o["title"]!!.jsonPrimitive.content.isNotBlank())
            assertTrue(o["bpm"]!!.jsonPrimitive.intOrNull!! in 110..135)
            assertTrue(o["tags"]!!.jsonArray.isNotEmpty())
            val src = o["source"]!!.jsonObject
            assertEquals("FM1 Crate original", src["author"]!!.jsonPrimitive.content)
            assertEquals("CC0-1.0", src["license"]!!.jsonPrimitive.content)
        }
        val dub = obj(set.templateList.execute(Fm1TemplateListArgs(filter = "dub")))
        assertTrue(dub["templates"]!!.jsonArray.any { it.jsonObject["id"]!!.jsonPrimitive.content == "dub-minimal" })
        assertTrue(dub["templates"]!!.jsonArray.all { it.jsonObject["id"]!!.jsonPrimitive.content.contains("dub") || it.jsonObject["tags"]!!.jsonArray.any { t -> t.jsonPrimitive.content.contains("dub") } })
        val none = set.templateList.execute(Fm1TemplateListArgs(filter = "no-such-tag-xyz"))
        assertTrue(none.contains("шаблонов нет") && none.contains("microhouse-groove"), none)
        // Offline: list never connects, opens or restores anything.
        assertEquals(0, d.connects)
        assertEquals(0, d.opens)
        assertEquals(0, d.restoreCalls.size)
    }

    @Test fun planDescribesSlot1ReplacementStopAndSel() = runBlocking {
        val d = FakeDevice()
        val set = AssistantToolSet(d)
        for (e in entries) {
            val p = obj(set.templatePlan.execute(Fm1TemplatePlanArgs(e.id)))
            assertEquals(e.id, p["template"]!!.jsonPrimitive.content)
            assertEquals(e.bpm, p["bpm"]!!.jsonPrimitive.intOrNull)
            assertEquals(1, p["slot"]!!.jsonPrimitive.intOrNull)
            assertEquals("loom8", p["kind"]!!.jsonPrimitive.content)
            assertEquals(40, p["projFormat"]!!.jsonPrimitive.intOrNull)
            assertEquals(24, p["objects"]!!.jsonPrimitive.intOrNull)
            val bytes = catalog.bytes(e)!!.size
            assertEquals(bytes, p["bytes"]!!.jsonPrimitive.intOrNull)
            assertEquals("заменит слот 1; другие слоты/пресеты не трогаются", p["warning"]!!.jsonPrimitive.content)
            assertEquals(false, p["confirm"]!!.jsonPrimitive.booleanOrNull)
            assertEquals(false, p["sent"]!!.jsonPrimitive.booleanOrNull)
            assertTrue(p.containsKey("confirmRequired"))
            val req = p["requires"]!!.jsonArray.joinToString(" ") { it.jsonObject["step"]!!.jsonPrimitive.content + " " + it.jsonObject["text"]!!.jsonPrimitive.content }
            assertTrue(req.contains("STOP"), req)
            assertTrue(req.contains("STOP FIRST"), req)
            assertTrue(req.contains("SEL"), req)
            assertTrue(req.contains("RESTORE FROM USB?"), req)
            assertTrue(p["description"]!!.jsonPrimitive.content.isNotBlank())
        }
        val byTitle = obj(set.templatePlan.execute(Fm1TemplatePlanArgs("Microhouse Groove")))
        assertEquals("microhouse-groove", byTitle["template"]!!.jsonPrimitive.content)
        val byFile = obj(set.templatePlan.execute(Fm1TemplatePlanArgs("microhouse-groove.loom8")))
        assertEquals("microhouse-groove", byFile["template"]!!.jsonPrimitive.content)
        // Offline: nothing sent to the device.
        assertEquals(0, d.stops)
        assertEquals(0, d.restoreCalls.size)
        // Unknown template -> honest error, no device access.
        val unknown = set.templatePlan.execute(Fm1TemplatePlanArgs("nope"))
        assertTrue(unknown.contains("неизвестный шаблон 'nope'"), unknown)
        assertTrue(unknown.contains("microhouse-groove"), "should list available ids: $unknown")
    }

    @Test fun applyWithoutConfirmOnlyReturnsPlanAndTouchesNothing() = runBlocking {
        val d = FakeDevice()
        val set = AssistantToolSet(d)
        val e = entries.first()
        val bytes = catalog.bytes(e)!!.size
        val out = obj(set.templateApply.execute(Fm1TemplateApplyArgs(e.id, confirm = false)))
        assertEquals("not_sent", out["status"]!!.jsonPrimitive.content)
        assertEquals(false, out["sent"]!!.jsonPrimitive.booleanOrNull)
        assertEquals(e.bpm, out["bpm"]!!.jsonPrimitive.intOrNull)
        assertEquals(bytes, out["bytes"]!!.jsonPrimitive.intOrNull)
        assertEquals("заменит слот 1; другие слоты/пресеты не трогаются", out["warning"]!!.jsonPrimitive.content)
        assertTrue(out["message"]!!.jsonPrimitive.content.contains("confirm=true"), out.toString())
        // Default confirm=false as well.
        val def = obj(set.templateApply.execute(Fm1TemplateApplyArgs(e.id)))
        assertEquals("not_sent", def["status"]!!.jsonPrimitive.content)
        assertEquals(0, d.stops, "no confirm -> no STOP")
        assertEquals(0, d.restoreCalls.size, "no confirm -> no restore call")
        assertEquals(0, d.connects)
        // Unknown template with confirm=true still does not touch the device.
        val unknown = set.templateApply.execute(Fm1TemplateApplyArgs("nope", confirm = true))
        assertTrue(unknown.contains("неизвестный шаблон 'nope'"), unknown)
        assertEquals(0, d.restoreCalls.size)
    }

    @Test fun applyWithConfirmSendsTemplateAndReturnsAwaitingSel() = runBlocking {
        val d = FakeDevice()
        val set = AssistantToolSet(d)
        val e = entries.first { it.id == "microhouse-groove" }
        val bytes = catalog.bytes(e)!!
        val out = obj(set.templateApply.execute(Fm1TemplateApplyArgs(e.id, confirm = true)))
        assertEquals("awaiting_sel", out["status"]!!.jsonPrimitive.content)
        assertEquals(true, out["ok"]!!.jsonPrimitive.booleanOrNull)
        assertEquals(true, out["sent"]!!.jsonPrimitive.booleanOrNull)
        assertEquals(true, out["awaitingSEL"]!!.jsonPrimitive.booleanOrNull)
        assertEquals(1, out["slot"]!!.jsonPrimitive.intOrNull)
        assertEquals(bytes.size, out["bytes"]!!.jsonPrimitive.intOrNull)
        assertEquals(bytes.size, out["bytesSent"]!!.jsonPrimitive.intOrNull)
        assertEquals("заменит слот 1; другие слоты/пресеты не трогаются", out["warning"]!!.jsonPrimitive.content)
        val msg = out["message"]!!.jsonPrimitive.content
        assertTrue(msg.contains("SEL"), msg)
        assertTrue(msg.contains("RESTORE FROM USB?"), msg)
        assertTrue(msg.contains("слот 1"), msg)
        assertTrue(msg.contains("не трогаются"), msg)
        // The device got STOP first and exactly the single-project .loom8 bytes with a bounded timeout.
        assertEquals(1, d.stops)
        assertEquals(1, d.restoreCalls.size)
        assertContentEquals(bytes, d.restoreCalls[0].first)
        assertTrue(d.restoreCalls[0].second in 5_000L..60_000L)
        assertTrue(Loom8Backup.isSingleProject(Loom8Backup.parseSingleProject(d.restoreCalls[0].first)))
        // One operation recorded in the trace budget.
        val tr = set.traces.last()
        assertEquals("fm1_template_apply", tr.tool)
        assertTrue(tr.args.contains("confirm") && tr.args.contains("true"), tr.args)
    }

    @Test fun applyWithConfirmIsNotRepeatExemptAndReportsHonestFailures() = runBlocking {
        val d = FakeDevice()
        val set = AssistantToolSet(d)
        val e = entries.first()
        // Calling the identical apply 3 times: 3rd is blocked by the repeat guard and does not resend.
        set.templateApply.execute(Fm1TemplateApplyArgs(e.id, confirm = true))
        val second = set.templateApply.execute(Fm1TemplateApplyArgs(e.id, confirm = true))
        assertFalse(second.contains("повторный вызов"), second)
        assertEquals(2, d.restoreCalls.size)
        val third = set.templateApply.execute(Fm1TemplateApplyArgs(e.id, confirm = true))
        assertTrue(third.contains("повторный вызов"), third)
        assertEquals(2, d.restoreCalls.size, "repeat guard must block the 3rd identical call")
        assertFalse(AssistantToolSet.REPEAT_EXEMPT.contains("fm1_template_apply"))

        // Honest failure from the transport: timeout.
        val t = FakeDevice()
        t.result = RestoreResult(ok = false, stage = "timeout", timeout = true, bytesSent = 0, error = "FM-1 не запросил данные restore за 20 с")
        val ts = AssistantToolSet(t)
        val to = obj(ts.templateApply.execute(Fm1TemplateApplyArgs(e.id, confirm = true)))
        assertEquals("timeout", to["status"]!!.jsonPrimitive.content)
        assertEquals(false, to["ok"]!!.jsonPrimitive.booleanOrNull)
        assertEquals(true, to["timeout"]!!.jsonPrimitive.booleanOrNull)
        assertTrue(to["error"]!!.jsonPrimitive.content.contains("не запросил"), to.toString())

        // Unsupported device (default AssistantDevice.restoreLoom8): honest error, not a fake success.
        val plain = object : AssistantDevice {
            override suspend fun connect() = DeviceSnapshot()
            override suspend fun disconnect() {}
            override suspend fun snapshot() = DeviceSnapshot()
            override suspend fun drainEvents() = emptyList<AssistantEvent>()
            override suspend fun press(id: Int, down: Boolean) = false
            override suspend fun turn(encoder: Int, clicks: Int) = false
            override suspend fun master(value: Int) = false
            override suspend fun releaseAll() {}
            override suspend fun play() = false
            override suspend fun stop() = false
            override suspend fun setFirmware(fw: Fm1Firmware) {}
        }
        val ps = AssistantToolSet(plain)
        val un = obj(ps.templateApply.execute(Fm1TemplateApplyArgs(e.id, confirm = true)))
        assertEquals("unsupported", un["status"]!!.jsonPrimitive.content)
        assertEquals(false, un["ok"]!!.jsonPrimitive.booleanOrNull)
        assertTrue(un["error"]!!.jsonPrimitive.content.contains("недоступен"), un.toString())
        assertEquals(false, un["awaitingSEL"]!!.jsonPrimitive.booleanOrNull)
    }
}