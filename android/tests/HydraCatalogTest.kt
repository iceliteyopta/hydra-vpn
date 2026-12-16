package io.nekohasekai.sfa.bg

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private fun payload(version: Long, vararg domains: String) = JSONObject().put("schema", 1).put("version", version)
    .put("domains", JSONArray(domains.toList())).toString().toByteArray()

private fun appPayload(version: Long, vararg apps: String) = JSONObject().put("schema", 1).put("version", version)
    .put("packages", JSONArray(apps.toList())).toString().toByteArray()

private fun sign(bytes: ByteArray, pair: KeyPair): ByteArray {
    val signature = Signature.getInstance("SHA256withECDSA").run { initSign(pair.private); update(bytes); sign() }
    val base64 = Base64.getEncoder()
    return JSONObject().put("payload", base64.encodeToString(bytes)).put("signature", base64.encodeToString(signature)).toString().toByteArray()
}

private fun awaitFile(file: File) {
    val deadline = System.nanoTime() + 10_000_000_000L
    while (!file.exists()) {
        check(System.nanoTime() < deadline) { "Timed out waiting for ${file.name}" }
        Thread.sleep(25)
    }
}

private fun concurrentWorker(directory: File, id: String) {
    val key = File(directory, "key.der").readBytes()
    val store = HydraCatalogStore(directory, key, File(directory, "base.json").readBytes())
    File(directory, "$id-started").createNewFile()
    val update = runCatching {
        store.refresh(true, 12_345) {
            if (id == "newer") {
                File(directory, "newer-locked").createNewFile()
                awaitFile(File(directory, "release"))
            }
            File(directory, "$id.json").readBytes()
        }
    }
    if (id == "newer") check(update.getOrThrow() == CatalogRefresh.UPDATED)
    else check(update.getOrNull() == CatalogRefresh.IN_PROGRESS || update.exceptionOrNull()?.message == "Older catalog")
}

private fun testProcessLock(directory: File, key: ByteArray, base: ByteArray, pair: KeyPair) {
    directory.mkdir()
    File(directory, "key.der").writeBytes(key)
    File(directory, "base.json").writeBytes(base)
    File(directory, "newer.json").writeBytes(sign(payload(30, "newer.ru"), pair))
    File(directory, "older.json").writeBytes(sign(payload(25, "older.ru"), pair))
    fun launch(id: String) = ProcessBuilder(File(System.getProperty("java.home"), "bin/java").path,
        "-cp", System.getProperty("java.class.path"), "io.nekohasekai.sfa.bg.HydraCatalogTestKt",
        "--worker", directory.path, id).inheritIO().start()
    val writers = mutableListOf(launch("newer"))
    try {
        awaitFile(File(directory, "newer-locked"))
        writers.add(launch("older"))
        awaitFile(File(directory, "older-started"))
        File(directory, "release").createNewFile()
        for (writer in writers) check(writer.waitFor(15, TimeUnit.SECONDS) && writer.exitValue() == 0)
        check(HydraCatalogStore(directory, key, base).current().version == 30L)
    } finally { writers.filter { it.isAlive }.forEach { it.destroyForcibly() } }
}

