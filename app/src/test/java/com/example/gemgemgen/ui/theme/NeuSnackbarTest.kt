package com.example.gemgemgen.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NeuSnackbarTest {

    @Test
    fun resolveNeuSnackbarTone_classifiesErrorMessages() {
        assertEquals(NeuSnackbarTone.ERROR, resolveNeuSnackbarTone("상용구 저장에 실패했습니다."))
        assertEquals(NeuSnackbarTone.ERROR, resolveNeuSnackbarTone("Wi-Fi에 연결되어 있지 않습니다."))
        assertEquals(NeuSnackbarTone.ERROR, resolveNeuSnackbarTone("예약 생성할 계정을 찾지 못했습니다."))
        assertEquals(NeuSnackbarTone.ERROR, resolveNeuSnackbarTone("수신 기기 전환 실패: 타임아웃"))
    }

    @Test
    fun resolveNeuSnackbarTone_classifiesWarningMessages() {
        assertEquals(NeuSnackbarTone.WARNING, resolveNeuSnackbarTone("클립보드가 비어 있습니다."))
        assertEquals(NeuSnackbarTone.WARNING, resolveNeuSnackbarTone("프롬프트가 비어 있어 예약을 취소했습니다."))
        assertEquals(NeuSnackbarTone.WARNING, resolveNeuSnackbarTone("먼저 계정을 선택해 주세요."))
    }

    @Test
    fun resolveNeuSnackbarTone_classifiesSuccessMessages() {
        assertEquals(NeuSnackbarTone.SUCCESS, resolveNeuSnackbarTone("프롬프트를 복사했습니다."))
        assertEquals(NeuSnackbarTone.SUCCESS, resolveNeuSnackbarTone("S25 FE 연결됨"))
        assertEquals(NeuSnackbarTone.SUCCESS, resolveNeuSnackbarTone("임시 저장된 프롬프트를 복원했습니다."))
    }

    @Test
    fun resolveNeuSnackbarTone_fallsBackToInfoForNeutralMessages() {
        assertEquals(NeuSnackbarTone.INFO, resolveNeuSnackbarTone("현재 계정을 확인해 주세요."))
        assertEquals(NeuSnackbarTone.INFO, resolveNeuSnackbarTone(""))
    }

    @Test
    fun hostState_showAndDismissUpdatesCurrentMessage() {
        val state = NeuSnackbarHostState()
        assertNull(state.currentMessage)

        state.show(id = 1L, message = "프롬프트를 복사했습니다.")
        assertEquals(1L, state.currentMessage?.id)
        assertEquals("프롬프트를 복사했습니다.", state.currentMessage?.message)
        assertEquals(NeuSnackbarTone.SUCCESS, state.currentMessage?.tone)

        state.show(id = 2L, message = "커스텀 알림", tone = NeuSnackbarTone.WARNING)
        assertEquals(2L, state.currentMessage?.id)
        assertEquals(NeuSnackbarTone.WARNING, state.currentMessage?.tone)

        state.dismiss()
        assertNull(state.currentMessage)
    }
}
