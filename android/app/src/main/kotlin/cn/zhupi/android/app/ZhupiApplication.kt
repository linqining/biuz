package cn.zhupi.android.app

import android.app.Application
import android.webkit.WebView
import android.content.Context
import cn.zhupi.android.app.settings.AppSettingsPersistence
import cn.zhupi.android.app.settings.AppSettingsStore
import cn.zhupi.android.connection.AppSession
import cn.zhupi.android.connection.ServerRegistryPersistence

/**
 * 应用壳：AppSession/AppSettings 应用级单例装配（iOS AppSession 挂 ZCodeMobileApp
 * 环境的对应物）。MainActivity/Compose 导航宿主经 `(application as ZhupiApplication)`
 * 取用。
 *
 * 服务器注册表持久化以 SharedPreferences 承接（iOS Keychain 对应物；ServerConfig
 * 编解码复用连接层 toJson/fromJson，本文件不自备第二种编解码）。
 * 偏好（开发者模式/语言）以独立 prefs 文件承接（iOS AppSettings UserDefaults 对应物；
 * 存档键与 iOS UserDefaults 键名对齐：settings.developerMode / AppleLanguages 词面档位）。
 */
class ZhupiApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        // 仅 debug：允许 DevTools 协议连 WebView（联调/自动化读 DOM 与截图用；release 不开）
        if (BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true)
        // G50 会话草稿持久化（web composerDraftStore 同构；VM 无 Context，应用级装配）
        cn.zhupi.android.app.ui.chat.ComposerDraftStore.init(this)
        // 批4 模型选择器「最近使用」（iOS composer.modelRecents.v1 同词面）
        cn.zhupi.android.app.ui.chat.ModelRecentsStore.init(this)
        // G42 界面字号缩放（web uiFontSize.ts 同词面；ZhupiFont getter 读乘数）
        cn.zhupi.android.app.ui.theme.UiFontScale.init(this)
        // F9 代码预览偏好全局容器（默认 12px，与外观/预览/Diff/Markdown 代码块同源）
        cn.zhupi.android.app.ui.theme.CodePreviewScale.init(this)
        // G18 prompt 历史（iOS cyclePromptHistory 同构——全局发送史 cap 50）
        cn.zhupi.android.app.ui.chat.PromptHistoryStore.init(this)
    }

    val appSettings: AppSettingsStore by lazy {
        AppSettingsStore(
            persistence = SharedPreferencesAppSettingsPersistence(this),
            // -ZCodeDevMode 启动参数（iOS ProcessInfo.arguments 对应物）：Android 无
            // 进程级 argv 等价面（E2E 基建落位时经 intent extras → 本构造参数接线，
            // AppSession.startupArguments 同词面契约），当前正式路径恒 false =
            // 开发者模式唯一入口是设置页品牌行连点 7 次（§5-17 默认简洁态）。
            developerModeStartupArgument = false,
        )
    }

    val appSession: AppSession by lazy {
        AppSession(
            registryPersistence = SharedPreferencesServerRegistryPersistence(this),
            // OAuth 账户凭据（iOS Keychain 对应物）：Keystore 加密后落 SharedPreferences。
            // 与服务器注册表是两套独立凭据，退出登录不互相清除。
            oauthPersistence = KeystoreOAuthCredentialPersistence(this),
            // 工作流运行镜像持久化（iOS wf.runs.mirror.<id> UserDefaults 同构）
            workflowMirrorStore = SharedPreferencesWorkflowMirrorStore(this),
        )
    }
}

/** iOS AppSettings 的 UserDefaults 面 → SharedPreferences（键名对齐 iOS 同名词面）。 */
internal class SharedPreferencesAppSettingsPersistence(context: Application) :
    AppSettingsPersistence {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun loadBoolean(key: String, default: Boolean): Boolean =
        prefs.getBoolean(key, default)

    override fun saveBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }

    override fun loadDeveloperMode(): Boolean = prefs.getBoolean(KEY_DEVELOPER_MODE, false)

    override fun saveDeveloperMode(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DEVELOPER_MODE, enabled).apply()
    }

    override fun loadLanguage(): String? = prefs.getString(KEY_LANGUAGE, null)

    override fun saveLanguage(raw: String?) {
        prefs.edit().putString(KEY_LANGUAGE, raw).apply()
    }

    override fun loadAppearance(): String? = prefs.getString(KEY_APPEARANCE, null)

    override fun saveAppearance(raw: String?) {
        prefs.edit().putString(KEY_APPEARANCE, raw).apply()
    }

    private companion object {
        const val PREFS_NAME = "cn.zhupi.android.settings"
        const val KEY_DEVELOPER_MODE = "settings.developerMode"
        const val KEY_LANGUAGE = "settings.language"
        const val KEY_APPEARANCE = "settings.appearance"
    }
}

/**
 * 服务器注册表持久化（Android Keystore AES-256-GCM 加密，防 token/passHash 明文落盘）。
 * 兼容平滑迁移：首次读到旧版明文 JSON 数组时解析并原位加密覆写；加密失败绝不回退明文落盘。
 */
