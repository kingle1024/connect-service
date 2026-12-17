package com.connect.service.common.warm

import jakarta.annotation.PreDestroy
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Component
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * 서버가 오래 요청을 받지 않으면 잠들어 첫 요청이 느려진다. 그래서 서버가 자기 공개 주소로 주기적으로 요청을 보낸다.
 *
 * - 공개 주소(호스팅의 입구)를 거쳐야 바깥에서 들어온 요청으로 쳐진다. localhost 로 부르면 소용없다.
 * - 로그에 남지 않게 한다: 이 요청은 DB 를 건드리지 않아 SQL 로그가 없고, 운영 로그 레벨(INFO)에서는
 *   요청 자체도 찍히지 않는다. 핑 결과도 일부러 로그로 남기지 않는다.
 * - 간격: CloudType 은 잠드는 기준을 문서에 밝히지 않는다. 다른 무료 호스팅은 보통 15분~1시간 무응답이면 재우므로
 *   가장 짧은 축(15분)의 1/3 인 5분으로 둔다. APP_KEEP_WARM_INTERVAL_SECONDS 로 바꿀 수 있다.
 */
@RestController
class PingController {
    @GetMapping("/api/public/ping")
    fun ping(): ResponseEntity<Void> = ResponseEntity.noContent().build()
}

@Component
class KeepWarmPinger(
    @Value("\${app.keep-warm.enabled:true}") private val enabled: Boolean,
    @Value("\${app.keep-warm.url:}") private val baseUrl: String,
    @Value("\${app.keep-warm.interval-seconds:300}") private val intervalSeconds: Long,
) {
    private var scheduler: ScheduledExecutorService? = null
    private val client: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()

    @EventListener(ApplicationReadyEvent::class)
    fun start() {
        if (!enabled || baseUrl.isBlank()) return
        val request = HttpRequest.newBuilder(URI.create(baseUrl.trimEnd('/') + "/api/public/ping"))
            .timeout(Duration.ofSeconds(20))
            .header("User-Agent", "connect-keep-warm")
            .GET()
            .build()
        scheduler = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "keep-warm").apply { isDaemon = true } }
            .also {
                it.scheduleWithFixedDelay(
                    { runCatching { client.send(request, HttpResponse.BodyHandlers.discarding()) } },
                    intervalSeconds, intervalSeconds, TimeUnit.SECONDS,
                )
            }
    }

    @PreDestroy
    fun stop() {
        scheduler?.shutdownNow()
    }
}
