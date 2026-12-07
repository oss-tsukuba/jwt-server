package org.oss_tsukuba;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.oss_tsukuba.dao.Error;
import org.oss_tsukuba.dao.ErrorRepository;
import org.oss_tsukuba.dao.IssueRepository;
import org.oss_tsukuba.dao.Token;
import org.oss_tsukuba.dao.TokenKey;
import org.oss_tsukuba.dao.TokenRepository;
import org.oss_tsukuba.utils.CryptUtil;
import org.oss_tsukuba.utils.Damm;
import org.oss_tsukuba.utils.UserLock;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestTemplate;

class JwtControllerTest {
    private static final String USER = "user1";
    private static final String CLIENT = "test-client";
    private static final String TOKEN_URL = "https://idp.test/token";
    private static final String KEY = "a".repeat(31);
    private static final String ACCESS_TOKEN = "stored-access";
    private static final String REFRESH_TOKEN = "stored-refresh";

    private final TokenRepository tokens = mock(TokenRepository.class);
    private final ErrorRepository errors = mock(ErrorRepository.class);
    private final IssueRepository issues = mock(IssueRepository.class);

    private MockRestServiceServer idp;
    private MockMvc mvc;
    private Token stored;

    @BeforeEach
    void setUp() throws Exception {
        var registration = ClientRegistration.withRegistrationId("oidc")
                .clientId(CLIENT).clientSecret("test-secret")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .authorizationUri("https://idp.test/authorize").tokenUri(TOKEN_URL).build();
        var restTemplate = new RestTemplate();
        idp = MockRestServiceServer.bindTo(restTemplate).build();

        var controller = new JwtController();
        controller.tokenRepository = tokens;
        controller.errorRepository = errors;
        ReflectionTestUtils.setField(controller, "issueRepository", issues);
        ReflectionTestUtils.setField(controller, "clientRegistrationRepository",
                new InMemoryClientRegistrationRepository(registration));
        ReflectionTestUtils.setField(controller, "restTemplate", restTemplate);
        ReflectionTestUtils.setField(controller, "userLock", new UserLock());
        ReflectionTestUtils.setField(controller, "clientId", CLIENT);
        ReflectionTestUtils.setField(controller, "secret", "test-secret");
        mvc = MockMvcBuilders.standaloneSetup(controller).build();

        stored = new Token(USER, CLIENT,
                CryptUtil.encrypt(ACCESS_TOKEN.getBytes(StandardCharsets.UTF_8), KEY),
                CryptUtil.encrypt(REFRESH_TOKEN.getBytes(StandardCharsets.UTF_8), KEY), CryptUtil.NO_IV);
        var tokenKey = new TokenKey(USER, CLIENT);
        when(tokens.findById(tokenKey)).thenReturn(Optional.of(stored));
        when(tokens.existsById(tokenKey)).thenReturn(true);
    }

    @AfterEach
    void verifyIdpRequests() {
        idp.verify();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("idpErrors")
    void jwtRecordsIdpErrorWithoutChangingStoredTokens(String scenario, ResponseCreator response, int errorType)
            throws Exception {
        String encryptedAccess = stored.getAccessToken();
        String encryptedRefresh = stored.getRefreshToken();
        idp.expect(requestTo(TOKEN_URL)).andExpect(method(HttpMethod.POST))
                .andExpect(content().formDataContains(Map.of(
                        "grant_type", "refresh_token", "refresh_token", REFRESH_TOKEN)))
                .andRespond(response);

        assertEquals("", callApi("/jwt", passphrase(KEY)));

        assertEquals(encryptedAccess, stored.getAccessToken());
        assertEquals(encryptedRefresh, stored.getRefreshToken());
        assertEquals(CryptUtil.NO_IV, stored.getIv());
        assertRecordedError(errorType);
    }

    private static Stream<Arguments> idpErrors() {
        return Stream.of(
                Arguments.of("IdP times out", withException(new SocketTimeoutException("test read timeout")),
                        Error.SERVER_DOWN),
                Arguments.of("IdP returns 5xx", withServerError(), Error.SERVER_DOWN),
                Arguments.of("IdP rejects the refresh token",
                        withBadRequest().contentType(MediaType.APPLICATION_JSON).body("{\"error\":\"invalid_grant\"}"),
                        Error.EXPIRED_ERROR),
                Arguments.of("IdP response omits the access token",
                        withSuccess("{\"refresh_token\":\"unused\"}", MediaType.APPLICATION_JSON),
                        Error.UNEXPECTED_ERROR));
    }

    @Test
    void chpassReencryptsTheSameTokensWithoutCallingTheIdp() throws Exception {
        String oldPassphrase = passphrase(KEY);
        String newPassphrase = callApi("/chpass", oldPassphrase);

        assertTrue(new Damm().damm32Check(newPassphrase.toCharArray()));
        assertNotEquals(oldPassphrase, newPassphrase);
        String newKey = newPassphrase.substring(0, newPassphrase.length() - 1);
        var savedToken = ArgumentCaptor.forClass(Token.class);
        verify(tokens).save(savedToken.capture());
        var saved = savedToken.getValue();
        assertEquals(USER, saved.getUser());
        assertEquals(CLIENT, saved.getAudience());
        assertEquals(CryptUtil.NO_IV, saved.getIv());
        assertEquals(ACCESS_TOKEN, decrypt(saved.getAccessToken(), newKey, saved.getIv()));
        assertEquals(REFRESH_TOKEN, decrypt(saved.getRefreshToken(), newKey, saved.getIv()));
        verify(issues).save(any());
    }

    @Test
    void chpassRejectsTheWrongPassphraseWithoutChangingStoredTokens() throws Exception {
        assertEquals("", callApi("/chpass", passphrase("b".repeat(31))));

        assertRecordedError(Error.DECRYPT_ERROR);
    }

    private String callApi(String path, String passphrase) throws Exception {
        return mvc.perform(post(path).param("user", USER).param("pass", passphrase))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private void assertRecordedError(int type) {
        var error = ArgumentCaptor.forClass(Error.class);
        verify(errors).save(error.capture());
        assertEquals(USER, error.getValue().getUser());
        assertEquals(type, error.getValue().getType());
        verify(tokens, never()).save(any());
        verify(issues, never()).save(any());
    }

    private static String passphrase(String key) {
        return key + new Damm().damm32Encode(key.toCharArray());
    }

    private static String decrypt(String token, String key, String iv) throws Exception {
        return new String(CryptUtil.decrypt(token, key, iv), StandardCharsets.UTF_8);
    }
}
