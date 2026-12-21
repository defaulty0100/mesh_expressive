package ru.mesh.expressive.data.local

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import ru.mesh.expressive.data.model.*
import ru.mesh.expressive.data.remote.CampusCardKind
import ru.mesh.expressive.data.remote.RegionConfig
import ru.mesh.expressive.data.remote.RegionRegistry

class SessionManager(context: Context) {
    val appContext: Context = context.applicationContext
    private val prefs: SharedPreferences = getOrCreateEncryptedPrefs(appContext)
    private val gson = Gson()

    companion object {
        private const val PLAIN_PREFS_NAME = "mesh_expressive_prefs"
        private const val SECURE_PREFS_NAME = "mesh_expressive_secure_prefs"
        private const val MIGRATED_KEY = "_migrated_from_plain_prefs"
        val DEFAULT_HOMEWORK_TABS = listOf("На сегодня", "На завтра", "Все", "Прошлые", "Активные", "с ЦДЗ")

        @Volatile
        private var cachedPrefs: SharedPreferences? = null

        private fun getOrCreateEncryptedPrefs(appContext: Context): SharedPreferences {
            cachedPrefs?.let { return it }
            return synchronized(this) {
                cachedPrefs?.let { return@synchronized it }
                val created = createEncryptedPrefsWithMigration(appContext)
                cachedPrefs = created
                created
            }
        }

        private fun createEncryptedPrefsWithMigration(appContext: Context): SharedPreferences {
            val securePrefs = try {
                openEncryptedPrefs(appContext)
            } catch (firstError: Exception) {
                Log.w("SessionManager", "Error opening EncryptedSharedPreferences, retrying once", firstError)
                runCatching {
                    openEncryptedPrefs(appContext)
                }.getOrElse { secondError ->
                    ru.mesh.expressive.util.RegionDiagnosticsLog.log(
                        "PREFS",
                        "EncryptedPrefs failed twice (${secondError.javaClass.simpleName}: ${secondError.message?.take(100)}), recreating"
                    )
                    runCatching { appContext.deleteSharedPreferences(SECURE_PREFS_NAME) }
                    try {
                        openEncryptedPrefs(appContext)
                    } catch (fallbackError: Exception) {
                        Log.e("SessionManager", "Fallback to plain SharedPreferences", fallbackError)
                        appContext.getSharedPreferences(PLAIN_PREFS_NAME, Context.MODE_PRIVATE)
                    }
                }
            }

            if (!securePrefs.getBoolean(MIGRATED_KEY, false)) {
                migrateFromPlainPrefs(appContext, securePrefs)
            }
            return securePrefs
        }

        private fun openEncryptedPrefs(appContext: Context): SharedPreferences {
            val masterKey = MasterKey.Builder(appContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            return EncryptedSharedPreferences.create(
                appContext,
                SECURE_PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }

        @Suppress("UNCHECKED_CAST")
        private fun migrateFromPlainPrefs(appContext: Context, securePrefs: SharedPreferences) {
            try {
                val plainPrefs = appContext.getSharedPreferences(PLAIN_PREFS_NAME, Context.MODE_PRIVATE)
                val allEntries = plainPrefs.all
                val editor = securePrefs.edit()
                if (allEntries.isNotEmpty()) {
                    for ((key, value) in allEntries) {
                        when (value) {
                            is String -> editor.putString(key, value)
                            is Int -> editor.putInt(key, value)
                            is Long -> editor.putLong(key, value)
                            is Float -> editor.putFloat(key, value)
                            is Boolean -> editor.putBoolean(key, value)
                            is Set<*> -> editor.putStringSet(key, value as Set<String>)
                        }
                    }
                }
                editor.putBoolean(MIGRATED_KEY, true)
                editor.apply()
                if (allEntries.isNotEmpty()) {
                    appContext.deleteSharedPreferences(PLAIN_PREFS_NAME)
                }
            } catch (e: Exception) {
                Log.w("SessionManager", "Migration from plain prefs failed", e)
            }
        }
    }

    init {
        RegionRegistry.setActiveRegion(selectedRegionId, customRegionUrl)
        RegionRegistry.setCollegeRoleId(collegeRoleId)
        RegionRegistry.applyCampusCardOverride(CampusCardKind.fromId(campusCardOverride))
    }

    var selectedRegionId: Int
        get() = prefs.getInt("selected_region_id", RegionRegistry.REGION_MOSCOW)
        set(value) {
            prefs.edit().putInt("selected_region_id", value).apply()
            RegionRegistry.setActiveRegion(value, customRegionUrl)
        }

    /**
     * Ручной выбор карты школьника: AUTO / MOSKVENOK / OBRKARTA.
     * При AUTO используется карта региона (Обркарта в РТ, Москвёнок в Москве).
     */
    var campusCardOverride: String
        get() = prefs.getString("campus_card_override", CampusCardKind.AUTO.id)
            ?: CampusCardKind.AUTO.id
        set(value) {
            val normalized = CampusCardKind.fromId(value).id
            prefs.edit().putString("campus_card_override", normalized).apply()
            RegionRegistry.applyCampusCardOverride(CampusCardKind.fromId(normalized))
        }

    var bypassVpnForNetwork: Boolean
        get() = prefs.getBoolean("bypass_vpn_for_network", false)
        set(value) = prefs.edit().putBoolean("bypass_vpn_for_network", value).apply()

    /**
     * Токен личного кабинета «Обркарта» (lk.obrkarta.ru).
     *
     * Получается автоматически после входа по номеру телефона во встроенном
     * кабинете: официальный сайт сохраняет пару token/deviceId в localStorage.
     * Используется только для чтения профиля и карт через app.obrkarta.ru.
     */
    var obrkartaToken: String?
        get() = prefs.getString("obrkarta_token", null)
        set(value) {
            prefs.edit().apply {
                if (value.isNullOrBlank()) remove("obrkarta_token") else putString("obrkarta_token", value)
            }.apply()
        }

    var obrkartaDeviceId: String?
        get() = prefs.getString("obrkarta_device_id", null)
        set(value) {
            prefs.edit().apply {
                if (value.isNullOrBlank()) remove("obrkarta_device_id")
                else putString("obrkarta_device_id", value)
            }.apply()
        }

    val hasObrkartaSession: Boolean
        get() = !obrkartaToken.isNullOrBlank() && !obrkartaDeviceId.isNullOrBlank()

    fun saveObrkartaSession(token: String, deviceId: String) {
        prefs.edit()
            .putString("obrkarta_token", token)
            .putString("obrkarta_device_id", deviceId)
            .apply()
    }

    fun clearObrkartaSession() {
        prefs.edit()
            .remove("obrkarta_token")
            .remove("obrkarta_device_id")
            .apply()
    }

    /** OpenAI-совместимые API и их ключи. Хранится в зашифрованных prefs. */
    var aiEndpointsJson: String?
        get() = prefs.getString("ai_endpoints_json", null)
        set(value) {
            prefs.edit().apply {
                if (value.isNullOrBlank()) remove("ai_endpoints_json") else putString("ai_endpoints_json", value)
            }.apply()
        }

    /** Постепенно вставлять ответы ИИ в ЦДЗ (по кнопке-молнии), а не все сразу. */
    var aiGradualCdzInsert: Boolean
        get() = prefs.getBoolean("ai_gradual_cdz_insert", false)
        set(value) = prefs.edit().putBoolean("ai_gradual_cdz_insert", value).apply()

    /** Время (мин) постепенного заполнения ЦДЗ; 0 = авто (~15с на задание). */
    var aiGradualCdzMinutes: Int
        get() = prefs.getInt("ai_gradual_cdz_minutes", 0).coerceIn(0, 60)
        set(value) = prefs.edit().putInt("ai_gradual_cdz_minutes", value.coerceIn(0, 60)).apply()

    var customRegionUrl: String?
        get() = prefs.getString("custom_region_url", null)
        set(value) {
            prefs.edit().putString("custom_region_url", value).apply()
            RegionRegistry.setActiveRegion(selectedRegionId, value)
        }

    fun getActiveRegion(): RegionConfig {
        return RegionRegistry.setActiveRegion(selectedRegionId, customRegionUrl)
    }

    var authToken: String?
        get() = prefs.getString("auth_token", null)
        set(value) = prefs.edit().putString("auth_token", value).apply()

    /**
     * Cookie jar from QR/cookie login. Kept so an expired `aupd_token` can be
     * exchanged for a fresh one without asking the user to scan another QR.
     */
    var authCookies: String?
        get() = prefs.getString("auth_cookies", null)
        set(value) {
            prefs.edit().apply {
                if (value.isNullOrBlank()) remove("auth_cookies") else putString("auth_cookies", value)
            }.apply()
        }

    var jwtToken: String?
        get() = authToken
        set(value) { authToken = value }

    /**
     * Текущая сессия получена через QR/cookie-вход (полный SSO-jar), а не
     * через веб-вход (только Bearer). От этого зависит QR-карта «Москвёнка»:
     * id.mos.ru не принимает один `aupd_token`.
     */
    var cookieSessionLogin: Boolean
        get() = prefs.getBoolean("cookie_session_login", false)
        set(value) = prefs.edit().putBoolean("cookie_session_login", value).apply()

    private var migratedCookieSessionLoginV1: Boolean
        get() = prefs.getBoolean("migrated_cookie_session_login_v1", false)
        set(value) = prefs.edit().putBoolean("migrated_cookie_session_login_v1", value).apply()

    /**
     * Восстанавливает [cookieSessionLogin] по сохранённому cookie-jar.
     *
     * Веб-вход сохраняет только Bearer и не пишет `auth_cookies`, поэтому любой
     * непустой jar — это QR/cookie-вход. Проверяем это на каждом старте, чтобы
     * старые сессии, ошибочно помеченные при первой миграции, сами чинились.
     */
    fun resolveCookieSessionLogin(): Boolean {
        val jar = CookieRefresh.parseJar(authCookies)
        if (jar.isNotEmpty()) {
            cookieSessionLogin = true
        } else if (!migratedCookieSessionLoginV1) {
            cookieSessionLogin = CookieJarStore.hasQrCookieSession(jar)
        }
        migratedCookieSessionLoginV1 = true
        return cookieSessionLogin
    }

    /**
     * id.mos.ru session id, полученный обменом cookie МЭШ.
     * Хранится отдельно от auth token: это сессия другого домена.
     */
    var mosIdSession: String?
        get() = prefs.getString("mos_id_session", null)
        set(value) {
            prefs.edit().apply {
                if (value.isNullOrBlank()) remove("mos_id_session") else putString("mos_id_session", value)
            }.apply()
        }

    var oauthClientId: String?
        get() = prefs.getString("oauth_client_id", null)
        set(value) = prefs.edit().putString("oauth_client_id", value).apply()

    var oauthClientSecret: String?
        get() = prefs.getString("oauth_client_secret", null)
        set(value) = prefs.edit().putString("oauth_client_secret", value).apply()

    var oauthClientIdPo: String?
        get() = prefs.getString("oauth_client_id_po", null)
        set(value) = prefs.edit().putString("oauth_client_id_po", value).apply()

    var oauthClientSecretPo: String?
        get() = prefs.getString("oauth_client_secret_po", null)
        set(value) = prefs.edit().putString("oauth_client_secret_po", value).apply()

    var oauthClientRegisteredAt: Long
        get() = prefs.getLong("oauth_client_registered_at", 0L)
        set(value) = prefs.edit().putLong("oauth_client_registered_at", value).apply()

    var oauthClientRegisteredAtPo: Long
        get() = prefs.getLong("oauth_client_registered_at_po", 0L)
        set(value) = prefs.edit().putLong("oauth_client_registered_at_po", value).apply()

    var oauthClientDeviceType: String?
        get() = prefs.getString("oauth_client_device_type", null)
        set(value) = prefs.edit().putString("oauth_client_device_type", value).apply()

    var oauthClientDeviceTypePo: String?
        get() = prefs.getString("oauth_client_device_type_po", null)
        set(value) = prefs.edit().putString("oauth_client_device_type_po", value).apply()

    var oauthCodeVerifier: String?
        get() = prefs.getString("oauth_code_verifier", null)
        set(value) = prefs.edit().putString("oauth_code_verifier", value).apply()

    var oauthState: String?
        get() = prefs.getString("oauth_state", null)
        set(value) = prefs.edit().putString("oauth_state", value).apply()

    var mosAccessToken: String?
        get() = prefs.getString("mos_access_token", null)
        set(value) = prefs.edit().putString("mos_access_token", value).apply()

    var mosRefreshToken: String?
        get() = prefs.getString("mos_refresh_token", null)
        set(value) = prefs.edit().putString("mos_refresh_token", value).apply()

    var meshRefreshToken: String?
        get() = prefs.getString("mesh_refresh_token", null)
        set(value) = prefs.edit().putString("mesh_refresh_token", value).apply()

    var epguUserId: String?
        get() = prefs.getString("epgu_user_id", null)
        set(value) = prefs.edit().putString("epgu_user_id", value).apply()

    var epguSessionId: String?
        get() = prefs.getString("epgu_session_id", null)
        set(value) = prefs.edit().putString("epgu_session_id", value).apply()

    var epguAccessToken: String?
        get() = prefs.getString("epgu_access_token", null)
        set(value) = prefs.edit().putString("epgu_access_token", value).apply()

    var epguRefreshToken: String?
        get() = prefs.getString("epgu_refresh_token", null)
        set(value) = prefs.edit().putString("epgu_refresh_token", value).apply()

    var epguEntToken: String?
        get() = prefs.getString("epgu_ent_token", null)
        set(value) = prefs.edit().putString("epgu_ent_token", value).apply()

    var epguDeviceId: String?
        get() = prefs.getString("epgu_device_id", null)
        set(value) = prefs.edit().putString("epgu_device_id", value).apply()

    var epguStudentId: String?
        get() = prefs.getString("epgu_student_id", null)
        set(value) = prefs.edit().putString("epgu_student_id", value).apply()

    var epguTimeMarker: String?
        get() = prefs.getString("epgu_time_marker", null)
        set(value) = prefs.edit().putString("epgu_time_marker", value).apply()

    var epguClientSecret: String?
        get() = prefs.getString("epgu_client_secret", null)
        set(value) = prefs.edit().putString("epgu_client_secret", value).apply()

    var epguRole: String?
        get() = prefs.getString("epgu_role", null)
        set(value) = prefs.edit().putString("epgu_role", value).apply()

    var epguMdmId: String?
        get() = prefs.getString("epgu_mdm_id", null)
        set(value) = prefs.edit().putString("epgu_mdm_id", value).apply()

    var epguIsCollege: Boolean
        get() = prefs.getBoolean("epgu_is_college", false)
        set(value) = prefs.edit().putBoolean("epgu_is_college", value).apply()

    var personId: Long
        get() = prefs.getLong("person_id", 0L)
        set(value) = prefs.edit().putLong("person_id", value).apply()

    var profileId: String
        get() = prefs.getString("profile_id", "") ?: ""
        set(value) = prefs.edit().putString("profile_id", value).apply()

    var studentId: Long
        get() = prefs.getLong("student_id", 0L)
        set(value) = prefs.edit().putLong("student_id", value).apply()

    var classUid: String
        get() = prefs.getString("class_uid", "") ?: ""
        set(value) = prefs.edit().putString("class_uid", value).apply()

    var classUnitId: Long
        get() = prefs.getLong("class_unit_id", 0L)
        set(value) = prefs.edit().putLong("class_unit_id", value).apply()

    var collegeRoleId: String
        get() = prefs.getString("college_role_id", "32") ?: "32"
        set(value) {
            val normalized = if (value == "2" || value == "1") value else "32"
            prefs.edit().putString("college_role_id", normalized).apply()
            RegionRegistry.setCollegeRoleId(normalized)
        }

    var oauthClientScopeIsCollege: Boolean
        get() = prefs.getBoolean("oauth_client_is_college", getActiveRegion().isCollege)
        set(value) = prefs.edit().putBoolean("oauth_client_is_college", value).apply()

    var selectedChildId: String?
        get() = prefs.getString("selected_child_id", null)
        set(value) = prefs.edit().putString("selected_child_id", value).apply()

    var isParentAccount: Boolean
        get() = prefs.getBoolean("is_parent_account", false)
        set(value) = prefs.edit().putBoolean("is_parent_account", value).apply()

    var cachedChildrenList: List<ru.mesh.expressive.data.model.ChildProfileSummary>?
        get() = getJson("cached_children_list")
        set(value) = saveJson("cached_children_list", value)

    fun clearSessionIdentity(clearProfileId: Boolean = true) {
        prefs.edit().apply {
            if (clearProfileId) remove("profile_id")
            remove("person_id")
            remove("student_id")
            remove("class_uid")
            remove("class_unit_id")
            remove("college_role_id")
            remove("mos_id_session")
            remove("selected_child_id")
            remove("is_parent_account")
            remove("cached_children_list")
            remove("epgu_student_id")
            remove("epgu_mdm_id")
            remove("epgu_role")
            remove("epgu_is_college")
        }.apply()
        RegionRegistry.setCollegeRoleId("32")
        ru.mesh.expressive.data.remote.GosuslugiApiClient.clearCookies()
    }

    val isLoggedIn: Boolean
        get() = if (getActiveRegion().isGosuslugiProvider) {
            !epguSessionId.isNullOrBlank() && !epguAccessToken.isNullOrBlank()
        } else {
            !authToken.isNullOrBlank()
        }

    var infiniteStarsOverride: Boolean
        get() = prefs.getBoolean("infinite_stars_override", false)
        set(value) = prefs.edit().putBoolean("infinite_stars_override", value).apply()

    var isMonetEnabled: Boolean
        get() = prefs.getBoolean("is_monet_enabled", true)
        set(value) = prefs.edit().putBoolean("is_monet_enabled", value).apply()

    var isCompactSchedule: Boolean
        get() = prefs.getBoolean("is_compact_schedule", false)
        set(value) = prefs.edit().putBoolean("is_compact_schedule", value).apply()

    var hideExtraActivities: Boolean
        get() = prefs.getBoolean("hide_extra_activities", false)
        set(value) = prefs.edit().putBoolean("hide_extra_activities", value).apply()

    var showWeightedGpa: Boolean
        get() = prefs.getBoolean("show_weighted_gpa", true)
        set(value) = prefs.edit().putBoolean("show_weighted_gpa", value).apply()

    var hideCompletedQuests: Boolean
        get() = prefs.getBoolean("hide_completed_quests", false)
        set(value) = prefs.edit().putBoolean("hide_completed_quests", value).apply()

    var enableSpringPhysics: Boolean
        get() = prefs.getBoolean("enable_spring_physics", true)
        set(value) = prefs.edit().putBoolean("enable_spring_physics", value).apply()


    var hideEmptyScheduleDays: Boolean
        get() = prefs.getBoolean("hide_empty_schedule_days", false)
        set(value) = prefs.edit().putBoolean("hide_empty_schedule_days", value).apply()

    var gpaTargetScore: Float
        get() = prefs.getFloat("gpa_target_score", 4.60f)
        set(value) = prefs.edit().putFloat("gpa_target_score", value).apply()

    var fiveColorThreshold: Float
        get() = prefs.getFloat("five_color_threshold", 4.50f).coerceIn(4.00f, 5.00f)
        set(value) = prefs.edit().putFloat("five_color_threshold", value.coerceIn(4.00f, 5.00f)).apply()

    var serverRoundingLimit3: Float
        get() = prefs.getFloat("server_rounding_limit_3", 2.60f)
        set(value) = prefs.edit().putFloat("server_rounding_limit_3", value).apply()

    var serverRoundingLimit4: Float
        get() = prefs.getFloat("server_rounding_limit_4", 3.60f)
        set(value) = prefs.edit().putFloat("server_rounding_limit_4", value).apply()

    var serverRoundingLimit5: Float
        get() = prefs.getFloat("server_rounding_limit_5", 4.60f)
        set(value) = prefs.edit().putFloat("server_rounding_limit_5", value).apply()

    var hasServerRoundingLimits: Boolean
        get() = prefs.getBoolean("has_server_rounding_limits", false)
        set(value) = prefs.edit().putBoolean("has_server_rounding_limits", value).apply()

    var isManualRoundingOverride: Boolean
        get() = prefs.getBoolean("is_manual_rounding_override", false)
        set(value) = prefs.edit().putBoolean("is_manual_rounding_override", value).apply()

    var manualRoundingLimit3: Float
        get() = prefs.getFloat("manual_rounding_limit_3", 2.60f)
        set(value) = prefs.edit().putFloat("manual_rounding_limit_3", value).apply()

    var manualRoundingLimit4: Float
        get() = prefs.getFloat("manual_rounding_limit_4", 3.60f)
        set(value) = prefs.edit().putFloat("manual_rounding_limit_4", value).apply()

    var manualRoundingLimit5: Float
        get() = prefs.getFloat("manual_rounding_limit_5", 4.60f)
        set(value) = prefs.edit().putFloat("manual_rounding_limit_5", value).apply()

    var autoRefreshIntervalMinutes: Int
        get() = prefs.getInt("auto_refresh_interval_minutes", 15)
        set(value) = prefs.edit().putInt("auto_refresh_interval_minutes", value).apply()

    var isOnboardingCompleted: Boolean
        get() = prefs.getBoolean("is_onboarding_completed", false)
        set(value) = prefs.edit().putBoolean("is_onboarding_completed", value).apply()

    var isAutoUpdatesAndCounterEnabled: Boolean
        get() = prefs.getBoolean("is_auto_updates_counter_enabled", true)
        set(value) = prefs.edit().putBoolean("is_auto_updates_counter_enabled", value).apply()

    var dismissedUpdateVersion: String
        get() = prefs.getString("dismissed_update_version", "") ?: ""
        set(value) = prefs.edit().putString("dismissed_update_version", value).apply()

    var marksViewMode: String
        get() = prefs.getString("marks_view_mode", "BY_SUBJECT") ?: "BY_SUBJECT"
        set(value) = prefs.edit().putString("marks_view_mode", value).apply()

    var startTab: String
        get() = prefs.getString("start_tab", "DASHBOARD") ?: "DASHBOARD"
        set(value) = prefs.edit().putString("start_tab", value).apply()

    var homeworkTabsOrder: List<String>
        get() {
            val raw = prefs.getString("homework_tabs_order", "") ?: ""
            val parsed = raw.split("|").map { it.trim() }.filter { it in DEFAULT_HOMEWORK_TABS }.distinct()
            val missing = DEFAULT_HOMEWORK_TABS.filterNot { it in parsed }
            return if (parsed.isEmpty()) DEFAULT_HOMEWORK_TABS else parsed + missing
        }
        set(value) {
            val cleaned = value.filter { it in DEFAULT_HOMEWORK_TABS }.distinct()
            val missing = DEFAULT_HOMEWORK_TABS.filterNot { it in cleaned }
            prefs.edit().putString("homework_tabs_order", (cleaned + missing).joinToString("|")).apply()
        }

    var homeworkDefaultTab: String
        get() {
            val saved = prefs.getString("homework_default_tab", "На завтра") ?: "На завтра"
            return if (saved in DEFAULT_HOMEWORK_TABS) saved else "На завтра"
        }
        set(value) {
            val normalized = if (value in DEFAULT_HOMEWORK_TABS) value else "На завтра"
            prefs.edit().putString("homework_default_tab", normalized).apply()
        }

    var customDisplayName: String
        get() = prefs.getString("custom_display_name", "") ?: ""
        set(value) = prefs.edit().putString("custom_display_name", value.trim()).apply()

    // --- Экран блокировки (пароль / отпечаток) ---

    var pinPromptDone: Boolean
        get() = prefs.getBoolean("app_lock_prompt_done", false)
        set(value) = prefs.edit().putBoolean("app_lock_prompt_done", value).apply()

    val appLockEnabled: Boolean
        get() = !prefs.getString("app_lock_pin_hash", null).isNullOrBlank()

    private fun hashAppLockPin(pin: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val bytes = digest.digest("mesh_expressive_lock_v1:$pin".toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun setAppLockPin(pin: String) {
        prefs.edit()
            .putString("app_lock_pin_hash", hashAppLockPin(pin))
            .putBoolean("app_lock_prompt_done", true)
            .apply()
    }

    fun verifyAppLockPin(pin: String): Boolean {
        val stored = prefs.getString("app_lock_pin_hash", null) ?: return false
        return stored == hashAppLockPin(pin)
    }

    fun clearAppLockPin() {
        prefs.edit().remove("app_lock_pin_hash").apply()
    }

    var hapticFeedbackEnabled: Boolean
        get() = prefs.getBoolean("haptic_feedback_enabled", true)
        set(value) = prefs.edit().putBoolean("haptic_feedback_enabled", value).apply()

    var hideCompletedHomework: Boolean
        get() = prefs.getBoolean("hide_completed_homework", false)
        set(value) = prefs.edit().putBoolean("hide_completed_homework", value).apply()

    var privacyModeConfig: ru.mesh.expressive.data.model.PrivacyModeConfig
        get() = ru.mesh.expressive.data.model.PrivacyModeConfig(
            isEnabled = prefs.getBoolean("privacy_mode_enabled", false),
            hideName = prefs.getBoolean("privacy_hide_name", true),
            hideSchool = prefs.getBoolean("privacy_hide_school", true),
            hideLessons = prefs.getBoolean("privacy_hide_lessons", false),
            hideHomework = prefs.getBoolean("privacy_hide_homework", false),
            hideMarks = prefs.getBoolean("privacy_hide_marks", false)
        )
        set(value) {
            prefs.edit()
                .putBoolean("privacy_mode_enabled", value.isEnabled)
                .putBoolean("privacy_hide_name", value.hideName)
                .putBoolean("privacy_hide_school", value.hideSchool)
                .putBoolean("privacy_hide_lessons", value.hideLessons)
                .putBoolean("privacy_hide_homework", value.hideHomework)
                .putBoolean("privacy_hide_marks", value.hideMarks)
                .apply()
        }

    var themeMode: String
        get() = prefs.getString("theme_mode", "SYSTEM") ?: "SYSTEM"
        set(value) = prefs.edit().putString("theme_mode", value).apply()

    var isAmoledDark: Boolean
        get() = prefs.getBoolean("is_amoled_dark", false)
        set(value) = prefs.edit().putBoolean("is_amoled_dark", value).apply()

    var appFontId: String
        get() = prefs.getString("app_font_id", "SYSTEM") ?: "SYSTEM"
        set(value) = prefs.edit().putString("app_font_id", value).apply()

    var appFontScale: Float
        get() = prefs.getFloat("app_font_scale", 1.0f).coerceIn(0.8f, 1.3f)
        set(value) = prefs.edit().putFloat("app_font_scale", value.coerceIn(0.8f, 1.3f)).apply()

    var appFontWeightDelta: Int
        get() = prefs.getInt("app_font_weight_delta", 0).coerceIn(-100, 200)
        set(value) = prefs.edit().putInt("app_font_weight_delta", value.coerceIn(-100, 200)).apply()

    var widgetFontId: String
        get() = prefs.getString("widget_font_id", "SYSTEM") ?: "SYSTEM"
        set(value) = prefs.edit().putString("widget_font_id", value).apply()

    var widgetFontScale: Float
        get() = prefs.getFloat("widget_font_scale", 1.0f).coerceIn(0.8f, 1.3f)
        set(value) = prefs.edit().putFloat("widget_font_scale", value.coerceIn(0.8f, 1.3f)).apply()

    var widgetFontWeightDelta: Int
        get() = prefs.getInt("widget_font_weight_delta", 0).coerceIn(-100, 200)
        set(value) = prefs.edit().putInt("widget_font_weight_delta", value.coerceIn(-100, 200)).apply()

    var carouselWidgetIndex: Int
        get() = prefs.getInt("carousel_widget_index", 0)
        set(value) = prefs.edit().putInt("carousel_widget_index", value).apply()

    var carouselWidgetDirection: Int
        get() = prefs.getInt("carousel_widget_direction", 1)
        set(value) = prefs.edit().putInt("carousel_widget_direction", value).apply()

    var widgetWavyProgress: Boolean
        get() = prefs.getBoolean("widget_wavy_progress", true)
        set(value) = prefs.edit().putBoolean("widget_wavy_progress", value).apply()

    var widgetLiveProgressBg: Boolean
        get() = prefs.getBoolean("widget_live_progress_bg", true)
        set(value) = prefs.edit().putBoolean("widget_live_progress_bg", value).apply()

    var widgetShowRoom: Boolean
        get() = prefs.getBoolean("widget_show_room", true)
        set(value) = prefs.edit().putBoolean("widget_show_room", value).apply()

    var showScheduleRoom: Boolean
        get() = prefs.getBoolean("show_schedule_room", true)
        set(value) = prefs.edit().putBoolean("show_schedule_room", value).apply()

    var showScheduleReplacement: Boolean
        get() = prefs.getBoolean("show_schedule_replacement", true)
        set(value) = prefs.edit().putBoolean("show_schedule_replacement", value).apply()

    var showCollegeIcons: Boolean
        get() = prefs.getBoolean("show_college_icons", true)
        set(value) = prefs.edit().putBoolean("show_college_icons", value).apply()

    var mergeCollegePairs: Boolean
        get() = prefs.getBoolean("merge_college_pairs", true)
        set(value) = prefs.edit().putBoolean("merge_college_pairs", value).apply()

    var showScheduleTeacher: Boolean
        get() = prefs.getBoolean("show_schedule_teacher", true)
        set(value) = prefs.edit().putBoolean("show_schedule_teacher", value).apply()

    var widgetHideBalance: Boolean
        get() = prefs.getBoolean("widget_hide_balance", false)
        set(value) = prefs.edit().putBoolean("widget_hide_balance", value).apply()

    var widgetAutoTomorrow: Boolean
        get() = prefs.getBoolean("widget_auto_tomorrow", true)
        set(value) = prefs.edit().putBoolean("widget_auto_tomorrow", value).apply()

    var widgetUseAppTheme: Boolean
        get() = prefs.getBoolean("widget_use_app_theme", true)
        set(value) = prefs.edit().putBoolean("widget_use_app_theme", value).apply()

    var widgetTickIntervalSec: Int
        get() = prefs.getInt("widget_tick_interval_sec", 60)
        set(value) = prefs.edit().putInt("widget_tick_interval_sec", value).apply()

    var widgetAlphaPercent: Int
        get() = prefs.getInt("widget_alpha_percent", 100)
        set(value) = prefs.edit().putInt("widget_alpha_percent", value).apply()

    var dockStyle: String
        get() = prefs.getString("dock_style", "CONNECTED") ?: "CONNECTED"
        set(value) = prefs.edit().putString("dock_style", value).apply()

    var dockRightAction: String
        get() = prefs.getString("dock_right_action", "SETTINGS") ?: "SETTINGS"
        set(value) = prefs.edit().putString("dock_right_action", value).apply()

    var searchPlacement: String
        get() = prefs.getString("search_placement", "HEADER_LEFT") ?: "HEADER_LEFT"
        set(value) = prefs.edit().putString("search_placement", value).apply()

    var eventsFeedPlacement: String
        get() = prefs.getString("events_feed_placement", "HEADER_PROFILE_LEFT") ?: "HEADER_PROFILE_LEFT"
        set(value) = prefs.edit().putString("events_feed_placement", value).apply()

    var accentPresetId: String
        get() {
            val saved = prefs.getString("accent_preset_id", null)
            if (!saved.isNullOrBlank()) return saved
            return if (isMonetEnabled) "MONET" else "MONET"
        }
        set(value) = prefs.edit().putString("accent_preset_id", value).apply()

    var customAccentArgb: Int
        get() = prefs.getInt("custom_accent_argb", 0xFF6750A4.toInt())
        set(value) = prefs.edit().putInt("custom_accent_argb", value).apply()

    var wallpaperAccentArgb: Int
        get() = prefs.getInt("wallpaper_accent_argb", 0xFF6750A4.toInt())
        set(value) = prefs.edit().putInt("wallpaper_accent_argb", value).apply()

    var wallpaperPath: String?
        get() = prefs.getString("wallpaper_path", null)
        set(value) {
            if (value == null) prefs.edit().remove("wallpaper_path").apply()
            else prefs.edit().putString("wallpaper_path", value).apply()
        }

    var wallpaperDim: Float
        get() = prefs.getFloat("wallpaper_dim", 0.35f)
        set(value) = prefs.edit().putFloat("wallpaper_dim", value).apply()

    var wallpaperBlur: Float
        get() = prefs.getFloat("wallpaper_blur", 0f)
        set(value) = prefs.edit().putFloat("wallpaper_blur", value).apply()

    var glassStyle: GlassStyle
        get() {
            val stored = prefs.getString("glass_style", null)
            if (stored != null) return GlassStyle.fromId(stored)
            // Миграция со старого булева флага: раньше был только Liquid Glass.
            return if (prefs.getBoolean("liquid_glass_enabled", false)) {
                GlassStyle.LIQUID
            } else {
                GlassStyle.OFF
            }
        }
        set(value) {
            prefs.edit()
                .putString("glass_style", value.id)
                .putBoolean("liquid_glass_enabled", value != GlassStyle.OFF)
                .apply()
        }

    var liquidGlassEnabled: Boolean
        get() = glassStyle != GlassStyle.OFF
        set(value) {
            glassStyle = when {
                !value -> GlassStyle.OFF
                glassStyle == GlassStyle.FROSTED -> GlassStyle.FROSTED
                else -> GlassStyle.LIQUID
            }
        }

    var frostedGlassEnabled: Boolean
        get() = glassStyle == GlassStyle.FROSTED
        set(value) {
            glassStyle = when {
                value -> GlassStyle.FROSTED
                glassStyle == GlassStyle.FROSTED -> GlassStyle.LIQUID
                else -> glassStyle
            }
        }

    var isTranslucentCards: Boolean
        get() = prefs.getBoolean("is_translucent_cards", false)
        set(value) = prefs.edit().putBoolean("is_translucent_cards", value).apply()

    var cardOpacity: Float
        get() = prefs.getFloat("card_opacity", 0.75f)
        set(value) = prefs.edit().putFloat("card_opacity", value).apply()

    var dockOpacity: Float
        get() = prefs.getFloat("dock_opacity", 1f)
        set(value) = prefs.edit().putFloat("dock_opacity", value).apply()

    var materialColorsEnabled: Boolean
        get() = prefs.getBoolean("material_colors_enabled", false)
        set(value) = prefs.edit().putBoolean("material_colors_enabled", value).apply()

    var materialColorsScopes: Set<String>
        get() {
            val raw = prefs.getString("material_colors_scopes", null)
                ?: return MaterialColorScope.entries.map { it.id }.toSet()
            if (raw.isBlank()) return emptySet()
            return raw.split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
        }
        set(value) {
            prefs.edit().putString("material_colors_scopes", value.joinToString(",")).apply()
        }

    var materialColorsCustomEnabled: Boolean
        get() = prefs.getBoolean("material_colors_custom_enabled", false)
        set(value) = prefs.edit().putBoolean("material_colors_custom_enabled", value).apply()

    fun materialGradeBrightness(grade: Int): Float {
        val key = grade.coerceIn(2, 5)
        val default = MaterialColorsConfig.DEFAULT_GRADE_BRIGHTNESS[key] ?: 1f
        return prefs.getFloat("material_grade_brightness_$key", default).coerceIn(0.25f, 1.25f)
    }

    fun setMaterialGradeBrightness(grade: Int, brightness: Float) {
        val key = grade.coerceIn(2, 5)
        prefs.edit().putFloat("material_grade_brightness_$key", brightness.coerceIn(0.25f, 1.25f)).apply()
    }

    /** Пользовательский цвет плашки оценки; null — использовать авто-цвет темы. */
    fun materialGradeColor(grade: Int): Int? {
        val key = grade.coerceIn(2, 5)
        val value = prefs.getInt("material_grade_color_$key", 0)
        return value.takeIf { it != 0 }
    }

    fun setMaterialGradeColor(grade: Int, colorArgb: Int) {
        val key = grade.coerceIn(2, 5)
        prefs.edit().putInt("material_grade_color_$key", colorArgb).apply()
    }

    fun clearMaterialGradeColor(grade: Int) {
        val key = grade.coerceIn(2, 5)
        prefs.edit().remove("material_grade_color_$key").apply()
    }

    fun materialAverageBrightness(point: Int): Float {
        val key = point.coerceIn(2, 5)
        val default = MaterialColorsConfig.DEFAULT_AVERAGE_BRIGHTNESS[key] ?: 1f
        return prefs.getFloat("material_average_brightness_$key", default).coerceIn(0.5f, 1.25f)
    }

    fun setMaterialAverageBrightness(point: Int, brightness: Float) {
        val key = point.coerceIn(2, 5)
        prefs.edit().putFloat("material_average_brightness_$key", brightness.coerceIn(0.5f, 1.25f)).apply()
    }

    /** Пользовательский цвет среднего балла; null — авто-цвет темы. */
    fun materialAverageColor(point: Int): Int? {
        val key = point.coerceIn(2, 5)
        val value = prefs.getInt("material_average_color_$key", 0)
        return value.takeIf { it != 0 }
    }

    fun setMaterialAverageColor(point: Int, colorArgb: Int) {
        val key = point.coerceIn(2, 5)
        prefs.edit().putInt("material_average_color_$key", colorArgb).apply()
    }

    fun clearMaterialAverageColor(point: Int) {
        val key = point.coerceIn(2, 5)
        prefs.edit().remove("material_average_color_$key").apply()
    }

    var dockTabsOrder: String
        get() = prefs.getString("dock_tabs_order", "DASHBOARD,SCHEDULE,HOMEWORK,MARKS")
            ?: "DASHBOARD,SCHEDULE,HOMEWORK,MARKS"
        set(value) = prefs.edit().putString("dock_tabs_order", value).apply()

    var dashboardBlocksOrder: String?
        get() = prefs.getString("dashboard_blocks_order", null)
        set(value) {
            if (value == null) prefs.edit().remove("dashboard_blocks_order").apply()
            else prefs.edit().putString("dashboard_blocks_order", value).apply()
        }

    var drawerVisibleTabs: String
        get() = prefs.getString(
            "drawer_visible_tabs",
            "MEALS,MOSKVENOK,ATTENDANCE,CLASSMATES,CIRCLES,SOFT_SKILLS,WORKBOOK,PORTFOLIO,GIFTS,RATING,SETTINGS"
        ) ?: "MEALS,MOSKVENOK,ATTENDANCE,CLASSMATES,CIRCLES,SOFT_SKILLS,WORKBOOK,PORTFOLIO,GIFTS,RATING,SETTINGS"
        set(value) = prefs.edit().putString("drawer_visible_tabs", value).apply()

    var menuStyle: String
        get() = prefs.getString("menu_style", "NEW") ?: "NEW"
        set(value) = prefs.edit().putString("menu_style", value).apply()

    var migratedSoftSkillsDrawerV1: Boolean
        get() = prefs.getBoolean("migrated_soft_skills_drawer_v1", false)
        set(value) = prefs.edit().putBoolean("migrated_soft_skills_drawer_v1", value).apply()

    var migratedCollegeDrawerV1: Boolean
        get() = prefs.getBoolean("migrated_college_drawer_v1", false)
        set(value) = prefs.edit().putBoolean("migrated_college_drawer_v1", value).apply()

    var migratedCirclesDrawerV1: Boolean
        get() = prefs.getBoolean("migrated_circles_drawer_v1", false)
        set(value) = prefs.edit().putBoolean("migrated_circles_drawer_v1", value).apply()

    var migratedMoskvenokDrawerV1: Boolean
        get() = prefs.getBoolean("migrated_moskvenok_drawer_v1", false)
        set(value) = prefs.edit().putBoolean("migrated_moskvenok_drawer_v1", value).apply()

    var migratedWorkbookDrawerV1: Boolean
        get() = prefs.getBoolean("migrated_workbook_drawer_v1", false)
        set(value) = prefs.edit().putBoolean("migrated_workbook_drawer_v1", value).apply()

    var studyPeriodMode: String
        get() = prefs.getString("study_period_mode", "AUTO") ?: "AUTO"
        set(value) = prefs.edit().putString("study_period_mode", value).apply()

    var isSnowEnabled: Boolean
        get() = prefs.getBoolean("is_snow_enabled", false)
        set(value) = prefs.edit().putBoolean("is_snow_enabled", value).apply()

    var snowMode: String
        get() = prefs.getString("snow_mode", "HEADER") ?: "HEADER"
        set(value) = prefs.edit().putString("snow_mode", value).apply()

    var snowOverCards: Boolean
        get() = prefs.getBoolean("snow_over_cards", false)
        set(value) = prefs.edit().putBoolean("snow_over_cards", value).apply()

    var snowShape: String
        get() = prefs.getString("snow_shape", "CIRCLE") ?: "CIRCLE"
        set(value) = prefs.edit().putString("snow_shape", value).apply()

    var snowCustomCount: Int
        get() = prefs.getInt("snow_custom_count", 60)
        set(value) = prefs.edit().putInt("snow_custom_count", value).apply()

    var snowCustomSpeed: Float
        get() = prefs.getFloat("snow_custom_speed", 65f)
        set(value) = prefs.edit().putFloat("snow_custom_speed", value).apply()

    var snowCustomWind: Float
        get() = prefs.getFloat("snow_custom_wind", 25f)
        set(value) = prefs.edit().putFloat("snow_custom_wind", value).apply()

    var snowCustomSize: Float
        get() = prefs.getFloat("snow_custom_size", 1.0f)
        set(value) = prefs.edit().putFloat("snow_custom_size", value).apply()

    // ======================== Cache Storage ========================

    private fun saveJson(key: String, value: Any?) {
        if (value == null) {
            prefs.edit().remove(key).apply()
        } else {
            try {
                val json = gson.toJson(value)
                prefs.edit().putString(key, json).apply()
            } catch (_: Exception) {}
        }
    }

    private inline fun <reified T> getJson(key: String): T? {
        val json = prefs.getString(key, null) ?: return null
        return try {
            val type = object : TypeToken<T>() {}.type
            gson.fromJson<T>(json, type)
        } catch (_: Exception) {
            null
        }
    }

    var cachedProfile: StudentProfile?
        get() = getJson("cached_profile")
        set(value) = saveJson("cached_profile", value)

    var cachedScheduleToday: List<LessonScheduleItem>?
        get() {
            val json = prefs.getString("cached_schedule_today", null) ?: return null
            return try {
                val type = object : TypeToken<List<LessonScheduleItem>>() {}.type
                gson.fromJson(json, type)
            } catch (_: Exception) {
                null
            }
        }
        set(value) = saveJson("cached_schedule_today", value)

    var cachedScheduleTomorrow: List<LessonScheduleItem>?
        get() {
            val json = prefs.getString("cached_schedule_tomorrow", null) ?: return null
            return try {
                val type = object : TypeToken<List<LessonScheduleItem>>() {}.type
                gson.fromJson(json, type)
            } catch (_: Exception) {
                null
            }
        }
        set(value) = saveJson("cached_schedule_tomorrow", value)

    var cachedWeekSchedule: Map<String, List<LessonScheduleItem>>?
        get() {
            val json = prefs.getString("cached_week_schedule", null) ?: return null
            return try {
                val type = object : TypeToken<Map<String, List<LessonScheduleItem>>>() {}.type
                gson.fromJson(json, type)
            } catch (_: Exception) {
                null
            }
        }
        set(value) = saveJson("cached_week_schedule", value)

    var cachedHomeworkList: List<HomeworkItem>?
        get() = getJson("cached_homework_list")
        set(value) = saveJson("cached_homework_list", value)

    var cachedSubjectSummaries: List<SubjectSummary>?
        get() = getJson("cached_subject_summaries")
        set(value) = saveJson("cached_subject_summaries", value)

    var cachedGamificationProfile: GamificationProfile?
        get() = getJson("cached_gamification_profile")
        set(value) = saveJson("cached_gamification_profile", value)

    var cachedStarLeaders: List<StarLeaderItem>?
        get() = getJson("cached_star_leaders")
        set(value) = saveJson("cached_star_leaders", value)

    var cachedClassmates: List<ClassmateItem>?
        get() = getJson("cached_classmates")
        set(value) = saveJson("cached_classmates", value)

    var cachedWorks: List<WorkItem>?
        get() = getJson("cached_works")
        set(value) = saveJson("cached_works", value)

    var cachedRewards: List<RewardItem>?
        get() = getJson("cached_rewards")
        set(value) = saveJson("cached_rewards", value)

    var cachedProfileRewards: List<ProfileRewardItem>?
        get() = getJson("cached_profile_rewards")
        set(value) = saveJson("cached_profile_rewards", value)

    var cachedMealsBalance: MealsBalance?
        get() = getJson("cached_meals_balance")
        set(value) = saveJson("cached_meals_balance", value)

    var cachedRatingInfo: RatingInfo?
        get() = getJson("cached_rating_info")
        set(value) = saveJson("cached_rating_info", value)

    var cachedAcademicClassRanks: List<AcademicClassRankItem>?
        get() = getJson("cached_academic_ranks")
        set(value) = saveJson("cached_academic_ranks", value)

    var cachedAttendance: AttendanceSummary?
        get() = getJson("cached_attendance")
        set(value) = saveJson("cached_attendance", value)

    var cachedPeriodsSchedules: List<PeriodScheduleItemDTO>?
        get() = getJson("cached_periods_schedules")
        set(value) = saveJson("cached_periods_schedules", value)

    var cachedSoftSkillsPeriods: SoftSkillsPeriodsCache?
        get() = getJson("cached_soft_skills_periods")
        set(value) = saveJson("cached_soft_skills_periods", value)

    var cachedCorePeriods: List<CorePeriodItemDTO>?
        get() = getJson("cached_core_periods")
        set(value) = saveJson("cached_core_periods", value)

    var cachedPortfolioAchievements: List<PortfolioAchievementItem>?
        get() = getJson("cached_portfolio_achievements")
        set(value) = saveJson("cached_portfolio_achievements", value)

    var cachedPortfolioDiagnostics: List<PortfolioDiagnosticItem>?
        get() = getJson("cached_portfolio_diagnostics")
        set(value) = saveJson("cached_portfolio_diagnostics", value)

    var cachedGovExams: List<GovExamItem>?
        get() = getJson("cached_gov_exams")
        set(value) = saveJson("cached_gov_exams", value)

    var cachedEgeOgeExams: List<EgeOgeExamDTO>?
        get() = getJson("cached_ege_oge_exams")
        set(value) = saveJson("cached_ege_oge_exams", value)

    var cachedCollegeStudentCard: ru.mesh.expressive.data.remote.StudentCardDTO?
        get() = getJson("cached_college_student_card")
        set(value) = saveJson("cached_college_student_card", value)

    var cachedCollegeStudentCardQr: ru.mesh.expressive.data.remote.StudentCardQrDTO?
        get() = getJson("cached_college_student_card_qr")
        set(value) = saveJson("cached_college_student_card_qr", value)

    var cachedCollegeAttestations: Map<String, ru.mesh.expressive.data.remote.AttestationResponseDTO>?
        get() = getJson("cached_college_attestations")
        set(value) = saveJson("cached_college_attestations", value)

    var cachedEventsFeed: List<FeedEventItem>?
        get() {
            val json = prefs.getString("cached_events_feed", null) ?: return null
            return try {
                val type = object : TypeToken<List<FeedEventItem>>() {}.type
                gson.fromJson(json, type)
            } catch (_: Exception) {
                null
            }
        }
        set(value) = saveJson("cached_events_feed", value)

    // --- Настройки уведомлений об оценках ---
    var marksNotifyEnabled: Boolean
        get() = prefs.getBoolean("marks_notify_enabled", false)
        set(value) = prefs.edit().putBoolean("marks_notify_enabled", value).apply()

    var marksNotifyNew: Boolean
        get() = prefs.getBoolean("marks_notify_new", true)
        set(value) = prefs.edit().putBoolean("marks_notify_new", value).apply()

    var marksNotifyChanged: Boolean
        get() = prefs.getBoolean("marks_notify_changed", true)
        set(value) = prefs.edit().putBoolean("marks_notify_changed", value).apply()

    var marksNotifyPoint: Boolean
        get() = prefs.getBoolean("marks_notify_point", true)
        set(value) = prefs.edit().putBoolean("marks_notify_point", value).apply()

    var marksNotifyPointExpiring: Boolean
        get() = prefs.getBoolean("marks_notify_point_expiring", true)
        set(value) = prefs.edit().putBoolean("marks_notify_point_expiring", value).apply()

    var marksNotifyFinal: Boolean
        get() = prefs.getBoolean("marks_notify_final", true)
        set(value) = prefs.edit().putBoolean("marks_notify_final", value).apply()

    var marksNotifyBirthdays: Boolean
        get() = prefs.getBoolean("marks_notify_birthdays", true)
        set(value) = prefs.edit().putBoolean("marks_notify_birthdays", value).apply()

    var marksNotifyValues: Set<Int>
        get() {
            val raw = prefs.getString("marks_notify_values", "2,3,4,5") ?: "2,3,4,5"
            return raw.split(",").mapNotNull { it.trim().toIntOrNull() }.toSet()
        }
        set(value) {
            prefs.edit().putString("marks_notify_values", value.sorted().joinToString(",")).apply()
        }

    var marksNotifyShowDetails: Boolean
        get() = prefs.getBoolean("marks_notify_show_details", true)
        set(value) = prefs.edit().putBoolean("marks_notify_show_details", value).apply()

    var marksNotifyShowGpaDelta: Boolean
        get() = prefs.getBoolean("marks_notify_show_gpa_delta", true)
        set(value) = prefs.edit().putBoolean("marks_notify_show_gpa_delta", value).apply()

    var marksNotifyQuietHours: Boolean
        get() = prefs.getBoolean("marks_notify_quiet_hours", true)
        set(value) = prefs.edit().putBoolean("marks_notify_quiet_hours", value).apply()

    var marksNotifyIntervalMin: Int
        get() = prefs.getInt("marks_notify_interval_min", 2)
        set(value) = prefs.edit().putInt("marks_notify_interval_min", value).apply()

    var dashboardGpaScope: String
        get() = prefs.getString("dashboard_gpa_scope", "PERIOD") ?: "PERIOD"
        set(value) = prefs.edit().putString("dashboard_gpa_scope", value).apply()

    var marksNotifySeenIds: Set<String>
        get() {
            val ordered = prefs.getString("marks_notify_seen_ids_ordered", null)
            if (!ordered.isNullOrBlank()) {
                return ordered.split('\n').filter { it.isNotBlank() }.toCollection(LinkedHashSet())
            }
            return prefs.getStringSet("marks_notify_seen_ids", emptySet())?.toCollection(LinkedHashSet()) ?: linkedSetOf()
        }
        set(value) {
            val trimmed = value.filter { it.isNotBlank() }.takeLast(3000)
            prefs.edit()
                .putString("marks_notify_seen_ids_ordered", trimmed.joinToString("\n"))
                .apply()
        }

    var marksNotifyBaselineInitialized: Boolean
        get() = prefs.getBoolean("marks_notify_baseline_init", false)
        set(value) = prefs.edit().putBoolean("marks_notify_baseline_init", value).apply()

    var marksNotifyLastExpiringDate: String?
        get() = prefs.getString("marks_notify_last_expiring_date", null)
        set(value) = prefs.edit().putString("marks_notify_last_expiring_date", value).apply()

    var marksNotifyLastBirthdayDate: String?
        get() = prefs.getString("marks_notify_last_birthday_date", null)
        set(value) = prefs.edit().putString("marks_notify_last_birthday_date", value).apply()

    var eventsFeedSeenIds: Set<String>
        get() {
            val ordered = prefs.getString("events_feed_seen_ids_ordered", null)
            if (!ordered.isNullOrBlank()) {
                return ordered.split('\n').filter { it.isNotBlank() }.toCollection(LinkedHashSet())
            }
            return linkedSetOf()
        }
        set(value) {
            val trimmed = value.filter { it.isNotBlank() }.takeLast(500)
            prefs.edit()
                .putString("events_feed_seen_ids_ordered", trimmed.joinToString("\n"))
                .apply()
        }

    // --- Пользовательские кружки ---
    var customClubs: List<ru.mesh.expressive.data.model.CustomClubItem>
        get() = getJson("custom_clubs_json") ?: emptyList()
        set(value) = saveJson("custom_clubs_json", value)

    fun logout() {
        prefs.edit()
            .remove("auth_token")
            .remove("auth_cookies")
            .remove("cookie_session_login")
            .remove("profile_id")
            .remove("person_id")
            .remove("student_id")
            .remove("class_uid")
            .remove("class_unit_id")
            .remove("college_role_id")
            .remove("mos_access_token")
            .remove("mos_refresh_token")
            .remove("mesh_refresh_token")
            .remove("mos_id_session")
            .remove("oauth_client_is_college")
            .remove("oauth_code_verifier")
            .remove("oauth_state")
            .remove("epgu_user_id")
            .remove("epgu_session_id")
            .remove("epgu_access_token")
            .remove("epgu_refresh_token")
            .remove("epgu_ent_token")
            .remove("epgu_device_id")
            .remove("epgu_student_id")
            .remove("epgu_time_marker")
            .remove("epgu_client_secret")
            .remove("epgu_role")
            .remove("epgu_mdm_id")
            .remove("epgu_is_college")
            .remove("selected_child_id")
            .remove("is_parent_account")
            .remove("cached_children_list")
            .apply()
        RegionRegistry.setCollegeRoleId("32")
        clearCache()
    }

    fun clearCache() {
        prefs.edit()
            .remove("cached_profile")
            .remove("cached_schedule_today")
            .remove("cached_schedule_tomorrow")
            .remove("cached_week_schedule")
            .remove("cached_homework_list")
            .remove("cached_subject_summaries")
            .remove("cached_gamification_profile")
            .remove("cached_star_leaders")
            .remove("cached_classmates")
            .remove("cached_works")
            .remove("cached_rewards")
            .remove("cached_profile_rewards")
            .remove("cached_meals_balance")
            .remove("cached_rating_info")
            .remove("cached_academic_ranks")
            .remove("cached_attendance")
            .remove("cached_periods_schedules")
            .remove("cached_core_periods")
            .remove("cached_portfolio_achievements")
            .remove("cached_portfolio_diagnostics")
            .remove("cached_gov_exams")
            .remove("cached_ege_oge_exams")
            .remove("cached_college_student_card")
            .remove("cached_college_student_card_qr")
            .remove("cached_events_feed")
            .remove("events_feed_seen_ids_ordered")
            .remove("cached_college_attestations")
            .remove("marks_notify_seen_ids")
            .remove("marks_notify_seen_ids_ordered")
            .remove("marks_notify_baseline_init")
            .remove("marks_notify_last_expiring_date")
            .remove("marks_notify_last_birthday_date")
            .remove("has_server_rounding_limits")
            .remove("server_rounding_limit_3")
            .remove("server_rounding_limit_4")
            .remove("server_rounding_limit_5")
            .apply()
    }

    fun clear() {
        prefs.edit().clear().apply()
    }
}
