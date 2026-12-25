// 역할: Gemini, Google 앱, 차단 오버레이, Android 설정의 접근성 노드 리소스 식별자 레지스트리의 무결성 및 기본 ID 구성을 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.automation.android.ForceStopNodeLabels
import com.example.gemgemgen.automation.android.GeminiAccountSwitchNodeLabels
import com.example.gemgemgen.automation.android.GeminiNodeDescriptors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiNodeDescriptorsTest {

    @Test
    fun inputDescriptors_containExpectedDefaultIds() {
        val inputIds = GeminiNodeDescriptors.Input.DEFAULT_INPUT_VIEW_IDS
        assertEquals(
            listOf(
                "com.google.android.googlequicksearchbox:id/assistant_robin_input_collapsed_text_half_sheet",
                "com.google.android.googlequicksearchbox:id/assistant_robin_chat_input_text"
            ),
            inputIds
        )

        assertEquals(
            "com.google.android.googlequicksearchbox:id/assistant_robin_input_collapsed_action_bar",
            GeminiNodeDescriptors.Input.INPUT_COLLAPSED_ACTION_BAR
        )
        assertEquals(
            "com.google.android.googlequicksearchbox:id/assistant_robin_chat_input_container",
            GeminiNodeDescriptors.Input.CHAT_INPUT_CONTAINER
        )
        assertEquals(
            listOf(
                GeminiNodeDescriptors.Input.INPUT_COLLAPSED_ACTION_BAR,
                GeminiNodeDescriptors.Input.CHAT_INPUT_CONTAINER
            ),
            GeminiNodeDescriptors.Input.DEFAULT_INPUT_BAR_CONTAINER_IDS
        )
        assertEquals(
            "com.google.android.googlequicksearchbox:id/gemini_chat_input_chat_mode_toggle",
            GeminiNodeDescriptors.Input.CHAT_MODE_TOGGLE
        )
        assertEquals(
            listOf(GeminiNodeDescriptors.Input.CHAT_MODE_TOGGLE),
            GeminiNodeDescriptors.Input.CHAT_MODE_TOGGLE_IDS
        )
    }

    @Test
    fun zeroStateDescriptors_containExpectedDefaultIds() {
        assertEquals(
            "com.google.android.googlequicksearchbox:id/assistant_zero_state_container",
            GeminiNodeDescriptors.ZeroState.ZERO_STATE_CONTAINER
        )
        assertEquals(
            "com.google.android.googlequicksearchbox:id/assistant_robin_zero_state_content_sheet",
            GeminiNodeDescriptors.ZeroState.ZERO_STATE_CONTENT_SHEET
        )
        assertEquals(
            "com.google.android.googlequicksearchbox:id/assistant_robin_zero_state_input_frame_layout",
            GeminiNodeDescriptors.ZeroState.ZERO_STATE_INPUT_FRAME
        )
        assertEquals(
            listOf(
                GeminiNodeDescriptors.ZeroState.ZERO_STATE_CONTAINER,
                GeminiNodeDescriptors.ZeroState.ZERO_STATE_CONTENT_SHEET,
                GeminiNodeDescriptors.ZeroState.ZERO_STATE_INPUT_FRAME
            ),
            GeminiNodeDescriptors.ZeroState.DEFAULT_ZERO_STATE_CONTAINER_IDS
        )
    }

    @Test
    fun sendDescriptors_containExpectedDefaultIds() {
        val sendIds = GeminiNodeDescriptors.Send.DEFAULT_SEND_VIEW_IDS
        assertTrue(sendIds.contains("com.google.android.googlequicksearchbox:id/assistant_robin_input_send_button"))
        assertTrue(sendIds.contains("com.google.android.googlequicksearchbox:id/assistant_robin_chat_input_send_button"))
        assertEquals(2, sendIds.size)

        assertEquals(
            "com.google.android.googlequicksearchbox:id/assistant_robin_input_send_button_compose",
            GeminiNodeDescriptors.Send.INPUT_SEND_BUTTON_COMPOSE
        )
        assertEquals(
            "com.google.android.googlequicksearchbox:id/assistant_robin_stop_icon_button_compose",
            GeminiNodeDescriptors.Send.STOP_ICON_BUTTON_COMPOSE
        )
        assertEquals(
            listOf(GeminiNodeDescriptors.Send.INPUT_SEND_BUTTON_COMPOSE),
            GeminiNodeDescriptors.Send.DEFAULT_COMPOSE_SEND_CONTAINER_IDS
        )
        assertEquals(
            "com.google.android.googlequicksearchbox:id/assistant_robin_input_voice_chat_button_compose",
            GeminiNodeDescriptors.Send.VOICE_CHAT_BUTTON_COMPOSE
        )
        assertEquals(
            "com.google.android.googlequicksearchbox:id/assistant_robin_input_button_container",
            GeminiNodeDescriptors.Send.INPUT_BUTTON_CONTAINER
        )
        assertEquals(
            "com.google.android.googlequicksearchbox:id/assistant_robin_input_combined_buttons",
            GeminiNodeDescriptors.Send.INPUT_COMBINED_BUTTONS
        )
        assertEquals(
            listOf(
                GeminiNodeDescriptors.Send.INPUT_BUTTON_CONTAINER,
                GeminiNodeDescriptors.Send.INPUT_COMBINED_BUTTONS
            ),
            GeminiNodeDescriptors.Send.DEFAULT_SEND_SLOT_CONTAINER_IDS
        )
        assertEquals(
            listOf(GeminiNodeDescriptors.Send.STOP_ICON_BUTTON_COMPOSE),
            GeminiNodeDescriptors.Send.DEFAULT_STOP_CONTAINER_IDS
        )
        assertEquals(
            listOf(GeminiNodeDescriptors.Send.VOICE_CHAT_BUTTON_COMPOSE),
            GeminiNodeDescriptors.Send.DEFAULT_VOICE_CONTAINER_IDS
        )
    }

    @Test
    fun accountSwitchDescriptors_containExpectedDefaultIds() {
        val toolbarIds = GeminiNodeDescriptors.AccountSwitch.DEFAULT_TOOLBAR_IDS
        assertTrue(toolbarIds.contains("com.google.android.googlequicksearchbox:id/assistant_robin_chat_compose_toolbar"))
        assertTrue(toolbarIds.contains("com.google.android.googlequicksearchbox:id/assistant_robin_chat_header_container"))

        val drawerIds = GeminiNodeDescriptors.AccountSwitch.DEFAULT_SIDEBAR_DRAWER_CONTAINER_IDS
        assertTrue(drawerIds.contains("com.google.android.googlequicksearchbox:id/assistant_robin_side_nav_host_drawer_container"))

        val threadIds = GeminiNodeDescriptors.AccountSwitch.DEFAULT_SIDEBAR_THREAD_ITEM_IDS
        assertTrue(threadIds.contains("thread_item"))

        val profileIds = GeminiNodeDescriptors.AccountSwitch.DEFAULT_PROFILE_BUTTON_IDS
        assertTrue(profileIds.contains("com.google.android.googlequicksearchbox:id/og_apd_internal_image_view"))
        assertTrue(profileIds.contains("com.google.android.googlequicksearchbox:id/og_apd_ring_view"))
        assertTrue(profileIds.contains("com.google.android.googlequicksearchbox:id/account_particle_disc"))

        val bentoContainerIds = GeminiNodeDescriptors.AccountSwitch.DEFAULT_BENTO_MENU_CONTAINER_IDS
        assertTrue(bentoContainerIds.contains("com.google.android.googlequicksearchbox:id/og_bento_menu_content_container"))
        assertTrue(bentoContainerIds.contains("com.google.android.googlequicksearchbox:id/og_bento_container"))

        val headerContainerIds = GeminiNodeDescriptors.AccountSwitch.DEFAULT_ACCOUNT_HEADER_CONTAINER_IDS
        assertTrue(headerContainerIds.contains("com.google.android.googlequicksearchbox:id/og_bento_account_management_header_container"))
        assertTrue(headerContainerIds.contains("com.google.android.googlequicksearchbox:id/og_compact_header"))
        assertTrue(headerContainerIds.contains("com.google.android.googlequicksearchbox:id/og_bento_header_card_root"))

        val chevronIds = GeminiNodeDescriptors.AccountSwitch.DEFAULT_ACCOUNT_HEADER_CHEVRON_IDS
        assertTrue(chevronIds.contains("com.google.android.googlequicksearchbox:id/og_compact_header_chevron_background"))
        assertTrue(chevronIds.contains("com.google.android.googlequicksearchbox:id/og_collapsed_chevron"))

        val availableRowIds = GeminiNodeDescriptors.AccountSwitch.DEFAULT_AVAILABLE_ACCOUNT_ROW_IDS
        assertTrue(availableRowIds.contains("com.google.android.googlequicksearchbox:id/og_bento_available_account_root"))

        val headerTextContainerIds = GeminiNodeDescriptors.AccountSwitch.DEFAULT_COMPACT_HEADER_TEXT_CONTAINER_IDS
        assertTrue(headerTextContainerIds.contains("com.google.android.googlequicksearchbox:id/og_compact_header_text_container"))
    }

    @Test
    fun overlayDescriptors_containExpectedDefaultIds() {
        assertEquals(
            "com.google.android.googlequicksearchbox:id/assistant_robin_zero_state_server_driven_discovery_card_main_scroll_view",
            GeminiNodeDescriptors.Overlay.DISCOVERY_CARD_MAIN_SCROLL_VIEW
        )
        assertEquals(
            "com.google.android.googlequicksearchbox:id/assistant_robin_zero_state_server_driven_discovery_card_bottom_buttons_container",
            GeminiNodeDescriptors.Overlay.DISCOVERY_CARD_BOTTOM_BUTTONS
        )
        assertEquals(
            "com.google.android.googlequicksearchbox:id/assistant_robin_zero_state_server_driven_discovery_card_primary_button",
            GeminiNodeDescriptors.Overlay.DISCOVERY_CARD_PRIMARY_BUTTON
        )
        assertEquals(
            "com.google.android.googlequicksearchbox:id/assistant_robin_zero_state_server_driven_discovery_card_secondary_button",
            GeminiNodeDescriptors.Overlay.DISCOVERY_CARD_SECONDARY_BUTTON
        )
        assertEquals(
            "com.google.android.googlequicksearchbox:id/assistant_robin_onboarding_root_layout",
            GeminiNodeDescriptors.Overlay.ONBOARDING_ROOT_LAYOUT
        )
        assertEquals(
            "com.google.android.googlequicksearchbox:id/assistant_robin_onboarding_screen_content_footer_button_bar",
            GeminiNodeDescriptors.Overlay.ONBOARDING_FOOTER_BUTTON_BAR
        )
        assertTrue(GeminiNodeDescriptors.Overlay.DISCOVERY_CARD_CONTAINER_IDS.contains(GeminiNodeDescriptors.Overlay.DISCOVERY_CARD_MAIN_SCROLL_VIEW))
        assertTrue(GeminiNodeDescriptors.Overlay.DISCOVERY_CARD_CONTAINER_IDS.contains(GeminiNodeDescriptors.Overlay.DISCOVERY_CARD_BOTTOM_BUTTONS))
        assertEquals(listOf(GeminiNodeDescriptors.Overlay.DISCOVERY_CARD_PRIMARY_BUTTON), GeminiNodeDescriptors.Overlay.DISCOVERY_CARD_PRIMARY_BUTTON_IDS)
        assertEquals(listOf(GeminiNodeDescriptors.Overlay.DISCOVERY_CARD_SECONDARY_BUTTON), GeminiNodeDescriptors.Overlay.DISCOVERY_CARD_SECONDARY_BUTTON_IDS)
        assertEquals(listOf(GeminiNodeDescriptors.Overlay.ONBOARDING_ROOT_LAYOUT), GeminiNodeDescriptors.Overlay.ONBOARDING_CONTAINER_IDS)
        assertEquals(listOf(GeminiNodeDescriptors.Overlay.ONBOARDING_FOOTER_BUTTON_BAR), GeminiNodeDescriptors.Overlay.ONBOARDING_FOOTER_CONTAINER_IDS)
    }

    @Test
    fun forceStopDescriptors_containExpectedDefaultIds() {
        val forceStopIds = GeminiNodeDescriptors.ForceStop.DEFAULT_FORCE_STOP_BUTTON_IDS
        assertTrue(forceStopIds.contains("com.android.settings:id/forcestop_button"))
        assertTrue(forceStopIds.contains("com.android.settings:id/button2_negative"))
        assertTrue(forceStopIds.contains("com.android.settings:id/force_stop_button"))
        assertTrue(forceStopIds.contains("com.android.settings:id/right_button"))

        val confirmIds = GeminiNodeDescriptors.ForceStop.DEFAULT_CONFIRM_DIALOG_BUTTON_IDS
        assertTrue(confirmIds.contains("android:id/button1"))
        assertFalse(confirmIds.contains("com.android.settings:id/button1"))

        assertEquals("android:id/button2", GeminiNodeDescriptors.ForceStop.ANDROID_BUTTON2_CANCEL)

        val actionBarIds = GeminiNodeDescriptors.ForceStop.APP_INFO_ACTION_BAR_CONTAINER_IDS
        assertTrue(actionBarIds.contains("com.android.settings:id/bottom_bar"))
        assertTrue(actionBarIds.contains("com.android.settings:id/button_bar"))

        val dialogSuffixes = GeminiNodeDescriptors.ForceStop.ALERT_DIALOG_CONTAINER_ID_SUFFIXES
        assertTrue(dialogSuffixes.contains(":id/buttonPanel"))
        assertTrue(dialogSuffixes.contains(":id/parentPanel"))
    }

    @Test
    fun nodeLabels_defaultValuesDelegateToGeminiNodeDescriptors() {
        val accountLabels = GeminiAccountSwitchNodeLabels()
        assertEquals(GeminiNodeDescriptors.AccountSwitch.DEFAULT_TOOLBAR_IDS, accountLabels.toolbarViewIds)
        assertEquals(GeminiNodeDescriptors.AccountSwitch.DEFAULT_PROFILE_BUTTON_IDS, accountLabels.profileButtonViewIds)
        assertEquals(GeminiNodeDescriptors.AccountSwitch.DEFAULT_BENTO_MENU_CONTAINER_IDS, accountLabels.bentoMenuContainerIds)
        assertEquals(GeminiNodeDescriptors.AccountSwitch.DEFAULT_ACCOUNT_HEADER_CONTAINER_IDS, accountLabels.accountHeaderContainerIds)

        val forceStopLabels = ForceStopNodeLabels()
        assertEquals(GeminiNodeDescriptors.ForceStop.DEFAULT_FORCE_STOP_BUTTON_IDS, forceStopLabels.forceStopButtonIds)
        assertEquals(GeminiNodeDescriptors.ForceStop.DEFAULT_CONFIRM_DIALOG_BUTTON_IDS, forceStopLabels.confirmDialogButtonIds)
    }
}
