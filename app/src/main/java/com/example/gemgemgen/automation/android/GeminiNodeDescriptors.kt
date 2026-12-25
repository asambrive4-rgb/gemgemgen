// 역할: Gemini, Google 앱, Android 시스템 설정의 접근성 View ID 및 리소스 식별자를 단일 레지스트리로 통합 관리합니다.
package com.example.gemgemgen.automation.android

internal object GeminiNodeDescriptors {

    /**
     * Gemini / Google 앱의 텍스트 입력창 관련 리소스 ID
     */
    object Input {
        const val CHAT_INPUT_TEXT = "com.google.android.googlequicksearchbox:id/assistant_robin_chat_input_text"
        const val COLLAPSED_INPUT_HALF_SHEET = "com.google.android.googlequicksearchbox:id/assistant_robin_input_collapsed_text_half_sheet"
        const val INPUT_COLLAPSED_ACTION_BAR = "com.google.android.googlequicksearchbox:id/assistant_robin_input_collapsed_action_bar"
        const val CHAT_INPUT_CONTAINER = "com.google.android.googlequicksearchbox:id/assistant_robin_chat_input_container"
        const val CHAT_MODE_TOGGLE = "com.google.android.googlequicksearchbox:id/gemini_chat_input_chat_mode_toggle"

        val DEFAULT_INPUT_VIEW_IDS: List<String> = listOf(
            COLLAPSED_INPUT_HALF_SHEET,
            CHAT_INPUT_TEXT
        )
        val DEFAULT_INPUT_BAR_CONTAINER_IDS: List<String> = listOf(
            INPUT_COLLAPSED_ACTION_BAR,
            CHAT_INPUT_CONTAINER
        )
        val CHAT_MODE_TOGGLE_IDS: List<String> = listOf(CHAT_MODE_TOGGLE)
    }

    /**
     * Gemini 정규 빈 새 채팅방(Zero State) 컨테이너 관련 리소스 ID
     */
    object ZeroState {
        const val ZERO_STATE_CONTAINER = "com.google.android.googlequicksearchbox:id/assistant_zero_state_container"
        const val ZERO_STATE_CONTENT_SHEET = "com.google.android.googlequicksearchbox:id/assistant_robin_zero_state_content_sheet"
        const val ZERO_STATE_INPUT_FRAME = "com.google.android.googlequicksearchbox:id/assistant_robin_zero_state_input_frame_layout"

        val DEFAULT_ZERO_STATE_CONTAINER_IDS: List<String> = listOf(
            ZERO_STATE_CONTAINER,
            ZERO_STATE_CONTENT_SHEET,
            ZERO_STATE_INPUT_FRAME
        )
    }

    /**
     * Gemini 전송(Send) 버튼 관련 리소스 ID
     */
    object Send {
        const val INPUT_SEND_BUTTON = "com.google.android.googlequicksearchbox:id/assistant_robin_input_send_button"
        const val CHAT_INPUT_SEND_BUTTON = "com.google.android.googlequicksearchbox:id/assistant_robin_chat_input_send_button"
        const val INPUT_SEND_BUTTON_COMPOSE = "com.google.android.googlequicksearchbox:id/assistant_robin_input_send_button_compose"
        const val STOP_ICON_BUTTON_COMPOSE = "com.google.android.googlequicksearchbox:id/assistant_robin_stop_icon_button_compose"
        const val VOICE_CHAT_BUTTON_COMPOSE = "com.google.android.googlequicksearchbox:id/assistant_robin_input_voice_chat_button_compose"
        const val INPUT_BUTTON_CONTAINER = "com.google.android.googlequicksearchbox:id/assistant_robin_input_button_container"
        const val INPUT_COMBINED_BUTTONS = "com.google.android.googlequicksearchbox:id/assistant_robin_input_combined_buttons"

        val DEFAULT_SEND_VIEW_IDS: List<String> = listOf(
            INPUT_SEND_BUTTON,
            CHAT_INPUT_SEND_BUTTON
        )
        val DEFAULT_COMPOSE_SEND_CONTAINER_IDS: List<String> = listOf(
            INPUT_SEND_BUTTON_COMPOSE
        )
        val DEFAULT_SEND_SLOT_CONTAINER_IDS: List<String> = listOf(
            INPUT_BUTTON_CONTAINER,
            INPUT_COMBINED_BUTTONS
        )
        val DEFAULT_STOP_CONTAINER_IDS: List<String> = listOf(
            STOP_ICON_BUTTON_COMPOSE
        )
        val DEFAULT_VOICE_CONTAINER_IDS: List<String> = listOf(
            VOICE_CHAT_BUTTON_COMPOSE
        )
    }

