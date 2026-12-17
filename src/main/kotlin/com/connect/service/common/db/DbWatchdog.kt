package com.connect.service.common.db

import jakarta.annotation.PreDestroy
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import kotlin.system.exitProcess

private val log = KotlinLogging.logger {}

/**
 * DB 에 일정 시간 계속 접속하지 못하면 프로세스를 끝내 컨테이너가 새로 뜨게 한다.
 *
 * 2026-12-17 운영에서 앱이 DB 주소에 Connect timed out 으로 10시간 동안 붙지 못했는데,
 * 프로세스는 살아 있어(다른 경로는 정상 응답) 아무도 재시작하지 않았다. 모집 목록이 통째로 비어 보였고
 * 재배포로 새로 띄우자 바로 붙었다. 같은 상황이면 사람이 손대기 전에 스스로 다시 뜨도록 한다.
 *
 * 검사는 [check] 를 [checkTimeout] 안에 끝내지 못하거나 예외가 나면 실패로 본다.
 * 첫 실패부터 [failAfter] 가 지나도록 한 번도 성공하지 못하면 [onGiveUp] 을 부른다. 한 번이라도 성공하면 다시 센다.
 */
class DbWatchdog(
    private val check: () -> Boolean,
    private val checkTimeout: Duration,
    private val failAfter: Duration,
    private val clock: Clock,
    private val onGiveUp: () -> Unit,
) {
    private val checker = Executors.newSingleThreadExecutor { r -> Thread(r, "db-watchdog-check").apply { isDaemon = true } }

    @Volatile
    private var firstFailureAt: Instant? = null

    @Volatile
    private var gaveUp = false

    /** 한 번 검사한다. 포기했으면 true. */
    fun tick(): Boolean {
        if (gaveUp) return true
        if (runCheck()) {
            if (firstFailureAt != null) {
                log.info { "DB 접속 복구됨 (처음 실패: $firstFailureAt)" }
            }
            firstFailureAt = null
            return false
        }
        val now = clock.instant()
        val since = firstFailureAt ?: now.also { firstFailureAt = it }
        val down = Duration.between(since, now)
        if (down >= failAfter) {
            log.error { "DB 에 ${down.seconds}초째 접속하지 못해 프로세스를 종료한다 (컨테이너 재시작으로 복구 시도)" }
            gaveUp = true
            onGiveUp()
            return true
        }
        log.warn { "DB 접속 검사 실패 (${down.seconds}초째, ${failAfter.seconds}초 지나면 재시작)" }
        return false
    }

    private fun runCheck(): Boolean {
        val future = checker.submit<Boolean> { check() }
        return try {
            future.get(checkTimeout.toMillis(), TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            future.cancel(true)
            log.warn { "DB 접속 검사 오류: ${e.cause?.message ?: e.message ?: e.javaClass.simpleName}" }
            false
        }
    }

    fun close() {
        checker.shutdownNow()
    }
}

@Component
class DbWatchdogRunner(
    private val dataSource: DataSource,
    @Value("\${app.db-watchdog.enabled:true}") private val enabled: Boolean,
    @Value("\${app.db-watchdog.interval-seconds:30}") private val intervalSeconds: Long,
    @Value("\${app.db-watchdog.fail-after-seconds:180}") private val failAfterSeconds: Long,
) {
    private var scheduler: ScheduledExecutorService? = null
    private var watchdog: DbWatchdog? = null

    @EventListener(ApplicationReadyEvent::class)
    fun start() {
        if (!enabled) {
            log.info { "DB 감시 꺼짐 (app.db-watchdog.enabled=false)" }
            return
        }
        val dog = DbWatchdog(
            check = { dataSource.connection.use { it.isValid(5) } },
            checkTimeout = Duration.ofSeconds(15),
            failAfter = Duration.ofSeconds(failAfterSeconds),
            clock = Clock.systemUTC(),
            onGiveUp = ::exitForRestart,
        )
        watchdog = dog
        scheduler = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "db-watchdog").apply { isDaemon = true } }
            .also { it.scheduleWithFixedDelay({ runCatching { dog.tick() } }, intervalSeconds, intervalSeconds, TimeUnit.SECONDS) }
        log.info { "DB 감시 시작: ${intervalSeconds}초마다 검사, ${failAfterSeconds}초 연속 실패하면 재시작" }
    }

    private fun exitForRestart() {
        // 종료 훅(커넥션 풀 닫기 등)이 끊긴 DB 때문에 멈춰도 30초 뒤에는 무조건 끝낸다
        Thread {
            Thread.sleep(30_000)
            Runtime.getRuntime().halt(1)
        }.apply { isDaemon = true; name = "db-watchdog-halt" }.start()
        exitProcess(1)
    }

    @PreDestroy
    fun stop() {
        scheduler?.shutdownNow()
        watchdog?.close()
    }
}
