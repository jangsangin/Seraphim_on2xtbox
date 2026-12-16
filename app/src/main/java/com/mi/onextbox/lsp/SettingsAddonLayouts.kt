package com.mi.onextbox.lsp

import com.mi.onextbox.R
import com.mi.onextbox.ui.screens.FeaturePageMode

/**
 * Generated from the app's Compose pages: each page's section headings and switch rows in screen order
 * (title, summary). The add-on shows the rows the feature catalog lists, under the same headings.
 */
internal object SettingsAddonLayouts {
    sealed interface Item
    data class Section(val title: Int) : Item
    data class Row(val title: Int, val summary: Int = 0) : Item
    val pages: Map<FeaturePageMode, List<Item>> = mapOf(
        FeaturePageMode.MobileNetwork to listOf(
            Section(R.string.network_identity_group),
            Row(R.string.network_identity_title, R.string.network_identity_summary),
            Row(R.string.network_identity_preserve_call_region, R.string.network_identity_preserve_call_region_summary),
            Row(R.string.network_identity_region),
            Row(R.string.network_identity_list),
            Row(R.string.network_identity_operator),
            Section(R.string.feature_group_mobile_network_privacy),
            Row(R.string.feature_mobile_network_hide_phone_number_title),
            Section(R.string.feature_group_mobile_network_carrier),
            Row(R.string.feature_mobile_network_force_carrier_options_title),
            Section(R.string.feature_group_mobile_network_entries),
            Row(R.string.feature_mobile_network_hide_ai_link_boost_title, R.string.feature_mobile_network_hide_ai_link_boost_summary),
            Row(R.string.feature_mobile_network_hide_roaming_service_title, R.string.feature_mobile_network_hide_roaming_service_summary),
            Row(R.string.feature_mobile_network_hide_high_data_sim_card_title, R.string.feature_mobile_network_hide_high_data_sim_card_summary),
        ),
        FeaturePageMode.AppMarket to listOf(
            Section(R.string.feature_group_app_market_region),
            Row(R.string.feature_app_market_region_bypass_title, R.string.feature_app_market_region_bypass_summary),
        ),
        FeaturePageMode.Esim to listOf(
            Row(R.string.feature_group_esim_diagnostics, R.string.feature_esim_diagnostics_entry_summary),
            Section(R.string.feature_group_esim_download),
            Row(R.string.feature_esim_region_bypass_title),
            Row(R.string.feature_esim_profile_limit_bypass_title, R.string.feature_esim_profile_limit_bypass_summary),
            Row(R.string.feature_esim_confirmation_prompt_title, R.string.feature_esim_confirmation_prompt_summary),
        ),
        FeaturePageMode.Battery to listOf(
            Row(R.string.block_low_power_auto_super),
        ),
        FeaturePageMode.PhoneManager to listOf(
            Row(R.string.phone_manager_skip_countdown_title, R.string.phone_manager_skip_countdown_summary),
            Row(R.string.phone_manager_risk_cloud_title, R.string.phone_manager_risk_cloud_summary),
        ),
        FeaturePageMode.ThemeStore to listOf(
            Row(R.string.theme_store_vip_title, R.string.theme_store_vip_summary),
            Row(R.string.theme_store_ads_title, R.string.theme_store_ads_summary),
            Row(R.string.theme_store_night_title, R.string.theme_store_night_summary),
        ),
        FeaturePageMode.SecurePay to listOf(
            Row(R.string.secure_pay_hide_risk_cloud_title, R.string.secure_pay_hide_risk_cloud_summary),
        ),
        FeaturePageMode.GameAssistant to listOf(
            Row(R.string.game_assistant_skin_title),
        ),
        FeaturePageMode.OShare to listOf(
            Row(R.string.oshare_unlimited_title, R.string.oshare_unlimited_summary),
        ),
        FeaturePageMode.QuickAppServices to listOf(
            Section(R.string.feature_group_express_service),
            Row(R.string.feature_express_no_mini_program_title, R.string.feature_express_no_mini_program_summary),
        ),
        FeaturePageMode.FileManager to listOf(
            Section(R.string.feature_file_manager_ui_group),
            Row(R.string.feature_file_manager_hide_secure_access_tip_title, R.string.feature_file_manager_hide_secure_access_tip_summary),
            Section(R.string.feature_file_manager_picker_group),
            Row(R.string.feature_file_manager_native_picker_title, R.string.feature_file_manager_native_picker_summary),
        ),
        FeaturePageMode.GoogleMessages to listOf(
            Section(R.string.feature_google_messages_chat_section),
            Row(R.string.feature_google_messages_gemini_title, R.string.feature_google_messages_gemini_summary),
            Section(R.string.feature_google_messages_notification_section),
            Row(R.string.feature_google_messages_copy_otp_title, R.string.feature_google_messages_copy_otp_summary),
        ),
        FeaturePageMode.Athena to listOf(
            Section(R.string.feature_group_athena_policy),
            Row(R.string.feature_athena_c17_swipe_up_protection_title, R.string.feature_athena_c17_swipe_up_protection_summary),
        ),
        FeaturePageMode.Installer to listOf(
            Section(R.string.installer_targets),
            Row(R.string.installer_target),
            Row(R.string.installer_no_choices),
        ),
        FeaturePageMode.SecurityPermission to listOf(
            Section(R.string.app_lock_group),
            Row(R.string.app_lock_delay_title, R.string.app_lock_delay_summary),
            Section(R.string.feature_permission_ui_group),
            Row(R.string.feature_permission_export_pages_title, R.string.feature_permission_export_pages_summary),
            Row(R.string.feature_permission_export_toolbar_fix_title, R.string.feature_permission_export_toolbar_fix_summary),
            Row(R.string.feature_permission_native_dialogs_title, R.string.feature_permission_native_dialogs_summary),
            Section(R.string.feature_permission_start_group),
            Row(R.string.feature_permission_old_dialog_title, R.string.feature_permission_old_dialog_summary),
            Row(R.string.feature_permission_always_allow_title),
            Row(R.string.feature_permission_clear_allow_title, R.string.feature_permission_clear_allow_summary),
            Section(R.string.feature_permission_access_group),
            Row(R.string.feature_permission_unlock_restricted_title, R.string.feature_permission_unlock_restricted_summary),
            Row(R.string.feature_permission_disable_malicious_title, R.string.feature_permission_disable_malicious_summary),
            Row(R.string.feature_permission_clear_all_users_title, R.string.feature_permission_clear_all_users_summary),
        ),
        FeaturePageMode.SideKey to listOf(
            Row(R.string.side_key_enable, R.string.side_key_enable_summary),
            Section(R.string.side_key_bindings),
            Section(R.string.side_key_timing),
            Row(R.string.side_key_long_threshold),
            Row(R.string.side_key_double_interval, R.string.side_key_double_summary),
        ),
        FeaturePageMode.TouchSampling to listOf(
            Row(R.string.feature_touch_rate_tip_title, R.string.feature_touch_rate_device_notice),
            Section(R.string.feature_touch_rate_status_group),
            Row(R.string.feature_touch_rate_loading),
            Row(R.string.feature_touch_rate_current),
            Row(R.string.feature_touch_rate_range),
            Section(R.string.feature_touch_rate_presets_group),
            Row(R.string.feature_touch_rate_restore),
            Row(R.string.feature_touch_rate_refresh),
            Section(R.string.tab_settings),
            Row(R.string.feature_touch_rate_override_title, R.string.feature_touch_rate_override_summary),
            Row(R.string.feature_touch_rate_auto_start),
            Section(R.string.feature_touch_rate_diagnostics_group),
            Row(R.string.feature_touch_rate_backend),
            Row(R.string.feature_touch_rate_config_source),
            Row(R.string.feature_touch_rate_diagnostics_notice),
            Row(R.string.feature_touch_rate_copy_diagnostics),
        ),
        FeaturePageMode.GlobalLocalization to listOf(
            Row(R.string.global_network_title),
            Row(R.string.global_spoofing_title),
        ),
        FeaturePageMode.Assistant to listOf(
            Row(R.string.feature_assistant_native_combined_title, R.string.feature_assistant_native_combined_summary),
            Row(R.string.feature_assistant_international_power_chord_title, R.string.feature_assistant_international_power_chord_summary),
            Row(R.string.feature_assistant_default_settings_title, R.string.feature_assistant_default_settings_summary),
            Row(R.string.feature_assistant_ok_google_compatibility_title, R.string.feature_assistant_ok_google_compatibility_summary),
            Row(R.string.feature_assistant_power_title, R.string.feature_assistant_power_summary),
            Row(R.string.feature_assistant_gesture_c17_title, R.string.feature_assistant_gesture_c17_summary),
            Row(R.string.feature_assistant_legacy_notice_title, R.string.feature_assistant_legacy_notice_summary),
            Row(R.string.feature_assistant_show_hidden_content),
        ),
    )
}
