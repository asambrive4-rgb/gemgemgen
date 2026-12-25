// 역할: 상시 관찰 스트림이 수신한 상태 업데이트를 현재 송신 UI 상태에 반영할지 판별하는 순수 정책입니다.
package com.example.gemgemgen.remote.domain

import com.example.gemgemgen.automation.domain.AutomationRunState
import com.example.gemgemgen.automation.domain.isTerminal
import com.example.gemgemgen.remote.protocol.RemoteProtocolMessage

object RemoteObservedStatePolicy {
    /**
     * 상시 관찰 스트림이 수신한 상태를 현재 UI 상태에 반영할지 판별합니다.
     * - Idle 스냅샷은 현재 실행 중(Running)일 때만 반영해 기존 완료/중지/실패 표시를 보호합니다.
     * - 종료 상태(Success/Stopped/Failure)는 실행 중이거나 요청 ID가 일치할 때만 반영해
     *   유휴 상태에서 새로 붙은 송신기에 오래된 최근 종료 스냅샷이 덮어씌워지는 현상을 막습니다.
     */
    fun shouldApply(
        currentState: AutomationRunState,
        observedRequestId: String?,
        update: RemoteProtocolMessage.StateUpdate
    ): Boolean {
        return when {
            update.state is AutomationRunState.Idle -> currentState is AutomationRunState.Running
            update.state.isTerminal() -> {
                currentState is AutomationRunState.Running ||
                    update.requestId.isBlank() ||
                    (observedRequestId != null && update.requestId == observedRequestId)
            }
            else -> true
        }
    }
}
