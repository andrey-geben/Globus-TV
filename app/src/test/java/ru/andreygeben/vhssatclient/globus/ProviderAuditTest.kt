package ru.andreygeben.vhssatclient.globus

import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Diagnostic-only for the private bundled provider build. Prints names, never stream URLs. */
class ProviderAuditTest {
    @Test
    fun auditBundledProvider() {
        val file = listOf(
            File("src/standalone/assets/provider/playlist.m3u"),
            File("app/src/standalone/assets/provider/playlist.m3u")
        ).firstOrNull { it.exists() }
        assumeTrue("private provider asset not present", file != null)
        val entries = GlobusPlaylist.parse(file!!.readText(Charsets.UTF_8))
        val source = GlobusSource(title = "Мой провайдер", kind = "builtin", url = GlobusBuiltin.ASSET)
        val checked = runBlocking { GlobusHealth.checkAll(entries, source, 4) }
        println("PROVIDER_AUDIT total=${checked.size} alive=${checked.count { it.alive == true }} dead=${checked.count { it.alive != true }} silent=${checked.count { it.alive == true && it.hasAudio == false }}")
        checked.forEachIndexed { i, e ->
            println("PROVIDER_AUDIT\t${i + 1}\t${e.name}\tgroup=${e.group}\talive=${e.alive}\thasAudio=${e.hasAudio}\tdetail=${e.healthDetail}")
        }
    }
}
