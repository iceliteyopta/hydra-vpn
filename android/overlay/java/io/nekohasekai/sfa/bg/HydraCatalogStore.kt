package io.nekohasekai.sfa.bg

import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.locks.ReentrantLock
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

internal data class VerifiedCatalog(val version: Long, val entries: List<String>, val digest: ByteArray) {
    // Signed VPN suffixes are sorted. Check complete DNS labels, never substrings.
    fun matchesSuffix(host: String): Boolean {
        var candidate = host
        while ('.' in candidate) {
            if (entries.binarySearch(candidate) >= 0) return true
            candidate = candidate.substringAfter('.')
        }
        return false
    }
}
internal enum class CatalogKind(val field: String, val filename: String, val cache: String) {
    DOMAINS("domains", "catalog-v1.json", "hydra-domain-catalog"),
    APPS("packages", "apps-v1.json", "hydra-app-catalog"),
    VPN("vpn_domains", "vpn-v1.json", "hydra-vpn-catalog");

    val byteLimit get() = if (this == VPN) 6 * 1024 * 1024 else catalogEnvelopeLimit
}
internal enum class CatalogRefresh { NOT_DUE, IN_PROGRESS, UNCHANGED, UPDATED, FAILED }

internal const val catalogEnvelopeLimit = 2 * 1024 * 1024

internal fun InputStream.readCatalogBytes(limit: Int = catalogEnvelopeLimit, checkDeadline: () -> Unit = {}): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (true) {
        checkDeadline()
        val n = read(buf)
        if (n < 0) return out.toByteArray()
        require(n <= limit - out.size()) { "Catalog exceeds size limit" }
        out.write(buf, 0, n)
    }
}

private fun parseObject(bytes: ByteArray): JSONObject {
    val source = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    val tokener = JSONTokener(source)
    val obj = try { tokener.nextValue() as? JSONObject } catch (_: StackOverflowError) { null }
    requireNotNull(obj) { "Invalid catalog object" }
    require(tokener.nextClean() == '\u0000' && '\u0000' !in source)
    return obj
}

private val hostLabel = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
private val publicTld = Regex("[a-z]{2,63}|xn--[a-z0-9-]+")
private val reservedTlds = setOf("alt", "arpa", "corp", "example", "home", "internal", "invalid", "lan", "local", "localdomain", "localhost", "onion", "test")
private fun isCatalogHost(value: String): Boolean {
    if (value.length !in 4..253) return false
    val labels = value.split('.')
    return labels.size >= 2 && labels.all(hostLabel::matches) &&
        publicTld.matches(labels.last()) && labels.last() !in reservedTlds
}

private val packageId = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
private fun validPackage(id: String) = id.length <= 255 && packageId.matches(id) &&
    !id.startsWith("com.android.") && !id.startsWith("android.") && id != "io.github.iceliteyopta.hydra.vpn"

// Only the APK-embedded seed uses this format. Downloads must be signed envelopes.
private fun bundledApps(text: ByteArray): VerifiedCatalog {
    val ids = text.decodeToString(throwOnInvalidSequence = true).lineSequence()
        .map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }.toList()
    require(ids.size in 1..20000 && ids.all(::validPackage) && ids.toSet().size == ids.size)
    return VerifiedCatalog(0, ids, MessageDigest.getInstance("SHA-256").digest(text))
}

@OptIn(ExperimentalEncodingApi::class)
internal fun verifyCatalog(envelope: ByteArray, publicKey: ByteArray, kind: CatalogKind = CatalogKind.DOMAINS): VerifiedCatalog {
    require(envelope.size <= kind.byteLimit)
    val json = parseObject(envelope)
    require(json.length() == 2)
    val payload = Base64.decode(json.get("payload") as String)
    val signature = Base64.decode(json.get("signature") as String)
    val verified = Signature.getInstance("SHA256withECDSA").run {
        initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(publicKey)))
        update(payload)
        verify(signature)
    }
    require(verified) { "Catalog signature mismatch" }
    val body = parseObject(payload)
    require(body.length() == 3 && body.get("schema") == 1) { "Unsupported catalog schema" }
    val version = when (val v = body.get("version")) {
        is Int -> v.toLong()
        is Long -> v
        else -> error("Invalid catalog version")
    }
    require(version > 0)
    // The field name is signed, preventing cross-use of a valid domain feed as a package list.
    val entries = body.getJSONArray(kind.field)
    val limit = if (kind == CatalogKind.VPN) 160_000 else 20_000
    require(entries.length() in 1..limit)
    val unique = linkedSetOf<String>()
    for (i in 0 until entries.length()) {
        val entry = entries.get(i) as String
        val valid = if (kind == CatalogKind.APPS) validPackage(entry) else isCatalogHost(entry)
        require(valid && unique.add(entry)) { "Invalid catalog entry" }
    }
    val result = if (kind == CatalogKind.VPN) unique.sorted() else unique.toList()
    return VerifiedCatalog(version, result, MessageDigest.getInstance("SHA-256").digest(payload))
}