    /**
     * Google 계정 전환 (OneGoogle Bento) 관련 리소스 ID
     */
    object AccountSwitch {
        const val TOOLBAR_COMPOSE = "com.google.android.googlequicksearchbox:id/assistant_robin_chat_compose_toolbar"
        const val TOOLBAR_HEADER_CONTAINER = "com.google.android.googlequicksearchbox:id/assistant_robin_chat_header_container"
        val DEFAULT_TOOLBAR_IDS: List<String> = listOf(
            TOOLBAR_COMPOSE,
            TOOLBAR_HEADER_CONTAINER
        )

        const val SIDEBAR_DRAWER_CONTAINER = "com.google.android.googlequicksearchbox:id/assistant_robin_side_nav_host_drawer_container"
        val DEFAULT_SIDEBAR_DRAWER_CONTAINER_IDS: List<String> = listOf(
            SIDEBAR_DRAWER_CONTAINER
        )

        const val SIDEBAR_THREAD_ITEM = "thread_item"
        const val SIDEBAR_THREAD_ITEM_QUALIFIED = "com.google.android.googlequicksearchbox:id/thread_item"
        val DEFAULT_SIDEBAR_THREAD_ITEM_IDS: List<String> = listOf(
            SIDEBAR_THREAD_ITEM,
            SIDEBAR_THREAD_ITEM_QUALIFIED
        )

        const val PROFILE_INTERNAL_IMAGE = "com.google.android.googlequicksearchbox:id/og_apd_internal_image_view"
        const val PROFILE_RING = "com.google.android.googlequicksearchbox:id/og_apd_ring_view"
        const val PROFILE_PARTICLE_DISC = "com.google.android.googlequicksearchbox:id/account_particle_disc"
        val DEFAULT_PROFILE_BUTTON_IDS: List<String> = listOf(
            PROFILE_INTERNAL_IMAGE,
            PROFILE_RING,
            PROFILE_PARTICLE_DISC
        )

        const val BENTO_MENU_CONTENT_CONTAINER = "com.google.android.googlequicksearchbox:id/og_bento_menu_content_container"
        const val BENTO_CONTAINER = "com.google.android.googlequicksearchbox:id/og_bento_container"
        val DEFAULT_BENTO_MENU_CONTAINER_IDS: List<String> = listOf(
            BENTO_MENU_CONTENT_CONTAINER,
            BENTO_CONTAINER
        )

        const val BENTO_CLOSE_BUTTON = "com.google.android.googlequicksearchbox:id/og_bento_toolbar_close_button"
        val DEFAULT_BENTO_CLOSE_BUTTON_IDS: List<String> = listOf(
            BENTO_CLOSE_BUTTON
        )

        const val ACCOUNT_MANAGEMENT_HEADER = "com.google.android.googlequicksearchbox:id/og_bento_account_management_header_container"
        const val COMPACT_HEADER = "com.google.android.googlequicksearchbox:id/og_compact_header"
        const val BENTO_HEADER_CARD_ROOT = "com.google.android.googlequicksearchbox:id/og_bento_header_card_root"
        val DEFAULT_ACCOUNT_HEADER_CONTAINER_IDS: List<String> = listOf(
            ACCOUNT_MANAGEMENT_HEADER,
            COMPACT_HEADER,
            BENTO_HEADER_CARD_ROOT
        )

        const val COMPACT_HEADER_CHEVRON_BG = "com.google.android.googlequicksearchbox:id/og_compact_header_chevron_background"
        const val COLLAPSED_CHEVRON = "com.google.android.googlequicksearchbox:id/og_collapsed_chevron"
        val DEFAULT_ACCOUNT_HEADER_CHEVRON_IDS: List<String> = listOf(
            COMPACT_HEADER_CHEVRON_BG,
            COLLAPSED_CHEVRON
        )

        const val COMPACT_HEADER_PRIMARY_TEXT = "com.google.android.googlequicksearchbox:id/og_compact_header_primary_text"
        val DEFAULT_COMPACT_HEADER_PRIMARY_TEXT_IDS: List<String> = listOf(
            COMPACT_HEADER_PRIMARY_TEXT
        )

