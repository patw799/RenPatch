package app.renpatch

import android.content.Context
import com.android.apksig.ApkSigner
import java.io.*
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.zip.*

object Patcher {
  private class Count(o: OutputStream) : FilterOutputStream(o) {
    var n = 0L
    override fun write(b: Int) { out.write(b); n++ }
    override fun write(b: ByteArray, o: Int, l: Int) { out.write(b, o, l); n += l }
  }

  private val GAME = Regex("^((?:.*/)?(?:x-)?game/)[^/]+\\.(?:rpyc?|rpa)$")

  /** progress(stage, done, total). total <= 0 means "unknown, show a spinner". */
  fun patch(
    ctx: Context, apk: File, mods: List<Pair<String, () -> InputStream>>, out: File,
    progress: (String, Int, Int) -> Unit = { _, _, _ -> }
  ): String {
    val zf = ZipFile(apk)
    val prefix = zf.entries().asSequence().mapNotNull { GAME.find(it.name)?.groupValues?.get(1) }.firstOrNull()
      ?: error("No game folder. Entries: " + zf.entries().asSequence().map { it.name }.filter { !it.startsWith("res/") && !it.endsWith(".dex") && !it.endsWith(".png") }.take(20).joinToString(", "))

    // Ren'Py looks files up in the APK with an "x-" on every path component
    // (game/script.rpyc is stored as assets/x-game/x-script.rpyc). Split-pack APKs use plain names.
    val xnames = prefix.endsWith("x-game/")
    fun apkName(n: String) = if (xnames) n.split("/").joinToString("/") { "x-$it" } else n

    val replaced = mods.map { prefix + apkName(it.first) }.toSet()
    var nReplaced = 0
    val rpas = zf.entries().asSequence().count { it.name.startsWith(prefix) && it.name.endsWith(".rpa") }
    val total = zf.size() + mods.size
    var done = 0

    val unsigned = File(ctx.cacheDir, "unsigned.apk")
    val cnt = Count(BufferedOutputStream(FileOutputStream(unsigned), 1 shl 16))
    ZipOutputStream(cnt).use { zos ->
      zos.setLevel(1)
      for (e in zf.entries()) {
        done++
        if (done % 20 == 0) progress("Copying APK contents", done, total)
        val n = e.name
        if (n in replaced) { nReplaced++; continue }
        if (e.isDirectory) continue
        if (n.startsWith("META-INF/") && Regex(".*\\.(SF|RSA|DSA|EC)$|.*MANIFEST\\.MF$").matches(n)) continue
        if (e.method == ZipEntry.STORED) {
          val ne = ZipEntry(n).apply { method = ZipEntry.STORED; size = e.size; compressedSize = e.size; crc = e.crc }
          val a = if (n.endsWith(".so")) 4096 else 4
          val base = cnt.n + 30 + n.toByteArray().size
          if (base % a != 0L) {
            val m = ((a - (base + 4) % a) % a).toInt()
            ne.extra = ByteArray(4 + m).also { it[0] = 0x35; it[1] = 0xD9.toByte(); it[2] = (m and 255).toByte(); it[3] = (m shr 8).toByte() }
          }
          zos.putNextEntry(ne)
        } else zos.putNextEntry(ZipEntry(n))
        zf.getInputStream(e).use { it.copyTo(zos) }
        zos.closeEntry()
      }
      for ((name, open) in mods) {
        done++
        progress("Adding mod files", done, total)
        zos.putNextEntry(ZipEntry(prefix + apkName(name)))
        open().use { it.copyTo(zos) }
        zos.closeEntry()
      }
    }
    zf.close()

    progress("Signing APK (can take a minute)", 0, 0)
    val pw = "android".toCharArray()
    val ks = KeyStore.getInstance("PKCS12").apply { ctx.assets.open("sign.p12").use { load(it, pw) } }
    val cfg = ApkSigner.SignerConfig.Builder("k", ks.getKey("k", pw) as PrivateKey, listOf(ks.getCertificate("k") as X509Certificate)).build()
    ApkSigner.Builder(listOf(cfg)).setInputApk(unsigned).setOutputApk(out)
      .setV1SigningEnabled(true).setV2SigningEnabled(true).setMinSdkVersion(26).build().sign()
    unsigned.delete()

    return "Game folder in APK: $prefix\n" +
      "Mod files written: ${mods.size} (replaced $nReplaced existing, ${mods.size - nReplaced} new)\n" +
      (if (rpas > 0) "Note: this game has $rpas .rpa archive(s). Ren'Py checks archives before loose APK files, so a mod file with the same name as one inside an .rpa will be ignored. New file names work.\n" else "")
  }
}
