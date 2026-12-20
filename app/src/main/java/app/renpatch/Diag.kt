package app.renpatch

import java.io.*
import java.util.zip.GZIPInputStream
import java.util.zip.ZipFile

/** Reads an APK and reports how its Ren'Py game is packaged. Read-only, changes nothing. */
object Diag {
  private fun cstr(b: ByteArray, off: Int, len: Int) = String(b, off, len, Charsets.UTF_8).substringBefore('\u0000')

  private fun readFully(i: InputStream, b: ByteArray): Boolean {
    var n = 0
    while (n < b.size) {
      val r = i.read(b, n, b.size - n)
      if (r < 0) return false
      n += r
    }
    return true
  }

  private fun skipFully(i: InputStream, n: Long) {
    var left = n
    val buf = ByteArray(8192)
    while (left > 0) {
      val r = i.read(buf, 0, minOf(left, 8192L).toInt())
      if (r < 0) break
      left -= r
    }
  }

  fun run(apk: File): String {
    val sb = StringBuilder()
    fun l(s: String) { sb.append(s).append('\n') }
    ZipFile(apk).use { zf ->
      val all = zf.entries().asSequence().toList()
      l("=== APK DIAGNOSTICS ===")
      l("Entries: ${all.size}, size ${apk.length() / 1048576} MB")
      val abis = all.map { it.name }.filter { it.startsWith("lib/") }.map { it.split("/").getOrElse(1) { "" } }.toSet()
      l("Native ABIs: " + (if (abis.isEmpty()) "none" else abis.joinToString(", ")))

      val other = all.filter { e ->
        e.name.startsWith("assets/") && !e.isDirectory &&
          listOf("assets/x-game/", "assets/game/", "assets/x-renpy/", "assets/renpy/").none { e.name.startsWith(it) }
      }
      l("")
      l("Other files in assets/ (${other.size}):")
      other.take(40).forEach { l("  ${it.name}  ${it.size}b  ${if (it.method == 0) "stored" else "deflated"}") }

      val gamePre = all.map { it.name }.firstOrNull { Regex("^assets/(?:x-)?game/[^/]+\\.(?:rpyc?|rpa)$").matches(it) }
        ?.substringBeforeLast('/')?.plus("/")
      l("")
      if (gamePre == null) l("Game folder: NOT FOUND")
      else {
        val g = all.filter { it.name.startsWith(gamePre) && !it.isDirectory }
        l("Game folder: $gamePre  (${g.size} files)")
        for (ext in listOf(".rpa", ".rpyc", ".rpy", ".rpymc", ".py", ".rpi")) {
          val m = g.filter { it.name.endsWith(ext) }
          if (m.isNotEmpty()) l("  $ext: ${m.size}")
        }
        g.filter { it.name.endsWith(".rpa") }.forEach { l("  archive ${it.name.removePrefix(gamePre)}  ${it.size / 1048576} MB  ${if (it.method == 0) "stored" else "deflated"}") }
        g.filter { it.name.endsWith(".rpyc") }.take(8).forEach { l("  e.g. ${it.name.removePrefix(gamePre)}") }
      }

      // private.mp3 holds Ren'Py's own Python files
      val priv = all.firstOrNull { it.name == "assets/private.mp3" }
      l("")
      if (priv == null) l("assets/private.mp3: not present")
      else {
        l("assets/private.mp3: ${priv.size} bytes")
        try {
          val raw = BufferedInputStream(zf.getInputStream(priv), 1 shl 16)
          raw.mark(4)
          val b0 = raw.read(); val b1 = raw.read()
          raw.reset()
          val ins: InputStream = if (b0 == 0x1f && b1 == 0x8b) GZIPInputStream(raw, 1 shl 16) else raw
          l("  format: " + (if (b0 == 0x1f && b1 == 0x8b) "gzip tar" else "plain, first bytes %02x %02x".format(b0, b1)))
          scanTar(ins, ::l)
        } catch (e: Throwable) { l("  could not read it: $e") }
      }
    }
    return sb.toString()
  }

  private fun scanTar(ins: InputStream, l: (String) -> Unit) {
    val hdr = ByteArray(512)
    var longName: String? = null
    var seen = 0
    val top = ArrayList<String>()
    val keys = listOf("script_version", "version_tuple", "version_name", "version =")
    while (true) {
      if (!readFully(ins, hdr)) break
      if (hdr.all { it == 0.toByte() }) break
      val size = cstr(hdr, 124, 12).trim().ifEmpty { "0" }.toLongOrNull(8) ?: 0L
      val type = hdr[156].toInt().toChar()
      var name = cstr(hdr, 0, 100)
      val pre = cstr(hdr, 345, 155)
      if (pre.isNotEmpty()) name = "$pre/$name"
      val padded = (size + 511) / 512 * 512
      if (type == 'L' && size < 65536) {
        val b = ByteArray(size.toInt()); readFully(ins, b)
        longName = cstr(b, 0, b.size)
        skipFully(ins, padded - size)
        continue
      }
      if (longName != null) { name = longName; longName = null }
      seen++
      val clean = name.removePrefix("./")
      if (clean.count { it == '/' } <= 1 && top.size < 60) top.add(clean + (if (type == '5') "" else "  (${size}b)"))
      val regular = type == '0' || type == '\u0000'
      val want = regular && size in 1L..600000L &&
        (clean.endsWith("renpy/__init__.py") || clean.endsWith("renpy/vc_version.py") || clean == "main.py" || clean.endsWith("/main.py"))
      if (want) {
        val b = ByteArray(size.toInt()); readFully(ins, b)
        skipFully(ins, padded - size)
        l("  --- $clean ---")
        val lines = String(b, Charsets.UTF_8).lines()
        if (clean.endsWith("main.py")) lines.take(15).forEach { l("    " + it.take(140)) }
        else lines.filter { ln -> keys.any { ln.contains(it) } }.take(12).forEach { l("    " + it.trim().take(140)) }
      } else skipFully(ins, padded)
    }
    l("  files inside: $seen")
    l("  top-level entries:")
    top.forEach { l("    $it") }
  }
}
