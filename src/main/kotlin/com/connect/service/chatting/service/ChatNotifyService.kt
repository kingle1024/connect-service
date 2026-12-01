package com.connect.service.chatting.service

import com.connect.service.chatting.dto.ChatMessageDto
import com.connect.service.chatting.enums.MessageType
import com.connect.service.chatting.repository.RoomMembershipRepository
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.stereotype.Service

/**
 * 방의 다른 멤버들에게 '새 메시지' 알림을 보낸다 (/topic/notify/{userId}).
 * 앱은 채팅방 밖에 있어도 이걸 받아 브라우저 알림을 띄운다.
 */
@Service
class ChatNotifyService(
    private val messagingTemplate: SimpMessagingTemplate,
    private val chatRoomService: ChatRoomService,
    private val roomMembershipRepository: RoomMembershipRepository,
) {
    fun notifyMembers(message: ChatMessageDto) {
        // 위치 메시지의 content 는 좌표 JSON 이라 알림에는 읽을 수 있는 문구를 싣는다
        val text = when (message.type) {
            MessageType.CHAT -> message.content
            MessageType.LOCATION -> "📍 위치를 공유했습니다."
            MessageType.LIVE_LOCATION -> "📍 실시간 위치 공유를 시작했습니다."
            else -> return
        }
        try {
            val room = chatRoomService.getRoom(message.roomId) ?: return
            val members = roomMembershipRepository.findByIdRoomId(message.roomId).map { it.id.userId }
            val payload = mapOf(
                "roomId" to message.roomId,
                "roomName" to room.roomName,
                "roomType" to room.roomType,
                "memberCount" to members.size,
                "messageId" to message.id,
                "sender" to message.sender,
                "senderName" to (message.senderName ?: message.sender),
                "content" to text,
            )
            members.filter { it != message.sender }.forEach { userId ->
                messagingTemplate.convertAndSend("/topic/notify/$userId", payload)
            }
        } catch (e: Exception) {
            println("새 메시지 알림 전송 실패 - 방: ${message.roomId}, ${e.message}")
        }
    }
}
