package com.connect.service.chatting.controller

import com.connect.service.chatting.dto.ChatMessageDto
import com.connect.service.chatting.entity.ChatMessages
import com.connect.service.chatting.enums.MessageType
import com.connect.service.chatting.repository.ChatMessageRepository
import com.connect.service.chatting.repository.RoomMembershipRepository
import com.connect.service.chatting.service.ChatMessageService
import com.connect.service.chatting.service.ChatNotifyService
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDateTime

/**
 * 채팅방 실시간 위치 공유.
 *
 * 채팅방 화면을 벗어나도 공유가 이어지도록 웹소켓이 아니라 REST 로 받는다.
 *  - 시작: LIVE_LOCATION 메시지를 하나 만들고 방에 뿌린다
 *  - 갱신/중지: 그 메시지의 content 를 고쳐 쓰고, 같은 id 로 /topic/chat/{roomId} 에 다시 뿌린다
 *    (앱은 같은 id 의 메시지를 새로 추가하지 않고 바꿔 끼운다)
 */
@RestController
@RequestMapping("/api/chat")
class LiveLocationController(
    private val messagingTemplate: SimpMessagingTemplate,
    private val chatMessageRepository: ChatMessageRepository,
    private val roomMembershipRepository: RoomMembershipRepository,
    private val chatMessageService: ChatMessageService,
    private val chatNotifyService: ChatNotifyService,
    private val json: ObjectMapper,
) {
    data class StartRequest(val sender: String = "", val lat: Double? = null, val lng: Double? = null, val minutes: Int? = null)
    data class UpdateRequest(val sender: String = "", val lat: Double? = null, val lng: Double? = null, val ended: Boolean? = null)
    data class LiveContent(val lat: Double = 0.0, val lng: Double = 0.0, val at: Long = 0, val until: Long = 0, val ended: Boolean = false)

    private fun validCoords(lat: Double?, lng: Double?) =
        lat != null && lng != null && lat in -90.0..90.0 && lng in -180.0..180.0

    @PostMapping("/rooms/{roomId}/live-location")
    fun start(@PathVariable roomId: String, @RequestBody req: StartRequest): ResponseEntity<Any> {
        val minutes = req.minutes ?: 0
        if (!validCoords(req.lat, req.lng) || minutes !in 1..MAX_MINUTES) {
            return ResponseEntity.badRequest().body(mapOf("error" to "좌표나 공유 시간이 올바르지 않습니다."))
        }
        if (!roomMembershipRepository.existsByIdUserIdAndIdRoomId(req.sender, roomId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf("error" to "이 방의 멤버가 아닙니다."))
        }
        val now = System.currentTimeMillis()
        val content = LiveContent(req.lat!!, req.lng!!, now, now + minutes * 60_000L)
        val saved = chatMessageRepository.save(
            ChatMessages(
                type = MessageType.LIVE_LOCATION,
                roomId = roomId,
                sender = req.sender,
                content = json.writeValueAsString(content),
                insertDts = LocalDateTime.now(),
            )
        )
        val dto = broadcast(saved)
        chatNotifyService.notifyMembers(dto)
        return ResponseEntity.ok(dto)
    }

    @PutMapping("/live-location/{messageId}")
    fun update(@PathVariable messageId: Long, @RequestBody req: UpdateRequest): ResponseEntity<Any> {
        val message = chatMessageRepository.findById(messageId).orElse(null)
            ?: return ResponseEntity.notFound().build()
        if (message.type != MessageType.LIVE_LOCATION || message.sender != req.sender) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf("error" to "내 실시간 위치 공유가 아닙니다."))
        }
        val current = try {
            json.readValue(message.content, LiveContent::class.java)
        } catch (e: Exception) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(mapOf("error" to "공유 정보가 깨졌습니다."))
        }
        val now = System.currentTimeMillis()
        // 이미 끝난(중지했거나 시간이 다 된) 공유는 더 고치지 않는다. 앱은 410 을 받으면 위치 추적을 멈춘다.
        if (current.ended || now > current.until) {
            return ResponseEntity.status(HttpStatus.GONE).body(mapOf("error" to "이미 끝난 공유입니다."))
        }
        val next = if (req.ended == true) {
            current.copy(at = now, ended = true)
        } else {
            if (!validCoords(req.lat, req.lng)) {
                return ResponseEntity.badRequest().body(mapOf("error" to "좌표가 올바르지 않습니다."))
            }
            current.copy(lat = req.lat!!, lng = req.lng!!, at = now)
        }
        val saved = chatMessageRepository.save(message.copy(content = json.writeValueAsString(next)))
        return ResponseEntity.ok(broadcast(saved))
    }

    private fun broadcast(entity: ChatMessages): ChatMessageDto {
        val dto = chatMessageService.withNames(
            ChatMessageDto(
                id = entity.id.toString(),
                type = entity.type,
                roomId = entity.roomId,
                sender = entity.sender,
                content = entity.content,
                insertDts = entity.insertDts,
            )
        )
        messagingTemplate.convertAndSend("/topic/chat/${entity.roomId}", dto)
        return dto
    }

    companion object {
        // 한 번에 공유할 수 있는 최대 시간 (분)
        const val MAX_MINUTES = 8 * 60
    }
}
