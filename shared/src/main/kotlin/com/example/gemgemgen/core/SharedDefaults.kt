// 역할: 안드로이드 앱과 PC 송신기가 함께 쓰는 기본 반복 횟수, Flow 이미지 개수, 수신·일반 모드 피어 기본 포트 등 공통 상수를 정의합니다.
package com.example.gemgemgen.core

object SharedDefaults {
    const val DEFAULT_REPEAT_COUNT = 10
    const val MIN_REPEAT_COUNT = 1
    const val MAX_REPEAT_COUNT = 999
    const val DEFAULT_FLOW_IMAGE_COUNT = 4
    val FLOW_IMAGE_COUNT_OPTIONS: List<Int> = listOf(1, 2, 3, 4)
    const val DEFAULT_RECEIVER_PORT = 18423
    const val DEFAULT_PC_WEB_PORT = 18424
    const val DEFAULT_NORMAL_PEER_PORT = 18425
}
