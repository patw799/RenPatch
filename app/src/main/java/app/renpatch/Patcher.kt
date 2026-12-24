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

  /** Script source. Ren'Py will not read these from inside an APK, so they are copied out by the bootstrap at launch. */
  fun isSource(n: String) = n.endsWith(".rpy", true) || n.endsWith(".rpym", true) || n.endsWith("_ren.py", true)

  /** A STORED (uncompressed) zip entry, padded so its data is 4-byte (or 4096 for .so) aligned. */
  private fun storedEntry(n: String, size: Long, crc: Long, cnt: Count): ZipEntry {
    val ne = ZipEntry(n).apply { method = ZipEntry.STORED; this.size = size; compressedSize = size; this.crc = crc }
    val a = if (n.endsWith(".so")) 4096 else 4
    val base = cnt.n + 30 + n.toByteArray().size
    if (base % a != 0L) {
      val m = ((a - (base + 4) % a) % a).toInt()
      ne.extra = ByteArray(4 + m).also { it[0] = 0x35; it[1] = 0xD9.toByte(); it[2] = (m and 255).toByte(); it[3] = (m shr 8).toByte() }
    }
    return ne
  }

  /** progress(stage, done, total). total <= 0 means "unknown, show a spinner". */
  fun patch(
    ctx: Context, apk: File, mods: List<Pair<String, () -> InputStream>>, out: File,
    progress: (String, Int, Int) -> Unit = { _, _, _ -> }
  ): String {
    val zf = ZipFile(apk)
    val entryNames = zf.entries().asSequence().map { it.name }.toSet()
    val prefix = entryNames.mapNotNull { GAME.find(it)?.groupValues?.get(1) }.firstOrNull()
      ?: error("No game folder. Entries: " + entryNames.filter { !it.startsWith("res/") && !it.endsWith(".dex") && !it.endsWith(".png") }.take(20).joinToString(", "))

    // Ren'Py looks files up in the APK with an "x-" on every path component
    // (game/script.rpyc is stored as assets/x-game/x-script.rpyc). Split-pack APKs use plain names.
    val xnames = prefix.endsWith("x-game/")
    fun apkName(n: String) = if (xnames) n.split("/").joinToString("/") { "x-$it" } else n

    // Ren'Py only opens .rpa archives that are real files on the phone, never ones inside an APK.
    // So compiled files go into the APK as loose files. Source files and mod archives go in as data,
    // with a manifest and a small precompiled bootstrap that copies them into the game's own
    // writable folder at launch.
    val sources = mods.filter { isSource(it.first) }
    val archives = mods.filter { it.first.endsWith(".rpa", true) || it.first.endsWith(".rpi", true) }
    val copied = sources + archives
    val compiled = mods.filter { m -> copied.none { it.first == m.first } }

    val toAdd = ArrayList<Pair<String, () -> InputStream>>(compiled)
    if (copied.isNotEmpty()) {
      val rels = copied.map { it.first.replace('\\', '/').trimStart('/') }
      val manifest = rels.joinToString("\n").toByteArray(Charsets.UTF_8)
      val boot = android.util.Base64.decode(BootData.B64, android.util.Base64.DEFAULT)
      toAdd.add("renpatch_boot.rpyc" to { ByteArrayInputStream(boot) })
      toAdd.add("renpatch_manifest.txt" to { ByteArrayInputStream(manifest) })
      copied.forEachIndexed { i, m -> toAdd.add("renpatch_mods/" + rels[i] + ".src" to m.second) }
    }

    val replaced = toAdd.map { prefix + apkName(it.first) }.toSet()
    val gameArchives = entryNames.filter { it.startsWith(prefix) && it.endsWith(".rpa") }.map { it.removePrefix(prefix) }
    val overrides = compiled.count { (prefix + apkName(it.first)) in entryNames }
    val total = zf.size() + toAdd.size
    var done = 0

    val unsigned = File(ctx.cacheDir, "unsigned.apk")
    val cnt = Count(BufferedOutputStream(FileOutputStream(unsigned), 1 shl 16))
    ZipOutputStream(cnt).use { zos ->
      zos.setLevel(1)
      for (e in zf.entries()) {
        done++
        if (done % 20 == 0) progress("Copying APK contents", done, total)
        val n = e.name
        if (n in replaced || e.isDirectory) continue
        if (n.startsWith("META-INF/") && Regex(".*\\.(SF|RSA|DSA|EC)$|.*MANIFEST\\.MF$").matches(n)) continue
        if (e.method == ZipEntry.STORED) zos.putNextEntry(storedEntry(n, e.size, e.crc, cnt))
        else zos.putNextEntry(ZipEntry(n))
        zf.getInputStream(e).use { it.copyTo(zos) }
        zos.closeEntry()
      }
      for ((name, open) in toAdd) {
        done++
        progress("Adding mod files", done, total)
        val crc = CRC32()
        var size = 0L
        open().use { i ->
          val b = ByteArray(65536)
          while (true) { val r = i.read(b); if (r < 0) break; crc.update(b, 0, r); size += r }
        }
        zos.putNextEntry(storedEntry(prefix + apkName(name), size, crc.value, cnt))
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
      "Game's own archives: " + (if (gameArchives.isEmpty()) "none (scripts are loose files)" else gameArchives.joinToString(", ")) + "\n" +
      (if (compiled.isNotEmpty()) "Added ${compiled.size} compiled mod file(s) as loose files ($overrides replace a file in the game)\n" else "") +
      (if (copied.isNotEmpty()) "Bundled ${copied.size} file(s) (${copied.joinToString(", ") { it.first }}). The game copies them into its own folder on first launch and restarts once. You should see a 'RenPatch: N mod file(s) active' message in game.\n" else "")
  }
}
