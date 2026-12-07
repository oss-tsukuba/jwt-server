package org.oss_tsukuba;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.oss_tsukuba.dao.ErrorRepository;
import org.oss_tsukuba.dao.IssueRepository;
import org.oss_tsukuba.dao.Token;
import org.oss_tsukuba.dao.TokenKey;
import org.oss_tsukuba.dao.TokenRepository;
import org.oss_tsukuba.dao.TokenTimeRepository;
import org.oss_tsukuba.oauth2.EnhancedOAuth2AuthenticationToken;
import org.oss_tsukuba.service.TokenServiceImpl;
import org.oss_tsukuba.utils.CryptUtil;
import org.oss_tsukuba.utils.DateUtil;
import org.oss_tsukuba.utils.UserLock;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizationRequestRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseActions;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.servlet.view.InternalResourceViewResolver;
import org.springframework.web.util.UriComponentsBuilder;

class PassphraseControllerTest {
    private static final String USER = "user1";
    private static final String CLIENT = "test-client";
    private static final String AUTHORIZATION_URL = "https://idp.test/authorize";
    private static final String TOKEN_URL = "https://idp.test/token";
    private static final String CALLBACK = "/login/oauth2/code/oidc";

    private final TokenRepository tokens = mock(TokenRepository.class);
    private final IssueRepository issues = mock(IssueRepository.class);
    private final TokenServiceImpl tokenService = new TokenServiceImpl();
    private final PassphraseController controller = new PassphraseController();
    private final HttpSessionOAuth2AuthorizationRequestRepository authorizationRequests =
            new HttpSessionOAuth2AuthorizationRequestRepository();

    private MockRestServiceServer idp;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var registration = ClientRegistration.withRegistrationId("oidc")
                .clientId(CLIENT).clientSecret("test-secret")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .authorizationUri(AUTHORIZATION_URL).tokenUri(TOKEN_URL)
                .userNameAttributeName("sub").build();
        var clients = new InMemoryClientRegistrationRepository(registration);
        var restTemplate = new RestTemplate();
        idp = MockRestServiceServer.bindTo(restTemplate).build();

        ReflectionTestUtils.setField(tokenService, "restTemplate", restTemplate);
        ReflectionTestUtils.setField(tokenService, "tokenRepository", tokens);
        ReflectionTestUtils.setField(tokenService, "errorRepository", mock(ErrorRepository.class));
        ReflectionTestUtils.setField(tokenService, "tokenTimeRepository", mock(TokenTimeRepository.class));
        ReflectionTestUtils.setField(tokenService, "clientRegistrationRepository", clients);
        ReflectionTestUtils.setField(tokenService, "userLock", new UserLock());
        ReflectionTestUtils.setField(tokenService, "clientId", CLIENT);
        ReflectionTestUtils.setField(tokenService, "secret", "test-secret");
        ReflectionTestUtils.setField(tokenService, "userClaim", "sub");

