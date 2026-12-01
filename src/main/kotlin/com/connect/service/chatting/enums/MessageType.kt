package com.connect.service.chatting.enums

enum class MessageType {
    CHAT,
    JOIN,
    LEAVE,
    INVITE, // 새로운 멤버를 초대할 때 쓸 메시지 타입
    KICK,   // 멤버를 강퇴할 때 쓸 메시지 타입
    LOCATION, // 위치 공유. content 에 {"lat":..,"lng":..} JSON 을 담는다
    // 실시간 위치 공유. content 에 {"lat","lng","at"(마지막 갱신 ms),"until"(끝나는 ms),"ended"} JSON.
    // 공유하는 동안 같은 메시지의 content 를 계속 고쳐 쓰고, 고칠 때마다 같은 id 로 방에 다시 뿌린다.
    LIVE_LOCATION,
}
