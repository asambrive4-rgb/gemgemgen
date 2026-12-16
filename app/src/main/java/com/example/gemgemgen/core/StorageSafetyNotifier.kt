// 역할: 저장소 읽기 오류, 덮어쓰기 차단, 백업 자동 복구, 쓰기 실패 등 데이터 안전 이벤트를 UI(스낵바)로 전달하는 경량 알림 채널입니다.
package com.example.gemgemgen.core

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

enum class StorageSafetySeverity {
    INFO,
    WARNING
}

data class StorageSafetyEvent(
    val storeName: String,
    val message: String,
    val severity: StorageSafetySeverity = StorageSafetySeverity.WARNING
)

class StorageSafetyNotifier {
    private val _events = MutableSharedFlow<StorageSafetyEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<StorageSafetyEvent> = _events.asSharedFlow()

    fun notify(
        storeName: String,
        message: String,
        severity: StorageSafetySeverity = StorageSafetySeverity.WARNING
    ) {
        _events.tryEmit(
            StorageSafetyEvent(
                storeName = storeName,
                message = message,
                severity = severity
            )
        )
    }
}
