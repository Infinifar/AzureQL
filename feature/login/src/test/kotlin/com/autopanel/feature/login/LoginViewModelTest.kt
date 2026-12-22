package com.autopanel.feature.login

import android.content.Context
import app.cash.turbine.test
import com.autopanel.core.data.remote.AutoPanelRetrofitClient
import com.autopanel.core.data.security.CertificatePassword
import com.autopanel.core.data.security.CertificatePasswordException
import com.autopanel.core.data.security.TlsConfigurationException
import com.autopanel.core.data.session.AuthMode
import com.autopanel.core.data.session.SessionManager
import com.autopanel.core.data.session.SessionSnapshot
import com.autopanel.core.data.session.StoredAccount
import com.autopanel.core.domain.LoginClientCredentialsUseCase
import com.autopanel.core.domain.LoginTwoFactorUseCase
import com.autopanel.core.domain.LoginUseCase
import com.autopanel.core.domain.SaveCredentialsUseCase
import com.autopanel.core.model.LoginData
import com.autopanel.core.model.LoginResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LoginViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private val loginUseCase = mockk<LoginUseCase>()
    private val loginTwoFactorUseCase = mockk<LoginTwoFactorUseCase>()
    private val loginClientCredentialsUseCase = mockk<LoginClientCredentialsUseCase>()
    private val saveCredentialsUseCase = mockk<SaveCredentialsUseCase>()
    private val sessionManager = mockk<SessionManager>(relaxed = true)
    private val retrofitClient = mockk<AutoPanelRetrofitClient>(relaxed = true)
    private val context = mockk<Context>(relaxed = true)

    private lateinit var viewModel: LoginViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        coEvery { sessionManager.getSession() } returns SessionSnapshot()
        coEvery { sessionManager.getRememberedCredential(any()) } returns null
        coEvery { sessionManager.configureConnection(any(), any(), any(), any(), any()) } returns Unit
        everyAccounts()
        createViewModel()
        testDispatcher.scheduler.runCurrent()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `initial state is Idle`() = runTest(testDispatcher) {
        viewModel.uiState.test {
            assertEquals(LoginUiState.Idle, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `canLogin requires explicit consent for HTTP`() {
        fillPasswordForm("http://192.168.1.1:5700")
        assertFalse(viewModel.canLogin())

        viewModel.onAllowInsecureHttpChanged(true)
        assertTrue(viewModel.canLogin())
    }

    @Test
    fun `login with invalid host shows error`() = runTest(testDispatcher) {
        fillPasswordForm("not-a-url")

        viewModel.login()

        assertTrue(viewModel.uiState.value is LoginUiState.Error)
        assertTrue((viewModel.uiState.value as LoginUiState.Error).message.contains("http"))
    }

    @Test
    fun `login validates the candidate before saving and sending the first mTLS request`() = runTest(testDispatcher) {
        val certSession = SessionSnapshot(
            host = "https://panel.example.com",
            certPath = "/private/client.p12",
            certPassword = mockk<CertificatePassword>()
        )
        coEvery { sessionManager.getSession() } returns certSession
        createViewModel()
        testDispatcher.scheduler.runCurrent()
        assertEquals("", viewModel.certPassword.value)
        assertTrue(viewModel.hasSavedCertPassword.value)
        val replacement = mockk<CertificatePassword>()
        coEvery { sessionManager.protectCertificatePassword("new-password".toCharArray()) } returns replacement
        viewModel.onCertPasswordChanged("new-password")
        assertFalse(viewModel.hasSavedCertPassword.value)
        fillPasswordForm("https://panel.example.com")
        coEvery { loginUseCase.invoke("admin", "pass") } returns
            LoginResult.Success(LoginData(token = "token"))
        coEvery { saveCredentialsUseCase.invoke(any(), any(), any(), any(), any(), any(), any(), any()) } returns Unit

        viewModel.login()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("", viewModel.certPassword.value)
        assertTrue(viewModel.hasSavedCertPassword.value)
        coVerifyOrder {
            retrofitClient.createApiService("https://panel.example.com", match {
                it.certPath == certSession.certPath && it.certPassword == replacement
            })
            sessionManager.configureConnection(
                host = "https://panel.example.com",
                certPath = "/private/client.p12",
                certPassword = replacement,
                customCaPath = null,
                allowInsecureHttp = false
            )
            loginUseCase.invoke("admin", "pass")
        }
        assertEquals(LoginUiState.Success, viewModel.uiState.value)
    }

    @Test
    fun `wrong password is editable and only the corrected candidate is persisted`() = runTest(testDispatcher) {
        val host = "https://panel.example.com"
        val original = SessionSnapshot(host = host, certPath = "/client.p12", certPassword = mockk())
        val wrong = mockk<CertificatePassword>()
        val correct = mockk<CertificatePassword>()
        coEvery { sessionManager.getSession() } returns original
        coEvery { sessionManager.protectCertificatePassword("wrong".toCharArray()) } returns wrong
        coEvery { sessionManager.protectCertificatePassword("correct".toCharArray()) } returns correct
        coEvery { retrofitClient.createApiService(host, match { it.certPassword == wrong }) } throws
            CertificatePasswordException("mTLS 证书密码错误或文件已损坏")
        coEvery { loginUseCase("admin", "pass") } returns LoginResult.NeedTwoFactor("2FA")
        createViewModel()
        testDispatcher.scheduler.runCurrent()
        fillPasswordForm(host)
        viewModel.onCertPasswordChanged("wrong")
        viewModel.login()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(LoginUiState.Error("mTLS 证书密码错误或文件已损坏"), viewModel.uiState.value)
        assertEquals("wrong", viewModel.certPassword.value)
        assertFalse(viewModel.hasSavedCertPassword.value)
        assertTrue(viewModel.certPasswordRejected.value)
        coVerify(exactly = 0) { sessionManager.configureConnection(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { loginUseCase(any(), any()) }

        viewModel.onCertPasswordChanged("correct")
        assertFalse(viewModel.certPasswordRejected.value)
        viewModel.login()
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value is LoginUiState.NeedTwoFactor)
        assertTrue(viewModel.hasSavedCertPassword.value)
        assertEquals("", viewModel.certPassword.value)
        coVerify(exactly = 1) { sessionManager.configureConnection(host, original.certPath, correct, null, false) }
    }

    @Test
    fun `invalid saved password prompts for replacement but a CA error leaves the credential alone`() =
        runTest(testDispatcher) {
            val host = "https://panel.example.com"
            val session = SessionSnapshot(host = host, certPath = "/client.p12", certPassword = mockk())
            coEvery { sessionManager.getSession() } returns session
            coEvery { retrofitClient.createApiService(host, any()) } throws TlsConfigurationException("CA")
            createViewModel()
            testDispatcher.scheduler.runCurrent()
            viewModel.login()
            testDispatcher.scheduler.advanceUntilIdle()
            assertTrue(viewModel.hasSavedCertPassword.value)
            assertFalse(viewModel.certPasswordRejected.value)

            coEvery { retrofitClient.createApiService(host, any()) } throws CertificatePasswordException("密码错误")
            viewModel.login()
            testDispatcher.scheduler.advanceUntilIdle()
            assertFalse(viewModel.hasSavedCertPassword.value)
            assertTrue(viewModel.certPasswordRejected.value)
            coVerify(exactly = 0) { sessionManager.configureConnection(any(), any(), any(), any(), any()) }
        }

    @Test
    fun `an edit during certificate validation prevents an obsolete login`() = runTest(testDispatcher) {
        val host = "https://panel.example.com"
        val resume = CompletableDeferred<Unit>()
        coEvery { sessionManager.getSession() } returns SessionSnapshot(host = host, certPath = "/client.p12")
        coEvery { retrofitClient.createApiService(host, any()) } coAnswers {
            resume.await()
            mockk()
        }
        createViewModel()
        testDispatcher.scheduler.runCurrent()
        fillPasswordForm(host)
        viewModel.login()
        testDispatcher.scheduler.runCurrent()
        viewModel.onCertPasswordChanged("new input")
        resume.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(LoginUiState.Idle, viewModel.uiState.value)
        assertEquals("new input", viewModel.certPassword.value)
        coVerify(exactly = 0) { sessionManager.configureConnection(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { loginUseCase(any(), any()) }
    }

    @Test
    fun `saved certificate credentials follow account selection and never fill the editor`() =
        runTest(testDispatcher) {
            val account = StoredAccount(
                "https://panel.example.com", "admin",
                certPath = "/private/client.p12", customCaPath = "/private/ca.pem"
            )
            val encrypted = mockk<CertificatePassword>()
            coEvery { sessionManager.getRememberedCertificatePassword(account) } returns encrypted
            coEvery { sessionManager.getRememberedCredential(account) } returns "pass"
            coEvery { loginUseCase.invoke("admin", "pass") } returns LoginResult.Error("retry")
            viewModel.selectAccount(account)
            testDispatcher.scheduler.advanceUntilIdle()
            assertTrue(viewModel.hasSavedCertPassword.value)
            assertEquals("", viewModel.certPassword.value)
            repeat(2) {
                viewModel.login()
                testDispatcher.scheduler.advanceUntilIdle()
            }
            coVerify(exactly = 2) {
                sessionManager.configureConnection(account.host, account.certPath, encrypted, account.customCaPath, false)
            }
            coVerify(exactly = 0) { sessionManager.protectCertificatePassword(any()) }

            viewModel.selectAccount(StoredAccount("https://other.example.com", "other"))
            testDispatcher.scheduler.advanceUntilIdle()
            assertFalse(viewModel.hasSavedCertPassword.value)
            assertEquals(null, viewModel.certPath.value)
            assertEquals(null, viewModel.customCaPath.value)
        }

    @Test
    fun `password login success saves encrypted credential inputs`() = runTest(testDispatcher) {
        coEvery { loginUseCase.invoke("admin", "pass") } returns
            LoginResult.Success(LoginData(token = "test-token"))
        coEvery { saveCredentialsUseCase.invoke(any(), any(), any(), any(), any(), any(), any(), any()) } returns Unit
        fillPasswordForm("https://panel.example.com")

        viewModel.login()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify {
            saveCredentialsUseCase.invoke(
                host = "https://panel.example.com",
                username = "admin",
                password = "pass",
                token = "test-token",
                alias = null,
                remember = false,
                allowInsecureHttp = false,
                isClientCredentials = false
            )
        }
        assertEquals(LoginUiState.Success, viewModel.uiState.value)
    }

    @Test
    fun `client credentials login is connected to official token endpoint use case`() = runTest(testDispatcher) {
        coEvery { loginClientCredentialsUseCase.invoke("client", "secret") } returns
            LoginResult.Success(LoginData(token = "app-token"))
        coEvery { saveCredentialsUseCase.invoke(any(), any(), any(), any(), any(), any(), any(), any()) } returns Unit
        viewModel.onHostChanged("https://panel.example.com")
        viewModel.onUseClientIdModeChanged(true)
        viewModel.onClientIdChanged("client")
        viewModel.onClientSecretChanged("secret")

        viewModel.login()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify { loginClientCredentialsUseCase.invoke("client", "secret") }
        coVerify {
            saveCredentialsUseCase.invoke(
                host = "https://panel.example.com",
                username = "client",
                password = "secret",
                token = "app-token",
                alias = null,
                remember = false,
                allowInsecureHttp = false,
                isClientCredentials = true
            )
        }
    }

    @Test
    fun `login with 2FA transitions to NeedTwoFactor`() = runTest(testDispatcher) {
        coEvery { loginUseCase.invoke(any(), any()) } returns LoginResult.NeedTwoFactor("need 2fa")
        fillPasswordForm("https://panel.example.com")

        viewModel.login()
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is LoginUiState.NeedTwoFactor)
        assertEquals("admin", (state as LoginUiState.NeedTwoFactor).username)
    }

    @Test
    fun `login failure shows error state`() = runTest(testDispatcher) {
        coEvery { loginUseCase.invoke(any(), any()) } returns LoginResult.Error("bad credentials")
        fillPasswordForm("https://panel.example.com")

        viewModel.login()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(LoginUiState.Error("bad credentials"), viewModel.uiState.value)
    }

    @Test
    fun `selectAccount fills form fields and remembered password`() = runTest(testDispatcher) {
        val account = StoredAccount("https://10.0.0.1:5700", "root", "生产环境")
        coEvery { sessionManager.getRememberedCredential(account) } returns "saved-password"

        viewModel.selectAccount(account)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("https://10.0.0.1:5700", viewModel.host.value)
        assertEquals("root", viewModel.username.value)
        assertEquals("生产环境", viewModel.alias.value)
        assertEquals("saved-password", viewModel.password.value)
        assertTrue(viewModel.rememberPassword.value)
        assertFalse(viewModel.isLoadingSavedCredential.value)
    }

    @Test
    fun `selectAccount restores client secret for client credentials mode`() = runTest(testDispatcher) {
        val account = StoredAccount(
            host = "https://panel.example.com",
            username = "client-id",
            authMode = AuthMode.CLIENT_CREDENTIALS
        )
        coEvery { sessionManager.getRememberedCredential(account) } returns "saved-secret"

        viewModel.selectAccount(account)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(viewModel.useClientIdMode.value)
        assertEquals("client-id", viewModel.clientId.value)
        assertEquals("saved-secret", viewModel.clientSecret.value)
        assertEquals("", viewModel.password.value)
        assertTrue(viewModel.rememberPassword.value)
    }

    @Test
    fun `latest selected account owns delayed credential result`() = runTest(testDispatcher) {
        val delayed = StoredAccount("https://one.example.com", "first")
        val latest = StoredAccount("https://two.example.com", "second")
        val delayedSecret = CompletableDeferred<String?>()
        coEvery { sessionManager.getRememberedCredential(delayed) } coAnswers { delayedSecret.await() }
        coEvery { sessionManager.getRememberedCredential(latest) } returns "second-password"

        viewModel.selectAccount(delayed)
        testDispatcher.scheduler.runCurrent()
        viewModel.selectAccount(latest)
        testDispatcher.scheduler.advanceUntilIdle()
        delayedSecret.complete("stale-password")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("https://two.example.com", viewModel.host.value)
        assertEquals("second", viewModel.username.value)
        assertEquals("second-password", viewModel.password.value)
        assertFalse(viewModel.isLoadingSavedCredential.value)
    }

    @Test
    fun `empty 2FA code shows error`() {
        viewModel.submitTwoFactor()
        assertEquals("请输入验证码", viewModel.twoFactorError.value)
    }

    private fun createViewModel() {
        viewModel = LoginViewModel(
            loginUseCase = loginUseCase,
            loginTwoFactorUseCase = loginTwoFactorUseCase,
            loginClientCredentialsUseCase = loginClientCredentialsUseCase,
            saveCredentialsUseCase = saveCredentialsUseCase,
            sessionManager = sessionManager,
            retrofitClient = retrofitClient,
            context = context
        )
    }

    private fun fillPasswordForm(host: String) {
        viewModel.onHostChanged(host)
        viewModel.onUsernameChanged("admin")
        viewModel.onPasswordChanged("pass")
    }

    private fun everyAccounts() {
        io.mockk.every { sessionManager.accountsFlow } returns emptyFlow()
    }
}