internal class HydraCatalogStore(
    directory: File,
    private val publicKey: ByteArray,
    private val builtin: ByteArray,
    private val kind: CatalogKind = CatalogKind.DOMAINS,
) {
    private val cached = File(directory, kind.cache + ".json")
    // Do not rename the lock file: processes must always lock the same inode.
    private val marker = File(directory, kind.cache + ".lock")
    private val refreshLock get() = locks.getValue(kind)

    private val base by lazy {
        if (kind == CatalogKind.APPS) bundledApps(builtin) else verifyCatalog(builtin, publicKey, kind)
    }

    fun current(): VerifiedCatalog {
        val local = try {
            cached.inputStream().use { verifyCatalog(it.readCatalogBytes(kind.byteLimit), publicKey, kind) }
        } catch (_: Exception) { null }
        return if (local != null && local.version > base.version) local else base
    }

    // sing-box watches this private file. Only a verified list of hostnames can reach it.
    // Serialize the short publication step across the UI and service processes.
    @Synchronized
    fun vpnRulePath(): String {
        require(kind == CatalogKind.VPN)
        val target = File(cached.parentFile, "hydra-vpn-rules.json")
        RandomAccessFile(File(cached.parentFile, "hydra-vpn-rules.lock"), "rw").use { file ->
            file.channel.lock().use {
                val catalog = current()
                val tmp = File.createTempFile("vpn-rules-", ".tmp", cached.parentFile)
                try {
                    tmp.bufferedWriter().use { writer ->
                        writer.write("""{"version":3,"rules":[{"domain_suffix":[""")
                        for ((index, host) in catalog.entries.withIndex()) {
                            if (index > 0) writer.write(",")
                            writer.write("\"$host\"")
                        }
                        writer.write("]}]}")
                    }
                    check(tmp.renameTo(target))
                } finally { tmp.delete() }
            }
        }
        return target.absolutePath
    }

    fun refresh(force: Boolean, now: Long, fetch: () -> ByteArray): CatalogRefresh {
        // A suspended Android process can hold a lock for an arbitrary time. Never block a
        // second caller; the signed snapshot remains usable while the first one downloads.
        if (!refreshLock.tryLock()) return CatalogRefresh.IN_PROGRESS
        try {
            RandomAccessFile(marker, "rw").use { stamp ->
                val lock = stamp.channel.tryLock() ?: return CatalogRefresh.IN_PROGRESS
                lock.use {
                    // 9 bytes for throttling, followed by the highest accepted version and its SHA-256.
                    // Keep the latter even if the cached envelope is later damaged or removed.
                    val hasWatermark = stamp.length() == 49L
                    if (!force && (stamp.length() == 9L || hasWatermark)) {
                        stamp.seek(0)
                        val checkedAt = stamp.readLong()
                        val interval = if (stamp.readBoolean()) 24 * 60 * 60_000L else 60 * 60_000L
                        if (now >= checkedAt && now - checkedAt in 0 until interval) return CatalogRefresh.NOT_DUE
                    }
                    fun mark(success: Boolean) {
                        stamp.seek(0)
                        stamp.writeLong(now)
                        stamp.writeBoolean(success)
                    }
                    mark(false)
                    val previous = current()
                    val bytes = fetch()
                    val next = verifyCatalog(bytes, publicKey, kind)
                    fun acceptVersion(version: Long, digest: ByteArray) {
                        require(next.version >= version) { "Older catalog" }
                        require(next.version != version || next.digest.contentEquals(digest)) { "Conflicting catalog version" }
                    }
                    acceptVersion(previous.version, previous.digest)
                    if (hasWatermark) {
                        stamp.seek(9)
                        val version = stamp.readLong()
                        val digest = ByteArray(32).also { stamp.readFully(it) }
                        acceptVersion(version, digest)
                    }
                    val changed = next.version > previous.version
                    if (changed) {
                        val tmp = File.createTempFile("hydra-catalog-", ".tmp", cached.parentFile)
                        try {
                            FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
                            // Both files live in the same private directory. Android's rename(2) is atomic.
                            check(tmp.renameTo(cached)) { "Could not replace the catalog" }
                        } finally { tmp.delete() }
                    }
                    stamp.seek(9)
                    stamp.writeLong(next.version)
                    stamp.write(next.digest)
                    stamp.setLength(49)
                    mark(true)
                    stamp.fd.sync()
                    return if (changed) CatalogRefresh.UPDATED else CatalogRefresh.UNCHANGED
                }
            }
        } finally { refreshLock.unlock() }
    }

    private companion object { val locks = CatalogKind.values().associateWith { ReentrantLock() } }
}
