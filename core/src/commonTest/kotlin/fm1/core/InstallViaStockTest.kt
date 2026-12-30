package fm1.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import kotlin.test.*

/** The official V15 hop for custom-over-custom, and its skip when m-bootloader is installed (or the user opted in). */
@OptIn(ExperimentalCoroutinesApi::class)
class InstallViaStockTest {
    private val fast = Timing(identityMs = 500, afterUpgradeMs = 100, receiveMs = 3000, keepOpenMs = 200, deviceAppearMs = 20_000, returnMs = 20_000, retryDelayMs = 50)
    private val synth = makePackage("FM-1_910")
    private val official = makePackage("FM-1_015", seed = 9)
    private val target = Target("Synth", "synth", "1", "any", true)

    private class Host(val unit: MockFm1, val official: ByteArray, val skip: Boolean = false, val mboot: Boolean = false) : InstallHost {
        val history = ArrayList<InstallRecord>(); val packages = HashMap<String, ByteArray>(); var stockCalls = 0
        override fun show(flow: Flow?) {}
        override suspend fun kept(sha256: String) = packages[sha256]
        override suspend fun keep(pkg: FirmwarePackage) { packages[pkg.sha256] = pkg.raw }
        override suspend fun stock(): ByteArray { stockCalls++; return official }
        override fun expect(pkg: FirmwarePackage) = unit.useImage(pkg)
        override fun installed(r: InstallRecord) { history += r }
        override fun skipViaStock() = skip
        override fun mbootInstalled() = mboot
    }
    private class Rig(val unit: MockFm1, val host: Host, val installer: Installer)
    private fun TestScope.rig(identity: String, inLoader: Boolean = false, skip: Boolean = false, mboot: Boolean = false, mbootVersion: String? = null,
        stockSha: String = official.sha256): Rig {
        val unit = MockFm1(backgroundScope, synth, identity).also {
            if (mbootVersion != null) { it.loaderDesc = DeviceDesc("FM-1 Update", 0x1209, 0x0002); it.mbootVersion = mbootVersion }
            it.start(inLoader = inLoader)
        }
        val host = Host(unit, official.raw, skip, mboot)
        var kept: String? = null
        return Rig(unit, host, Installer(backgroundScope, unit, InstallJournal({ 1 }, { kept }) { kept = it }, host, { null }, { null }, { 5 }, fast, stockSha))
    }
    private fun TestScope.until(what: String, ok: () -> Boolean) { var n = 0; while (!ok()) { advanceTimeBy(100); check(n++ < 10_000) { "never $what" } } }
    private suspend fun TestScope.confirm(r: Rig): Flow.Confirm {
        r.installer.prepare(target) { synth.raw }
        until("asked") { r.installer.flow is Flow.Confirm }
        return r.installer.flow as Flow.Confirm
    }
    private fun Flow.Confirm.codes() = problems.map { it.code }

    @Test fun customToCustomKeepsStockHopByDefault() = runTest {
        val r = rig("FM-1_900")
        val c = confirm(r)
        assertNotNull(c.stock, "custom over custom must still go via official V15")
        assertTrue("via-stock" in c.codes()); assertTrue("leaving" in c.codes())
        assertFalse(Preflight.blocked(c.problems)); assertEquals(1, r.host.stockCalls)
        r.installer.confirm(); until("finished") { r.installer.flow is Flow.Finished }
        assertEquals(UpdateResult.Success("FM-1_910", true), (r.installer.flow as Flow.Finished).result)
        assertEquals(2, r.unit.committedCount)
    }

    @Test fun skipWritesCustomDirectlyWithMboot() = runTest {
        val r = rig("FM-1_900", skip = true, mboot = true)
        val c = confirm(r)
        assertNull(c.stock, "with m-bootloader no official V15 hop")
        assertTrue("mboot-direct" in c.codes()); assertFalse("via-stock" in c.codes())
        assertFalse(Preflight.blocked(c.problems)); assertEquals(0, r.host.stockCalls)
        r.installer.confirm(); until("finished") { r.installer.flow is Flow.Finished }
        assertEquals(UpdateResult.Success("FM-1_910", true), (r.installer.flow as Flow.Finished).result)
        assertEquals("FM-1_910", r.unit.identity); assertEquals(1, r.unit.committedCount)
    }

    @Test fun manualSkipWithoutMbootWritesDirectlyWithoutMbootNote() = runTest {
        val r = rig("FM-1_900", skip = true)
        val c = confirm(r)
        assertNull(c.stock); assertFalse("via-stock" in c.codes()); assertFalse("mboot-direct" in c.codes())
        assertFalse(Preflight.blocked(c.problems)); assertEquals(0, r.host.stockCalls)
        r.installer.confirm(); until("finished") { r.installer.flow is Flow.Finished }
        assertEquals(UpdateResult.Success("FM-1_910", true), (r.installer.flow as Flow.Finished).result)
        assertEquals(1, r.unit.committedCount)
    }

    @Test fun stockAndStockTargetNeverUseTheHop() = runTest {
        // Stock firmware -> custom: one write, no hop even with skip off.
        val fromStock = rig("FM-1_015")
        val a = confirm(fromStock); assertNull(a.stock); assertFalse("via-stock" in a.codes()); assertEquals(0, fromStock.host.stockCalls)
        fromStock.installer.dismiss()

        // Custom -> official V15: the target itself is stock, so nothing extra to put on first.
        val custom = rig("FM-1_900")
        custom.installer.prepare(Target("Official V15", Library.STOCK_ID, "15", "any", true)) { official.raw }
        until("asked") { custom.installer.flow is Flow.Confirm }
        val b = custom.installer.flow as Flow.Confirm
        assertNull(b.stock); assertFalse("via-stock" in b.codes()); assertEquals(0, custom.host.stockCalls)
    }

    @Test fun fm1OpenAndUpdateModeNeverUseTheHop() = runTest {
        // FM1 Open is blocked and must not be sent through stock.
        val open = rig("FM-1_8000014", skip = true, mboot = true)
        val a = confirm(open)
        assertNull(a.stock); assertTrue("fm1-open" in a.codes()); assertFalse("mboot-direct" in a.codes()); assertTrue(Preflight.blocked(a.problems))

        // Loader with m-bootloader: no hop (it requires a running unit), and m-bootloader is reported.
        val loader = rig("FM-1_015", inLoader = true, mbootVersion = "3.1")
        val b = confirm(loader)
        assertNull(b.stock); assertFalse("via-stock" in b.codes()); assertTrue("mboot-mode" in b.codes()); assertFalse(Preflight.blocked(b.problems))
    }
}