internal class SharedPreferencesServerRegistryPersistence(context: Application) :
    ServerRegistryPersistence {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun loadServers(): List<cn.zhupi.android.connection.ServerConfig> {
        val raw = prefs.getString(KEY_SERVERS, null) ?: return emptyList()
        val plaintext = if (raw.startsWith(ENC_PREFIX)) {
            decrypt(raw.removePrefix(ENC_PREFIX)) ?: return emptyList()
        } else {
            // 旧版明文迁移：解析成功后立刻原位加密覆写
            raw
        }
        val json = try {
            cn.zhupi.android.protocol.JSONValue.parse(plaintext)
        } catch (_: cn.zhupi.android.protocol.JsonParseException) {
            return emptyList()
        }
        val parsed = json.arrayValue?.mapNotNull { item ->
            cn.zhupi.android.connection.ServerConfig.fromJson(item)
        } ?: emptyList()
        if (!raw.startsWith(ENC_PREFIX) && parsed.isNotEmpty()) {
            saveServers(parsed)
        }
        return parsed
    }

    override fun saveServers(servers: List<cn.zhupi.android.connection.ServerConfig>) {
        val encoded = cn.zhupi.android.protocol.JSONValue.Arr(servers.map { it.toJson() }).data
            ?.decodeToString() ?: return
        val encrypted = encrypt(encoded) ?: return
        prefs.edit().putString(KEY_SERVERS, ENC_PREFIX + encrypted).apply()
    }

    override fun loadSelectedId(): String? = prefs.getString(KEY_SELECTED, null)

    override fun saveSelectedId(id: String?) {
        prefs.edit().putString(KEY_SELECTED, id).apply()
    }

    private fun encrypt(plaintext: String): String? = runCatching {
        val cipher = javax.crypto.Cipher.getInstance(TRANSFORMATION)
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, secretKey())
        val ct = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        android.util.Base64.encodeToString(cipher.iv + ct, android.util.Base64.NO_WRAP)
    }.getOrNull()

    private fun decrypt(encoded: String): String? = runCatching {
        val blob = android.util.Base64.decode(encoded, android.util.Base64.NO_WRAP)
        if (blob.size <= IV_SIZE) return null
        val key = existingSecretKey() ?: return null
        val iv = blob.copyOfRange(0, IV_SIZE)
        val ct = blob.copyOfRange(IV_SIZE, blob.size)
        val cipher = javax.crypto.Cipher.getInstance(TRANSFORMATION)
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE, key, javax.crypto.spec.GCMParameterSpec(TAG_BITS, iv))
        String(cipher.doFinal(ct), Charsets.UTF_8)
    }.getOrNull()

    private fun existingSecretKey(): javax.crypto.SecretKey? {
        val ks = java.security.KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return (ks.getEntry(KEY_ALIAS, null) as? java.security.KeyStore.SecretKeyEntry)?.secretKey
    }

    private fun secretKey(): javax.crypto.SecretKey {
        existingSecretKey()?.let { return it }
        val gen = javax.crypto.KeyGenerator.getInstance(
            android.security.keystore.KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE,
        )
        gen.init(
            android.security.keystore.KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or
                    android.security.keystore.KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private companion object {
        const val PREFS_NAME = "cn.zhupi.android.serverRegistry"
        const val KEY_SERVERS = "server.configs.v1" // iOS KeychainStore.swift:167 同名键
        const val KEY_SELECTED = "server.selected.v1" // iOS KeychainStore.swift:168 同名键
        const val ENC_PREFIX = "enc:v1:"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "cn.zhupi.android.serverRegistry.aes256gcm"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
        const val TAG_BITS = 128
    }
}

/**
 * 工作流状态镜像 SharedPreferences 持久化（iOS `wf.runs.mirror.<id>` UserDefaults 同构）：
 * 仅存最近 4 条工作流运行 JSON 快照（由 RemoteConversationStore 截尾传入），冷启动未拉到新快照前即时水合。
 */
internal class SharedPreferencesWorkflowMirrorStore(context: Application) :
    cn.zhupi.android.store.WorkflowMirrorStore {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun save(conversationId: String, runs: List<cn.zhupi.android.protocol.JSONValue>) {
        val key = KEY_PREFIX + conversationId
        if (runs.isEmpty()) {
            prefs.edit().remove(key).apply()
            return
        }
        val encoded = cn.zhupi.android.protocol.JSONValue.Arr(runs).data?.decodeToString() ?: return
        prefs.edit().putString(key, encoded).apply()
    }

    override fun load(conversationId: String): List<cn.zhupi.android.protocol.JSONValue>? {
        val raw = prefs.getString(KEY_PREFIX + conversationId, null) ?: return null
        return runCatching {
            cn.zhupi.android.protocol.JSONValue.parse(raw).arrayValue
        }.getOrNull()
    }

    private companion object {
        const val PREFS_NAME = "cn.zhupi.android.workflowMirror"
        const val KEY_PREFIX = "wf.runs.mirror."
    }
}