fun main(args: Array<String>) {
    if (args.firstOrNull() == "--worker") { concurrentWorker(File(args[1]), args[2]); return }
    val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    val publicKey = pair.public.encoded
    val base = sign(payload(10, "bank.ru"), pair)
    check(verifyCatalog(base, publicKey).entries == listOf("bank.ru"))
    val corrupted = JSONObject(base.toString(Charsets.UTF_8)).put("payload", Base64.getEncoder().encodeToString(payload(999, "catalog.ru")))
    check(runCatching { verifyCatalog(corrupted.toString().toByteArray(), publicKey) }.isFailure)
    for (domains in listOf(emptyList(), listOf("UPPER.ru"), listOf("127.0.0.1"), listOf("host.internal"),
            listOf("*.bank.ru"), listOf("bank.ru."), listOf("https://bank.ru"), listOf("bank.ru", "bank.ru"))) {
        check(runCatching { verifyCatalog(sign(payload(11, *domains.toTypedArray()), pair), publicKey) }.isFailure)
    }
    check(runCatching { verifyCatalog(sign(payload(0, "bank.ru"), pair), publicKey) }.isFailure)
    check(runCatching { verifyCatalog(sign("{\"schema\":2,\"version\":12,\"domains\":[\"bank.ru\"]}".toByteArray(), pair), publicKey) }.isFailure)
    check(runCatching { verifyCatalog(sign(byteArrayOf(0xff.toByte()), pair), publicKey) }.isFailure)
    check(runCatching { ByteArray(9).inputStream().use { it.readCatalogBytes(8) } }.isFailure)

    val directory = Files.createTempDirectory("catalog-test-").toFile()
    try {
        val seed = "# Seed\napp.Bank  # card\nru.maps\n".toByteArray()
        val apps = HydraCatalogStore(directory, publicKey, seed, CatalogKind.APPS)
        check(apps.current().entries == listOf("app.Bank", "ru.maps"))
        val updated = sign(appPayload(5, "ru.maps", "com.other.project"), pair)
        check(apps.refresh(false, 5_000) { updated } == CatalogRefresh.UPDATED)
        check(apps.refresh(false, 6_000) { error("Repeated app download") } == CatalogRefresh.NOT_DUE)
        check(apps.refresh(false, 5_000 + 86_400_000L) { updated } == CatalogRefresh.UNCHANGED)
        check(runCatching { verifyCatalog(updated, publicKey) }.isFailure)
        for (invalid in listOf(base, sign(appPayload(4, "ru.maps"), pair),
            sign(appPayload(5, "ru.conflict"), pair), sign(appPayload(7, "fake.app"), KeyPairGenerator
                .getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()))) {
            check(runCatching { apps.refresh(true, 7_000) { invalid } }.isFailure)
        }
        for (bad in listOf("", "ru.*", "not a package", "com.android.systemui", "android.os",
                "io.github.iceliteyopta.hydra.vpn", "bad..name", "a." + "a".repeat(254))) {
            check(runCatching { verifyCatalog(sign(appPayload(6, bad), pair), publicKey, CatalogKind.APPS) }.isFailure)
        }
        check(runCatching { apps.refresh(true, 8_000) { throw IOException("offline") } }.isFailure)
        val resumed = HydraCatalogStore(directory, publicKey, seed, CatalogKind.APPS)
        check(resumed.current().entries == listOf("ru.maps", "com.other.project"))
        check(resumed.refresh(true, 9_000) { sign(appPayload(6, "ru.maps"), pair) } == CatalogRefresh.UPDATED)
        check(apps.current().entries == listOf("ru.maps"))
        println("App catalog seed, refresh, removals, isolation, bad signatures and offline behavior passed")
        testProcessLock(File(directory, "cross-process"), publicKey, base, pair)
        val store = HydraCatalogStore(directory, publicKey, base)
        val secondProcess = HydraCatalogStore(directory, publicKey, base)
        val v11 = sign(payload(11, "new.bank.ru"), pair)
        check(store.refresh(false, 1_000) { v11 } == CatalogRefresh.UPDATED)
        check(secondProcess.current().version == 11L)
        check(secondProcess.refresh(false, 2_000) { error("should skip") } == CatalogRefresh.NOT_DUE)
        check(secondProcess.refresh(true, 3_000) { sign(payload(11, "new.bank.ru"), pair) } == CatalogRefresh.UNCHANGED)
        for (invalid in listOf(base, sign(payload(11, "changed.ru"), pair), corrupted.toString().toByteArray())) {
            check(runCatching { store.refresh(true, 4_000) { invalid } }.isFailure)
            check(store.current().entries == listOf("new.bank.ru"))
        }
        check(runCatching { store.refresh(true, 5_000) { throw IOException("offline") } }.isFailure)
        check(store.refresh(false, 5_001) { error("should back off") } == CatalogRefresh.NOT_DUE)
        check(secondProcess.current().version == 11L)
        val enter = CountDownLatch(1)
        val release = CountDownLatch(1)
        val workers = Executors.newFixedThreadPool(2)
        try {
            val newer = workers.submit<CatalogRefresh> { store.refresh(true, 10_000) { enter.countDown(); release.await(); sign(payload(13, "later.ru"), pair) } }
            enter.await()
            check(secondProcess.current().version == 11L)
            val other = workers.submit<CatalogRefresh> { secondProcess.refresh(true, 10_001) { error("busy writer must not fetch") } }
            check(other.get(2, TimeUnit.SECONDS) == CatalogRefresh.IN_PROGRESS)
            release.countDown()
            check(newer.get() == CatalogRefresh.UPDATED)
        } finally { release.countDown(); workers.shutdownNow() }
        check(store.current().version == 13L)
        val upgradedApp = HydraCatalogStore(directory, publicKey, sign(payload(14, "bundled.ru"), pair))
        check(upgradedApp.current().version == 14L)
        check(runCatching { upgradedApp.refresh(true, 11_000) { v11 } }.isFailure)
        File(directory, "hydra-domain-catalog.json").writeText("broken")
        check(upgradedApp.current().entries == listOf("bundled.ru"))
        check(runCatching { store.refresh(true, 12_000) { v11 } }.isFailure)
        check(store.refresh(true, 12_001) { sign(payload(13, "later.ru"), pair) } == CatalogRefresh.UPDATED)
    } finally { directory.deleteRecursively() }
    if (args.isNotEmpty()) {
        require(args.size <= 2)
        val dir = File(args[0])
        val shipped = File(dir, "catalog-v1.json").readBytes()
        val key = File(dir, "catalog-public-key.der").readBytes()
        val sandbox = Files.createTempDirectory("published-catalog-").toFile()
        try {
            val realStore = HydraCatalogStore(sandbox, key, shipped)
            val seedApps = HydraCatalogStore(sandbox, key, File(dir, "apps.txt").readBytes(), CatalogKind.APPS)
            val vpnBytes = File(dir, "vpn-v1.json").readBytes()
            val vpn = HydraCatalogStore(sandbox, key, vpnBytes, CatalogKind.VPN)
            val services = vpn.current()
            check(services.entries.size > 10_000)
            for (host in listOf("youtube.ru", "music.youtube.com", "api.openai.com", "web.telegram.org",
                "chatgpt.com", "discord.com", "spotify.com", "claude.ai", "www.instagram.com")) check(services.matchesSuffix(host)) { host }
            for (host in listOf("habr.com", "assets.habr.com", "habrastorage.org", "shazoo.ru",
                "gosuslugi.ru", "ru", "openai.com.example", "notyoutube.ru")) check(!services.matchesSuffix(host)) { host }
            check(runCatching { verifyCatalog(vpnBytes, key, CatalogKind.DOMAINS) }.isFailure)
            check(runCatching { verifyCatalog(shipped, key, CatalogKind.VPN) }.isFailure)
            val rules = JSONObject(File(vpn.vpnRulePath()).readText()).getJSONArray("rules")
            check(rules.length() == 1 && rules.getJSONObject(0).getJSONArray("domain_suffix").length() == services.entries.size)
            println("Verified ${services.entries.size} signed VPN suffixes, exceptions, subdomains and independent rule file")
            check("ru.rzd.pass" in seedApps.current().entries)
            println("Checked ${seedApps.current().entries.size} bundled app IDs")
            val published = realStore.current()
            println("Verified bundled domain catalog ${published.version}, ${published.entries.size} hosts")
            args.getOrNull(1)?.let { remote ->
                val downloaded = File(remote).inputStream().use { it.readCatalogBytes() }
                val signed = verifyCatalog(downloaded, key)
                val result = realStore.refresh(true, System.currentTimeMillis()) { downloaded }
                check(result == CatalogRefresh.UNCHANGED || result == CatalogRefresh.UPDATED)
                val reopened = HydraCatalogStore(sandbox, key, shipped).current()
                check(reopened.version == signed.version && reopened.digest.contentEquals(signed.digest))
                println("Verified distribution catalog ${signed.version}, ${signed.entries.size} hosts; $result")
            }
        } finally { sandbox.deleteRecursively() }
    }
    println("Verified signature, schema, offline reads, rollback, atomic replacement and retry limits")
}
