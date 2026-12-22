package com.autopanel.feature.login

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.autopanel.core.data.remote.AutoPanelRetrofitClient
import com.autopanel.core.data.security.CertificatePassword
import com.autopanel.core.data.security.CertificatePasswordException
import com.autopanel.core.data.session.AuthMode
import com.autopanel.core.data.session.SessionManager
import com.autopanel.core.data.session.SessionSnapshot
import com.autopanel.core.data.session.StoredAccount
import com.autopanel.core.domain.LoginClientCredentialsUseCase
import com.autopanel.core.domain.LoginTwoFactorUseCase
import com.autopanel.core.domain.LoginUseCase
import com.autopanel.core.domain.SaveCredentialsUseCase
import com.autopanel.core.model.LoginResult
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import javax.inject.Inject

@HiltViewModel
class LoginViewModel @Inject constructor(
    private val loginUseCase: LoginUseCase,
    private val loginTwoFactorUseCase: LoginTwoFactorUseCase,
    private val loginClientCredentialsUseCase: LoginClientCredentialsUseCase,
    private val saveCredentialsUseCase: SaveCredentialsUseCase,
    private val sessionManager: SessionManager,
    private val retrofitClient: AutoPanelRetrofitClient,
    @param:ApplicationContext private val context: Context
) : ViewModel() {

    private val _uiState = MutableStateFlow<LoginUiState>(LoginUiState.Idle)
    val uiState = _uiState.asStateFlow()

    private val _host = MutableStateFlow("")
    val host = _host.asStateFlow()

    private val _username = MutableStateFlow("")
    val username = _username.asStateFlow()

    private val _password = MutableStateFlow("")
    val password = _password.asStateFlow()

    private val _alias = MutableStateFlow("")
    val alias = _alias.asStateFlow()

    private val _rememberPassword = MutableStateFlow(false)
    val rememberPassword = _rememberPassword.asStateFlow()

    private val _useClientIdMode = MutableStateFlow(false)
    val useClientIdMode = _useClientIdMode.asStateFlow()

    private val _clientId = MutableStateFlow("")
    val clientId = _clientId.asStateFlow()

    private val _clientSecret = MutableStateFlow("")
    val clientSecret = _clientSecret.asStateFlow()

    private val _allowInsecureHttp = MutableStateFlow(false)
    val allowInsecureHttp = _allowInsecureHttp.asStateFlow()

    private val _twoFactorCode = MutableStateFlow("")
    val twoFactorCode = _twoFactorCode.asStateFlow()

    private val _twoFactorError = MutableStateFlow<String?>(null)
    val twoFactorError = _twoFactorError.asStateFlow()

    private val _certPath = MutableStateFlow<String?>(null)
    val certPath = _certPath.asStateFlow()

    private val _certPassword = MutableStateFlow("")
    val certPassword = _certPassword.asStateFlow()
    private val _certPasswordRejected = MutableStateFlow(false)
    val certPasswordRejected = _certPasswordRejected.asStateFlow()
    private val _hasSavedCertPassword = MutableStateFlow(false)
    val hasSavedCertPassword = _hasSavedCertPassword.asStateFlow()
    private var savedCertPassword: CertificatePassword? = null
        set(value) {
            field = value
            _hasSavedCertPassword.value = value != null
            _certPasswordRejected.value = false
        }

    private val _certFileName = MutableStateFlow("")
    val certFileName = _certFileName.asStateFlow()

    private val _customCaPath = MutableStateFlow<String?>(null)
    val customCaPath = _customCaPath.asStateFlow()

    private val _customCaFileName = MutableStateFlow("")
    val customCaFileName = _customCaFileName.asStateFlow()

    private val _isImportingCertificate = MutableStateFlow(false)
    val isImportingCertificate = _isImportingCertificate.asStateFlow()

    private val _isImportingCustomCa = MutableStateFlow(false)
    val isImportingCustomCa = _isImportingCustomCa.asStateFlow()

    private val _isSessionInitialized = MutableStateFlow(false)
    val isSessionInitialized = _isSessionInitialized.asStateFlow()

    private val _isLoadingSavedCredential = MutableStateFlow(false)
    val isLoadingSavedCredential = _isLoadingSavedCredential.asStateFlow()

    private var formTouched = false
    private var certificateImportJob: Job? = null
    private var customCaImportJob: Job? = null
    private var accountSelectionJob: Job? = null
    private var selectedAccount: StoredAccount? = null
    private val stagedCertificateFiles = mutableSetOf<String>()

    val accounts: StateFlow<List<StoredAccount>> = sessionManager.accountsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch {
            try {
                val session = sessionManager.getSession()
                if (!formTouched) {
                    _host.value = session.host.orEmpty()
                    _alias.value = session.alias.orEmpty()
                    _rememberPassword.value = session.rememberPassword
                    _allowInsecureHttp.value = session.allowInsecureHttp
                    setCertificateFiles(session.certPath, session.customCaPath)
                    savedCertPassword = session.certPassword.takeIf { session.certPath != null }
                    _useClientIdMode.value = session.authMode == AuthMode.CLIENT_CREDENTIALS
                    if (_useClientIdMode.value) {
                        _clientId.value = session.username.orEmpty()
                        _clientSecret.value = session.password.orEmpty()
                    } else {
                        _username.value = session.username.orEmpty()
                        _password.value = session.password.orEmpty()
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _uiState.value = LoginUiState.Error("无法读取安全登录信息，请重新输入")
            } finally {
                _isSessionInitialized.value = true
            }
        }
    }

    fun onHostChanged(value: String) {
        cancelRememberedCredentialLoad()
        formTouched = true
        _host.value = value
        if (!value.trim().startsWith("http://", ignoreCase = true)) {
            _allowInsecureHttp.value = false
        }
    }

    fun onUsernameChanged(value: String) {
        cancelRememberedCredentialLoad()
        formTouched = true
        _username.value = value
    }
    fun onPasswordChanged(value: String) {
        cancelRememberedCredentialLoad()
        formTouched = true
        _password.value = value
    }
    fun onAliasChanged(value: String) { formTouched = true; _alias.value = value }
    fun onRememberPasswordChanged(value: Boolean) {
        cancelRememberedCredentialLoad()
        formTouched = true
        _rememberPassword.value = value
    }
    fun onAllowInsecureHttpChanged(value: Boolean) { formTouched = true; _allowInsecureHttp.value = value }
    fun onUseClientIdModeChanged(value: Boolean) {
        cancelRememberedCredentialLoad()
        formTouched = true
        _useClientIdMode.value = value
    }
    fun onClientIdChanged(value: String) {
        cancelRememberedCredentialLoad()
        formTouched = true
        _clientId.value = value
    }
    fun onClientSecretChanged(value: String) {
        cancelRememberedCredentialLoad()
        formTouched = true
        _clientSecret.value = value
    }
    fun onTwoFactorCodeChanged(value: String) {
        _twoFactorCode.value = value
        _twoFactorError.value = null
    }
    fun onCertPasswordChanged(value: String) {
        formTouched = true
        savedCertPassword = null
        _certPassword.value = value
    }

    private fun setCertificateFiles(certPath: String?, caPath: String?) {
        savedCertPassword = null
        _certPassword.value = ""
        _certPath.value = certPath
        _certFileName.value = if (certPath == null) "" else "已配置客户端证书"
        _customCaPath.value = caPath
        _customCaFileName.value = if (caPath == null) "" else "已配置私有 CA"
    }

    fun selectAccount(account: StoredAccount) {
        accountSelectionJob?.cancel()
        certificateImportJob?.cancel()
        customCaImportJob?.cancel()
        setCertificateFiles(account.certPath, account.customCaPath)
        selectedAccount = account
        formTouched = true
        _host.value = account.host
        _alias.value = account.alias.orEmpty()
        _allowInsecureHttp.value = account.allowInsecureHttp
        _useClientIdMode.value = account.authMode == AuthMode.CLIENT_CREDENTIALS
        _password.value = ""
        _clientSecret.value = ""
        _rememberPassword.value = false
        if (_useClientIdMode.value) {
            _clientId.value = account.username
        } else {
            _username.value = account.username
        }
        _isLoadingSavedCredential.value = true
        accountSelectionJob = viewModelScope.launch {
            try {
                if (account.certPath != null) {
                    val saved = sessionManager.getRememberedCertificatePassword(account)
                    if (selectedAccount != account) return@launch
                    if (_certPath.value == account.certPath && _certPassword.value.isEmpty()) {
                        savedCertPassword = saved
                    }
                }
                val secret = sessionManager.getRememberedCredential(account)
                if (selectedAccount != account) return@launch
                if (account.authMode == AuthMode.CLIENT_CREDENTIALS) {
                    _clientSecret.value = secret.orEmpty()
                } else {
                    _password.value = secret.orEmpty()
                }
                _rememberPassword.value = secret != null
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (selectedAccount == account) {
                    _uiState.value = LoginUiState.Error("无法读取此账户的安全登录信息，请重新输入")
                }
            } finally {
                if (selectedAccount == account) {
                    _isLoadingSavedCredential.value = false
                }
            }
        }
    }

    fun canLogin(): Boolean {
        if (!_isSessionInitialized.value) return false
        if (_isLoadingSavedCredential.value) return false
        if (_uiState.value is LoginUiState.Loading) return false
        if (_isImportingCertificate.value || _isImportingCustomCa.value) return false
        val host = _host.value.trim()
        if (host.isBlank()) return false
        if (host.startsWith("http://", ignoreCase = true) && !_allowInsecureHttp.value) return false
        return if (_useClientIdMode.value) {
            _clientId.value.isNotBlank() && _clientSecret.value.isNotBlank()
        } else {
            _username.value.isNotBlank() && _password.value.isNotBlank()
        }
    }

    fun login() {
        if (_isLoadingSavedCredential.value || _uiState.value is LoginUiState.Loading) return
        val host = _host.value.trim().trimEnd('/')
        if (!host.startsWith("http://", true) && !host.startsWith("https://", true)) {
            _uiState.value = LoginUiState.Error("服务器地址必须以 http:// 或 https:// 开头")
            return
        }
        if (host.startsWith("http://", true) && !_allowInsecureHttp.value) {
            _uiState.value = LoginUiState.Error("HTTP 会明文传输凭据，请先明确允许不安全 HTTP")
            return
        }

        _uiState.value = LoginUiState.Loading
        viewModelScope.launch {
            try {
                certificateImportJob?.join()
                customCaImportJob?.join()
                if (!prepareLoginConnection(host)) {
                    _uiState.value = LoginUiState.Idle
                    return@launch
                }
                if (_useClientIdMode.value) loginByClientId(host) else loginByPassword(host)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _uiState.value = LoginUiState.Error(e.message ?: "登录配置失败")
            }
        }
    }

    private suspend fun prepareLoginConnection(host: String): Boolean {
        val path = _certPath.value
        val ca = _customCaPath.value
        val allowHttp = _allowInsecureHttp.value
        val saved = savedCertPassword
        val input = _certPassword.value
        fun stillCurrent() =
            host == _host.value.trim().trimEnd('/') && allowHttp == _allowInsecureHttp.value &&
                path == _certPath.value && ca == _customCaPath.value &&
                saved == savedCertPassword && input == _certPassword.value &&
                !_isLoadingSavedCredential.value && !_isImportingCertificate.value && !_isImportingCustomCa.value

        val password = when {
            path == null -> null
            input.isEmpty() -> saved
            else -> sessionManager.protectCertificatePassword(input.toCharArray())
        }
        if (!stillCurrent()) return false
        if (path != null || ca != null) {
            // Build and cache the candidate on IO without sending a request or replacing credentials.
            val candidate = SessionSnapshot(
                host = host,
                certPath = path,
                certPassword = password,
                customCaPath = ca,
                allowInsecureHttp = allowHttp,
                connectionRevision = sessionManager.currentSession.connectionRevision + 1L
            )
            try {
                retrofitClient.createApiService(host, candidate)
            } catch (failure: CertificatePasswordException) {
                if (!stillCurrent()) return false
                savedCertPassword = null
                _certPasswordRejected.value = true
                throw failure
            }
            if (!stillCurrent()) return false
        }
        sessionManager.configureConnection(host, path, password, ca, allowHttp)
        if (!stillCurrent()) return false
        savedCertPassword = password
        _certPassword.value = ""
        return true
    }

    private suspend fun loginByPassword(host: String) {
        when (val result = loginUseCase(_username.value, _password.value)) {
            is LoginResult.Success -> onLoginSuccess(host, result)
            is LoginResult.NeedTwoFactor -> {
                _uiState.value = LoginUiState.NeedTwoFactor(_username.value, _password.value)
            }
            is LoginResult.Error -> _uiState.value = LoginUiState.Error(result.message)
        }
    }

    private suspend fun loginByClientId(host: String) {
        when (val result = loginClientCredentialsUseCase(_clientId.value, _clientSecret.value)) {
            is LoginResult.Success -> onLoginSuccess(host, result)
            is LoginResult.NeedTwoFactor -> {
                _uiState.value = LoginUiState.Error("Client ID 登录不支持两步验证")
            }
            is LoginResult.Error -> _uiState.value = LoginUiState.Error(result.message)
        }
    }

    fun submitTwoFactor() {
        val code = _twoFactorCode.value.trim()
        if (code.isEmpty()) {
            _twoFactorError.value = "请输入验证码"
            return
        }
        val state = _uiState.value as? LoginUiState.NeedTwoFactor ?: return
        _uiState.value = LoginUiState.Loading

        viewModelScope.launch {
            when (val result = loginTwoFactorUseCase(state.username, state.password, code)) {
                is LoginResult.Success -> onLoginSuccess(_host.value.trim().trimEnd('/'), result)
                is LoginResult.NeedTwoFactor -> {
                    _twoFactorError.value = "仍需验证"
                    _uiState.value = LoginUiState.NeedTwoFactor(state.username, state.password)
                }
                is LoginResult.Error -> {
                    _twoFactorError.value = result.message
                    _uiState.value = LoginUiState.NeedTwoFactor(state.username, state.password)
                }
            }
        }
    }

    private suspend fun onLoginSuccess(host: String, result: LoginResult.Success) {
        val isClientCredentials = _useClientIdMode.value
        saveCredentialsUseCase(
            host = host,
            username = if (isClientCredentials) _clientId.value else _username.value,
            password = if (isClientCredentials) _clientSecret.value else _password.value,
            token = result.data.token.orEmpty(),
            alias = _alias.value.ifBlank { null },
            remember = _rememberPassword.value,
            allowInsecureHttp = _allowInsecureHttp.value,
            isClientCredentials = isClientCredentials
        )
        _uiState.value = LoginUiState.Success
    }

    fun backToPasswordLogin() {
        _twoFactorCode.value = ""
        _twoFactorError.value = null
        _uiState.value = LoginUiState.Idle
    }

    fun clearError() {
        _uiState.update { if (it is LoginUiState.Error) LoginUiState.Idle else it }
    }

    fun saveCertificate(uri: Uri) {
        formTouched = true
        certificateImportJob?.cancel()
        certificateImportJob = viewModelScope.launch {
            _isImportingCertificate.value = true
            try {
                val path = copyPrivateFile(
                    uri,
                    "cert/client_identity_${UUID.randomUUID()}.p12"
                )
                    ?: throw IllegalArgumentException("无法读取证书文件")
                _certPath.value?.takeIf(stagedCertificateFiles::contains)
                    ?.let { deletePrivateFile(it) }
                stagedCertificateFiles += path
                sessionManager.saveCertificate(path, null)
                savedCertPassword = null
                _certPassword.value = ""
                _certPath.value = path
                _certFileName.value = "已配置客户端证书"
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _uiState.value = LoginUiState.Error("证书保存失败，请检查文件权限和格式")
            } finally {
                _isImportingCertificate.value = false
            }
        }
    }

    fun clearCertificate() {
        certificateImportJob?.cancel()
        viewModelScope.launch {
            _certPath.value?.takeIf(stagedCertificateFiles::contains)
                ?.let { path ->
                    deletePrivateFile(path)
                    stagedCertificateFiles -= path
                }
            sessionManager.saveCertificate(null, null)
            _certPath.value = null
            savedCertPassword = null
            _certPassword.value = ""
            _certFileName.value = ""
        }
    }

    fun saveCustomCa(uri: Uri) {
        formTouched = true
        customCaImportJob?.cancel()
        customCaImportJob = viewModelScope.launch {
            _isImportingCustomCa.value = true
            try {
                val path = copyPrivateFile(
                    uri,
                    "cert/server_ca_${UUID.randomUUID()}.pem"
                )
                    ?: throw IllegalArgumentException("无法读取 CA 文件")
                _customCaPath.value?.takeIf(stagedCertificateFiles::contains)
                    ?.let { deletePrivateFile(it) }
                stagedCertificateFiles += path
                sessionManager.saveCustomCa(path)
                _customCaPath.value = path
                _customCaFileName.value = "已配置私有 CA"
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _uiState.value = LoginUiState.Error("私有 CA 保存失败，请检查文件权限和格式")
            } finally {
                _isImportingCustomCa.value = false
            }
        }
    }

    fun clearCustomCa() {
        customCaImportJob?.cancel()
        viewModelScope.launch {
            _customCaPath.value?.takeIf(stagedCertificateFiles::contains)
                ?.let { path ->
                    deletePrivateFile(path)
                    stagedCertificateFiles -= path
                }
            sessionManager.saveCustomCa(null)
            _customCaPath.value = null
            _customCaFileName.value = ""
        }
    }

    private suspend fun copyPrivateFile(uri: Uri, relativePath: String): String? =
        withContext(Dispatchers.IO) {
            val file = File(context.filesDir, relativePath)
            file.parentFile?.mkdirs()
            val input = context.contentResolver.openInputStream(uri) ?: return@withContext null
            input.use { source -> file.outputStream().use { output -> source.copyTo(output) } }
            file.absolutePath
        }

    private suspend fun deletePrivateFile(absolutePath: String) = withContext(Dispatchers.IO) {
        val certificateRoot = File(context.filesDir, "cert").canonicalFile
        val target = File(absolutePath).canonicalFile
        if (target.parentFile == certificateRoot) target.delete()
    }

    private fun cancelRememberedCredentialLoad() {
        selectedAccount = null
        accountSelectionJob?.cancel()
        accountSelectionJob = null
        _isLoadingSavedCredential.value = false
    }
}