        const val COMPACT_HEADER_SECONDARY_TEXT = "com.google.android.googlequicksearchbox:id/og_compact_header_secondary_text"
        val DEFAULT_COMPACT_HEADER_SECONDARY_TEXT_IDS: List<String> = listOf(
            COMPACT_HEADER_SECONDARY_TEXT
        )

        const val COMPACT_HEADER_TEXT_CONTAINER = "com.google.android.googlequicksearchbox:id/og_compact_header_text_container"
        val DEFAULT_COMPACT_HEADER_TEXT_CONTAINER_IDS: List<String> = listOf(
            COMPACT_HEADER_TEXT_CONTAINER
        )

        const val ACCOUNTS_LIST = "com.google.android.googlequicksearchbox:id/accounts"
        val DEFAULT_ACCOUNTS_LIST_CONTAINER_IDS: List<String> = listOf(
            ACCOUNTS_LIST
        )

        const val BENTO_SCROLL_CONTAINER = "com.google.android.googlequicksearchbox:id/og_bento_scroll_container"
        val DEFAULT_BENTO_SCROLL_CONTAINER_IDS: List<String> = listOf(
            BENTO_SCROLL_CONTAINER
        )

        const val AVAILABLE_ACCOUNT_ROW = "com.google.android.googlequicksearchbox:id/og_bento_available_account_root"
        val DEFAULT_AVAILABLE_ACCOUNT_ROW_IDS: List<String> = listOf(
            AVAILABLE_ACCOUNT_ROW
        )

        const val PRIMARY_ACCOUNT_INFO = "com.google.android.googlequicksearchbox:id/og_primary_account_information"
        val DEFAULT_ACCOUNT_PRIMARY_INFO_IDS: List<String> = listOf(
            PRIMARY_ACCOUNT_INFO
        )

        const val SECONDARY_ACCOUNT_INFO = "com.google.android.googlequicksearchbox:id/og_secondary_account_information"
        val DEFAULT_ACCOUNT_SECONDARY_INFO_IDS: List<String> = listOf(
            SECONDARY_ACCOUNT_INFO
        )
    }

    /**
     * Gemini '사고 단계'(CoT) 탐색 및 바텀시트 제어 관련 리소스 ID
     */
    object ThinkingSteps {
        const val CHAT_HISTORY_LIST = "com.google.android.googlequicksearchbox:id/assistant_robin_chat_history_list"
        const val SCROLL_TO_BOTTOM_BUTTON = "com.google.android.googlequicksearchbox:id/assistant_robin_scroll_to_bottom_button"
        const val MESSAGE_ACTIONS_SECTION = "com.google.android.googlequicksearchbox:id/assistant_robin_message_content_actions_section"
        const val MESSAGE_ACTIONS_ROW = "com.google.android.googlequicksearchbox:id/assistant_robin_message_content_actions"
        const val MESSAGE_ACTIONS_OPTIONS_BUTTON = "com.google.android.googlequicksearchbox:id/assistant_robin_message_content_actions_options_button"
        const val IMAGE_OVERFLOW_OVERLAY_BUTTON = "com.google.android.googlequicksearchbox:id/assistant_robin_response_image_overflow_overlay_button"
        const val THINKING_STEPS_COMPOSE_VIEW = "com.google.android.googlequicksearchbox:id/assistant_robin_thinking_steps_compose_view"
        const val THINKING_STEPS_HEADER_VIEW = "com.google.android.googlequicksearchbox:id/assistant_robin_sources_tab_header_compose_view"
        const val BOTTOM_SHEET_CONTAINER = "com.google.android.googlequicksearchbox:id/design_bottom_sheet"
        const val BOTTOM_SHEET_TOUCH_OUTSIDE = "com.google.android.googlequicksearchbox:id/touch_outside"
        const val BOTTOM_SHEET_DRAG_HANDLE = "com.google.android.googlequicksearchbox:id/assistant_robin_sources_item_source_drag_handle"
    }

