package com.snc.backoffice

import backoffice.crypto.password.PasswordHasher
import backoffice.server.Browser
import backoffice.server.TestKeys
import backoffice.server.account.Accounts
import backoffice.server.attachment.FileScanner
import backoffice.server.auth.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** 검사기 — [hold] 가 열려 있는 동안 검사를 붙잡는다. 부른 횟수를 센다 */
@TestConfiguration(proxyBeanMethods = false)
class HeldScanner {
    @Volatile var hold: CountDownLatch? = null

    @Volatile var entered = CountDownLatch(0)
    val calls = AtomicInteger()

    @Bean
    fun fileScanner() =
        FileScanner {
            calls.incrementAndGet()
            entered.countDown()
            hold?.await(HOLD_SECONDS, TimeUnit.SECONDS)
            true
        }

    companion object {
        const val HOLD_SECONDS = 20L
    }
}

/**
 * 첨부 검사는 DB 트랜잭션 밖에서 한다 — 검사하는 동안 쓰기 잠금(BEGIN IMMEDIATE)을 쥐지 않는다 (docs/21. 파일 저장.md §5-13, 보안 점검 F7).
 * 같은 종류의 검사는 차례를 기다리므로 다른 사람의 동시 업로드도 성공한다 (사용자 결정, 2026-12-21)
 */
@SpringBootTest(classes = [Application::class, HeldScanner::class], webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class UploadOutsideTxTest {
    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun props(r: DynamicPropertyRegistry) {
            TestKeys.register(r, Files.createTempDirectory("upload-tx-db").resolve("t.db"))
        }

        const val PW = "Test!2026aa"

        /** busy_timeout(5초)보다 확실히 짧게 — 잠금을 기다렸다면 넘는다 */
        const val QUICK_MS = 3_000L
    }

    @LocalServerPort var port = 0

    @Autowired lateinit var accounts: Accounts

    @Autowired lateinit var hasher: PasswordHasher

    @Autowired lateinit var scanner: HeldScanner

    @BeforeEach
    fun reset() {
        scanner.hold = null
        scanner.entered = CountDownLatch(0)
        scanner.calls.set(0)
    }

    private fun who(
        id: String,
        role: Role,
        tempHours: Int? = null,
    ) = Browser(port).also {
        if (accounts.find(id) == null) accounts.insert(id, hasher.hash(PW), role, "E-$id", "직원", "D1", "t", tempHours)
        assertEquals(200, it.login(id, PW).status)
    }

    private fun pdf(mark: String) =
        (
            "%PDF-1.4\n1 0 obj\n<< /Type /Catalog /Pages 9999 0 R /Title ($mark) >>\nendobj\n" +
                "9999 0 obj\n<< /Type /Pages /Kids [] /Count 0 >>\nendobj\ntrailer\n<< /Root 1 0 R >>\n%%EOF\n"
        ).toByteArray()

    private fun notice(owner: Browser): String {
        val r = owner.post("/api/board/create", mapOf("title" to "공지", "content" to """{"type":"doc","content":[{"type":"paragraph","content":[{"type":"text","text":"내용"}]}]}"""))
        assertEquals(200, r.status, r.toString())
        return r.body["number"].asString()
    }

    @Test
    fun `검사기가 붙잡혀 있어도 다른 계정의 쓰기 요청은 바로 끝난다`() {
        val a = who("txhold01", Role.OWNER)
        val b = who("txhold02", Role.OWNER)
        val number = notice(a)
        val hold = CountDownLatch(1)
        scanner.hold = hold
        scanner.entered = CountDownLatch(1)
        val upload = CompletableFuture.supplyAsync { a.upload("/api/board/attachment/upload", number, "a.pdf", pdf("A")) }
        try {
            assertTrue(scanner.entered.await(10, TimeUnit.SECONDS), "검사기가 불리지 않았다")
            val started = System.nanoTime()
            notice(b)
            val ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertTrue(ms < QUICK_MS, "쓰기 요청이 ${ms}ms 걸렸다 — 검사 중에 DB 쓰기 잠금을 쥐고 있다")
            // 로그인도 쓰기다 (세션 · 마지막 로그인 시각)
            assertEquals(200, Browser(port).login("txhold02", PW).status)
        } finally {
            hold.countDown()
        }
        val r = upload.get(30, TimeUnit.SECONDS)
        assertEquals(200, r.status, r.toString())
        assertEquals("CLEAN", r.body["scan"].asString())
    }

    @Test
    fun `두 계정이 동시에 PDF 를 올려도 둘 다 200`() {
        val a = who("txpdf001", Role.OWNER)
        val b = who("txpdf002", Role.OWNER)
        val number = notice(a)
        // PDF 검사 자리(한 번에 하나)를 두고 겨루게 여러 번 동시에 보낸다 — 전에는 겹친 쪽이 바로 503 UPLOAD_BUSY 였다
        repeat(3) { round ->
            val barrier = CyclicBarrier(2)
            val runs =
                listOf(a, b).mapIndexed { i, who ->
                    CompletableFuture.supplyAsync {
                        barrier.await(10, TimeUnit.SECONDS)
                        who.upload("/api/board/attachment/upload", number, "r$round-$i.pdf", pdf("R$round-$i"))
                    }
                }
            runs.forEach {
                val r = it.get(60, TimeUnit.SECONDS)
                assertEquals(200, r.status, r.toString())
            }
        }
        // 검사기를 붙잡아 두 업로드가 동시에 검사 단계에 있게 한다 — 트랜잭션 안이었다면 한쪽이 쓰기 잠금을 기다린다
        val hold = CountDownLatch(1)
        scanner.hold = hold
        scanner.entered = CountDownLatch(2)
        val runs =
            listOf(a, b).mapIndexed { i, who ->
                CompletableFuture.supplyAsync { who.upload("/api/board/attachment/upload", number, "h$i.pdf", pdf("H$i")) }
            }
        try {
            assertTrue(scanner.entered.await(10, TimeUnit.SECONDS), "두 업로드가 동시에 검사 단계에 있지 않았다")
        } finally {
            hold.countDown()
        }
        runs.forEach {
            val r = it.get(30, TimeUnit.SECONDS)
            assertEquals(200, r.status, r.toString())
        }
    }

    @Test
    fun `임시 비밀번호 OWNER 의 업로드는 검사기를 부르지 않고 403 PASSWORD_CHANGE_REQUIRED`() {
        val number = notice(who("txtemp01", Role.OWNER))
        val temp = who("txtemp02", Role.OWNER, tempHours = 24)
        val r = temp.upload("/api/board/attachment/upload", number, "a.pdf", pdf("T"))
        assertEquals(403, r.status, r.toString())
        assertEquals("PASSWORD_CHANGE_REQUIRED", r.code())
        assertEquals(0, scanner.calls.get())
    }
}