        ReflectionTestUtils.setField(controller, "tokenService", tokenService);
        ReflectionTestUtils.setField(controller, "issueRepository", issues);
        ReflectionTestUtils.setField(controller, "userClaim", "sub");
        ReflectionTestUtils.setField(controller, "authorizationRequests", authorizationRequests);
        ReflectionTestUtils.setField(controller, "authorizationResolver",
                new DefaultOAuth2AuthorizationRequestResolver(clients, "/oauth2/authorization"));
        mvc = MockMvcBuilders.standaloneSetup(controller)
                .setViewResolvers(new InternalResourceViewResolver("/WEB-INF/views/", ".html"))
                .build();
    }

    @AfterEach
    void verifyIdpRequests() {
        idp.verify();
    }

    @ParameterizedTest
    @CsvSource({"false,previous-value", "true,current-value"})
    void generatesWhenRotationIsDisabledOrStoredTokenIsCurrent(boolean rotation, String sessionValue)
            throws Exception {
        var principal = signedIn("login-access", "login-refresh");
        principal.setStoredToken(sessionValue);
        var databaseToken = new Token(USER, CLIENT, "stored-access", "current-value", CryptUtil.NO_IV);
        when(tokens.findById(new TokenKey(USER, CLIENT))).thenReturn(Optional.of(databaseToken));
        ReflectionTestUtils.setField(tokenService, "refreshTokenRotation", rotation);
        expectRefresh("login-refresh").andRespond(withSuccess("""
                {"access_token":"new-access","refresh_token":"new-refresh","expires_in":3600}
                """, MediaType.APPLICATION_JSON));

        var result = mvc.perform(post("/passphrase").principal(principal))
                .andExpect(status().isOk())
                .andExpect(view().name("passphrase"))
                .andExpect(model().attribute("error", 0))
                .andReturn();

        assertStoredTokens(result, "new-access", "new-refresh");
        assertEquals("new-refresh", principal.getRefreshToken().getTokenValue());
    }

    @Test
    void redirectsWithoutRefreshingWhenRotationIsEnabledAndStoredTokenChanged() throws Exception {
        var principal = signedIn("login-access", "login-refresh");
        principal.setStoredToken("previous-value");
        when(tokens.findById(new TokenKey(USER, CLIENT)))
                .thenReturn(Optional.of(new Token(USER, CLIENT, "stored-access", "current-value", CryptUtil.NO_IV)));
        ReflectionTestUtils.setField(tokenService, "refreshTokenRotation", true);

        var result = mvc.perform(post("/passphrase").principal(principal))
                .andExpect(status().is3xxRedirection())
                .andReturn();

        assertTrue(result.getResponse().getRedirectedUrl().startsWith(AUTHORIZATION_URL + "?"));
        verify(tokens, never()).save(any());
        verify(issues, never()).save(any());
    }

    @Test
    void completesReauthorizationAndGeneratesOnlyOnceAfterInvalidGrant() throws Exception {
        expectRefresh("login-refresh").andRespond(withBadRequest()
                .contentType(MediaType.APPLICATION_JSON).body("{\"error\":\"invalid_grant\"}"));
        var initial = mvc.perform(post("/passphrase").principal(signedIn("login-access", "login-refresh")))
                .andExpect(status().is3xxRedirection())
                .andReturn();
        verify(tokens, never()).save(any());
        verify(issues, never()).save(any());

        var authorizationUrl = initial.getResponse().getRedirectedUrl();
        assertTrue(authorizationUrl.startsWith(AUTHORIZATION_URL + "?"));
        var query = UriComponentsBuilder.fromUriString(authorizationUrl).build().getQueryParams();
        assertEquals("http://localhost" + CALLBACK,
                URLDecoder.decode(query.getFirst("redirect_uri"), StandardCharsets.UTF_8));
        var session = (MockHttpSession) initial.getRequest().getSession(false);

        mvc.perform(get("/passphrase").session(session).principal(signedIn("login-access", "login-refresh")))
                .andExpect(view().name("redirect:menu"));
        verify(tokens, never()).save(any());

        var renewed = signedIn("authorized-access", "authorized-refresh");
        // Supply the authenticated principal at the point where Spring Security calls the success handler.
        var callback = new MockHttpServletRequest("GET", CALLBACK);
        callback.setSession(session);
        callback.setParameter("state", URLDecoder.decode(query.getFirst("state"), StandardCharsets.UTF_8));
        var response = new MockHttpServletResponse();
        assertEquals(callback.getParameter("state"), authorizationRequests.removeAuthorizationRequest(callback, response)
                .getState());
        assertTrue(controller.completeReauthorization(callback, response, renewed));
        assertEquals("/passphrase", response.getRedirectedUrl());

        var result = mvc.perform(get("/passphrase").session(session).principal(renewed))
                .andExpect(status().isOk())
                .andExpect(view().name("passphrase"))
                .andExpect(model().attribute("error", 0))
                .andExpect(model().attribute("exp", DateUtil.format(renewed.getAccessToken().getExpiresAt())))
                .andReturn();
        mvc.perform(get("/passphrase").session(session).principal(renewed))
                .andExpect(view().name("redirect:menu"));

        assertStoredTokens(result, "authorized-access", "authorized-refresh");
        verify(issues).save(any());
    }

    private ResponseActions expectRefresh(String refreshToken) {
        return idp.expect(requestTo(TOKEN_URL)).andExpect(method(HttpMethod.POST))
                .andExpect(content().formDataContains(Map.of(
                        "grant_type", "refresh_token", "refresh_token", refreshToken)));
    }

    private static EnhancedOAuth2AuthenticationToken signedIn(String accessToken, String refreshToken) {
        var roles = List.of(new SimpleGrantedAuthority("ROLE_USER"));
        var principal = new DefaultOAuth2User(roles, Map.of("sub", USER), "sub");
        Instant issuedAt = Instant.parse("2026-01-01T00:00:00Z");
        var access = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, accessToken,
                issuedAt, issuedAt.plusSeconds(3600));
        return new EnhancedOAuth2AuthenticationToken(principal, roles, "oidc", access,
                new OAuth2RefreshToken(refreshToken, issuedAt));
    }

    private void assertStoredTokens(MvcResult result, String accessToken, String refreshToken) throws Exception {
        var savedToken = ArgumentCaptor.forClass(Token.class);
        verify(tokens).save(savedToken.capture());
        var saved = savedToken.getValue();
        var attributes = result.getModelAndView().getModel();
        String passphrase = (String) attributes.get("passphrase");
        String key = passphrase.substring(0, passphrase.length() - 1);
        assertEquals(accessToken, attributes.get("token"));
        assertEquals(USER, saved.getUser());
        assertEquals(CLIENT, saved.getAudience());
        assertEquals(CryptUtil.NO_IV, saved.getIv());
        assertEquals(accessToken, decrypt(saved.getAccessToken(), key, saved.getIv()));
        assertEquals(refreshToken, decrypt(saved.getRefreshToken(), key, saved.getIv()));
    }

    private static String decrypt(String token, String key, String iv) throws Exception {
        return new String(CryptUtil.decrypt(token, key, iv), StandardCharsets.UTF_8);
    }
}