    /**
     * Gemini 화면을 가리는 서버 주도 디스커버리(정책 위반·공지 등) 카드 및 온보딩 환영 화면 관련 리소스 ID
     */
    object Overlay {
        const val DISCOVERY_CARD_MAIN_SCROLL_VIEW = "com.google.android.googlequicksearchbox:id/assistant_robin_zero_state_server_driven_discovery_card_main_scroll_view"
        const val DISCOVERY_CARD_BOTTOM_BUTTONS = "com.google.android.googlequicksearchbox:id/assistant_robin_zero_state_server_driven_discovery_card_bottom_buttons_container"
        const val DISCOVERY_CARD_PRIMARY_BUTTON = "com.google.android.googlequicksearchbox:id/assistant_robin_zero_state_server_driven_discovery_card_primary_button"
        const val DISCOVERY_CARD_SECONDARY_BUTTON = "com.google.android.googlequicksearchbox:id/assistant_robin_zero_state_server_driven_discovery_card_secondary_button"
        const val ONBOARDING_ROOT_LAYOUT = "com.google.android.googlequicksearchbox:id/assistant_robin_onboarding_root_layout"
        const val ONBOARDING_FOOTER_BUTTON_BAR = "com.google.android.googlequicksearchbox:id/assistant_robin_onboarding_screen_content_footer_button_bar"

        val DISCOVERY_CARD_CONTAINER_IDS: List<String> = listOf(
            DISCOVERY_CARD_MAIN_SCROLL_VIEW,
            DISCOVERY_CARD_BOTTOM_BUTTONS
        )
        val DISCOVERY_CARD_PRIMARY_BUTTON_IDS: List<String> = listOf(
            DISCOVERY_CARD_PRIMARY_BUTTON
        )
        val DISCOVERY_CARD_SECONDARY_BUTTON_IDS: List<String> = listOf(
            DISCOVERY_CARD_SECONDARY_BUTTON
        )
        val ONBOARDING_CONTAINER_IDS: List<String> = listOf(
            ONBOARDING_ROOT_LAYOUT
        )
        val ONBOARDING_FOOTER_CONTAINER_IDS: List<String> = listOf(
            ONBOARDING_FOOTER_BUTTON_BAR
        )
    }

    /**
     * Android 설정 앱 강제 중지(Force Stop) 관련 리소스 ID
     */
    object ForceStop {
        const val SETTINGS_FORCE_STOP = "com.android.settings:id/forcestop_button"
        const val SETTINGS_BUTTON2_NEGATIVE = "com.android.settings:id/button2_negative"
        const val SETTINGS_FORCE_STOP_ALT = "com.android.settings:id/force_stop_button"
        const val SETTINGS_RIGHT_BUTTON = "com.android.settings:id/right_button"
        val DEFAULT_FORCE_STOP_BUTTON_IDS: List<String> = listOf(
            SETTINGS_FORCE_STOP,
            SETTINGS_BUTTON2_NEGATIVE,
            SETTINGS_FORCE_STOP_ALT,
            SETTINGS_RIGHT_BUTTON
        )

        const val ANDROID_BUTTON1 = "android:id/button1"
        val DEFAULT_CONFIRM_DIALOG_BUTTON_IDS: List<String> = listOf(
            ANDROID_BUTTON1
        )

        const val ANDROID_BUTTON2_CANCEL = "android:id/button2"

        const val SETTINGS_BOTTOM_BAR = "com.android.settings:id/bottom_bar"
        const val SETTINGS_BUTTON_BAR = "com.android.settings:id/button_bar"
        const val SETTINGS_ACTION_BUTTONS = "com.android.settings:id/action_buttons"
        val APP_INFO_ACTION_BAR_CONTAINER_IDS: List<String> = listOf(
            SETTINGS_BOTTOM_BAR,
            SETTINGS_BUTTON_BAR,
            SETTINGS_ACTION_BUTTONS
        )

        val ALERT_DIALOG_CONTAINER_ID_SUFFIXES: List<String> = listOf(
            ":id/buttonPanel",
            ":id/buttonBarLayout",
            ":id/parentPanel"
        )

        const val SYSTEMUI_CLOSE_WINDOW = "com.android.systemui:id/close_window"
        const val SYSTEMUI_CAPTION_CLOSE_BUTTON = "com.android.systemui:id/caption_close_button"
        const val SYSTEMUI_FREEFORM_CLOSE_BUTTON = "com.android.systemui:id/freeform_close_button"
        const val ANDROID_CLOSE_WINDOW = "android:id/close_window"
        val DEFAULT_WINDOW_CLOSE_BUTTON_IDS: List<String> = listOf(
            SYSTEMUI_CLOSE_WINDOW,
            SYSTEMUI_CAPTION_CLOSE_BUTTON,
            SYSTEMUI_FREEFORM_CLOSE_BUTTON,
            ANDROID_CLOSE_WINDOW
        )
    }
}
