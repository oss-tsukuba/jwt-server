package org.oss_tsukuba.service;

import static org.oss_tsukuba.dao.Error.*;

import java.security.Principal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;

import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import org.json.simple.parser.ParseException;
import org.oss_tsukuba.dao.Error;
import org.oss_tsukuba.dao.ErrorRepository;
import org.oss_tsukuba.dao.Token;
import org.oss_tsukuba.dao.TokenKey;
import org.oss_tsukuba.dao.TokenRepository;
import org.oss_tsukuba.dao.TokenTime;
import org.oss_tsukuba.dao.TokenTimeRepository;
import org.oss_tsukuba.oauth2.EnhancedOAuth2AuthenticationToken;
import org.oss_tsukuba.utils.CryptUtil;
import org.oss_tsukuba.utils.Damm;
import org.oss_tsukuba.utils.DateUtil;
import org.oss_tsukuba.utils.OidcUtil;
import org.oss_tsukuba.utils.LogUtils;
import org.oss_tsukuba.utils.UserLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.stereotype.Service;
import org.springframework.ui.Model;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

@Service
public class TokenServiceImpl implements TokenService {

    @Autowired
    private RestTemplate restTemplate;

    @Autowired
    private TokenRepository tokenRepository;

    @Autowired
    private ErrorRepository errorRepository;

    @Autowired
    private TokenTimeRepository tokenTimeRepository;

    @Autowired
    private ClientRegistrationRepository clientRegistrationRepository;

    @Autowired
    private UserLock userLock;

    @Value("${spring.security.oauth2.client.registration.oidc.client-id}")
    private String clientId;

    @Value("${spring.security.oauth2.client.registration.oidc.client-secret}")
    private String secret;

    @Value("${user-claim:}")
    private String userClaim;

    /*
     * whether refresh token rotation is enabled on the identity provider,
     * which cannot be known by the JWT server
     */
    @Value("${jwt-server.refresh-token-rotation:false}")
    private boolean refreshTokenRotation;

    private static String EXP_CLAIM = "exp";

    private String getExpDate(String token) {
        String[] jwts = token.split("\\.");
        String date = "";

        if (jwts.length == 3) {
            try {
                String json = new String(Base64.getUrlDecoder().decode(jwts[1]), StandardCharsets.UTF_8);
                JSONObject jsonObj = (JSONObject) new JSONParser().parse(json);

                Number exp = (Number) jsonObj.get(EXP_CLAIM);
                if (exp == null) {
                    return date;
                }
                Instant instant = Instant.ofEpochSecond(exp.longValue());

                return DateUtil.format(instant);
            } catch (ParseException | IllegalArgumentException e) {
                LogUtils.error(e.toString(), e);
            }

        }

        return date;
    }

    private String getExpDate(String token, JSONObject response, Instant requestedAt) {
        String date = getExpDate(token);
        if (!date.isEmpty()) {
            return date;
        }
        Object expiresIn = response.get("expires_in");
        if (expiresIn instanceof Number) {
            Instant expiresAt = requestedAt.plusSeconds(((Number) expiresIn).longValue());
            return DateUtil.format(expiresAt);
        }
        return "";
    }

    /*
     * After the tokens of a principal are stored, its refresh token is used
     * by nobody but the retrieval of an access token with the stored token
     * (/jwt), which replaces the stored refresh token.  Thus the refresh
     * token of the principal has been used, if the stored (encrypted)
     * refresh token is not the same as when the tokens of the principal
     * were stored.
     *
     * This is not checked until the tokens of the principal are stored.
     * The refresh token issued at the login is not related to the stored
     * one, which comes from a previous login.
     *
     * This is checked only when jwt-server.refresh-token-rotation is true.
     * Without refresh token rotation, the used refresh token is still
     * valid, and the user should not be authenticated again.
     */
    private String getStoredToken(String user) {
        return tokenRepository.findById(new TokenKey(user, clientId))
                .map(token -> token.getRefreshToken()).orElse("");
    }

    @Override
    public void getToken(Principal principal, Model model, boolean refresh) {
        String jwt = null;

        if (principal instanceof EnhancedOAuth2AuthenticationToken) {
            EnhancedOAuth2AuthenticationToken oauth2token = (EnhancedOAuth2AuthenticationToken) principal;

            String user = OidcUtil.getUserName(principal, userClaim);

            if (oauth2token.getRefreshToken() == null) {
                // The identity provider did not issue a refresh token at login.
                model.addAttribute("error", 2);
                Error error = new Error(user, "", "jwt-server", UNEXPECTED_ERROR);
                errorRepository.save(error);

                LogUtils.error(String.format("No refresh token was issued for user %s."
                        + " Check the scope and the client settings of the identity provider.", user));
                return;
            }

            // Serialize the refresh and save with /jwt and /chpass for this user.
            userLock.lock(user);
            try {
                if (refresh && refreshTokenRotation && oauth2token.getStoredToken() != null
                        && !getStoredToken(user).equals(oauth2token.getStoredToken())) {
                    // The refresh token has been used.  Do not present it
                    // to the identity provider, which would take it as a
                    // reuse and revoke the tokens.  Authenticate again as in
                    // the case that the identity provider rejects it.
                    throw new OAuth2AuthorizationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_GRANT));
                }

                String rToken = oauth2token.getRefreshToken().getTokenValue();

                ClientRegistration registration =
                        clientRegistrationRepository.findByRegistrationId("oidc");

                String url = registration.getProviderDetails().getTokenUri();

                HttpHeaders headers = new HttpHeaders();
                headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
                MultiValueMap<String, String> params = new LinkedMultiValueMap<String, String>();
                params.add("grant_type", "refresh_token");
                params.add("client_id", clientId);
                params.add("refresh_token", rToken);
                params.add("client_secret", secret);
                HttpEntity<MultiValueMap<String, String>> request = new HttpEntity<>(params, headers);

                Instant requestedAt = Instant.now();
                ResponseEntity<String> result = refresh ? restTemplate.postForEntity(url, request, String.class) : null;

                if (result != null && result.getStatusCode() == HttpStatus.OK && result.hasBody()) {
                    jwt = result.getBody();
                } else if (refresh) {
                    model.addAttribute("error", 2);
                    Error error = new Error(user, "", "jwt-server", UNEXPECTED_ERROR);
                    errorRepository.save(error);

                    LogUtils.info(String.format("User error occured(%s, %s, %s)", error.getUser(), error.getError(),
                            error.getIpAddr()));
                }

                if (jwt != null || !refresh) {
                    String accessToken;
                    String refreshToken;
                    String expDate;

                    try {
                        JSONObject js = refresh ? (JSONObject) new JSONParser().parse(jwt) : null;
                        accessToken = refresh ? (String) js.get("access_token")
                                : oauth2token.getAccessToken().getTokenValue();
                        if (accessToken == null) {
                            LogUtils.error("no access token in the response of the identity provider");
                            model.addAttribute("error", 2);
                            errorRepository.save(new Error(user, "", "jwt-server", UNEXPECTED_ERROR));
                            return;
                        }
                        refreshToken = refresh ? (String) js.get("refresh_token") : rToken;
                        expDate = refresh ? getExpDate(accessToken, js, requestedAt) : getExpDate(accessToken);
                        if (!refresh && expDate.isEmpty() && oauth2token.getAccessToken().getExpiresAt() != null) {
                            expDate = DateUtil.format(oauth2token.getAccessToken().getExpiresAt());
                        }

                        if (refresh && refreshToken != null) {
                            oauth2token.setRefreshToken(
                                new OAuth2RefreshToken(refreshToken, Instant.now())
                            );
                        } else {
                            refreshToken = rToken;
                        }
                    } catch (ParseException e) {
                        LogUtils.error(e.toString(), e);
                        model.addAttribute("error", 2);
                        return;
                    }

                    Damm dmm = new Damm();

                    String key = dmm.getPassphrase();
                    String passphrase = key + dmm.damm32Encode(key.toCharArray());

                    try {
                        String enc1 = CryptUtil.encrypt(accessToken.getBytes(), key);
                        String enc2 = CryptUtil.encrypt(refreshToken.getBytes(), key);

                        tokenRepository.save(new Token(user, clientId, enc1, enc2, CryptUtil.NO_IV));

                        oauth2token.setStoredToken(enc2);

                        LogUtils.info(String.format("User:%s changed passphrase from Web Browser", user));

                        // save the time of the generation, which is displayed
                        // as the time the token was generated
                        long loginAt = Instant.now().getEpochSecond();
                        tokenTimeRepository.save(new TokenTime(user, loginAt, 0));

                    } catch (Exception e) {
                        // Do not display the passphrase, which is not usable.
                        LogUtils.error(String.format("Failed to store the tokens of user %s: %s", user, e), e);
                        model.addAttribute("error", 4);

                        try {
                            errorRepository.save(new Error(user, "", "jwt-server", UNEXPECTED_ERROR));
                        } catch (Exception e2) {
                            LogUtils.error(e2.toString(), e2);
                        }
                        return;
                    }

                    model.addAttribute("passphrase", passphrase);
                    model.addAttribute("user", user);
                    model.addAttribute("token", accessToken);
                    model.addAttribute("exp", expDate);
                }
            } catch (RestClientException e) {
                Error error;

                if (e instanceof HttpClientErrorException clientError
                        && clientError.getStatusCode() == HttpStatus.BAD_REQUEST) {
                    if (isInvalidGrant(clientError)) {
                        throw new OAuth2AuthorizationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_GRANT), e);
                    }
                    model.addAttribute("error", 3);
                    error = new Error(user, "", "jwt-server", UNAUTHORIZED);
                } else {
                    model.addAttribute("error", 1);
                    error = new Error(user, "", "jwt-server", SERVER_DOWN);
                }

                errorRepository.save(error);
                LogUtils.info(String.format("User error occured(%s, %s, %s)", error.getUser(), error.getError(),
                        error.getIpAddr()));
            } finally {
                userLock.unlock(user);
            }
        }
    }

    private boolean isInvalidGrant(HttpClientErrorException error) {
        try {
            return new JSONParser().parse(error.getResponseBodyAsString()) instanceof JSONObject json
                    && OAuth2ErrorCodes.INVALID_GRANT.equals(json.get("error"));
        } catch (ParseException e) {
            return false;
        }
    }

    @Override
    public String getToken(String user, String pass) {
        String jwt = null;

        ClientRegistration registration =
                clientRegistrationRepository.findByRegistrationId("oidc");

        String url = registration.getProviderDetails().getTokenUri();
        
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        MultiValueMap<String, String> params = new LinkedMultiValueMap<String, String>();
        params.add("grant_type", "password");
        params.add("client_id", clientId);
        params.add("username", user);
        params.add("password", pass);
        params.add("client_secret", secret);
        HttpEntity<MultiValueMap<String, String>> request = new HttpEntity<MultiValueMap<String, String>>(params,
                headers);

        ResponseEntity<String> result = restTemplate.postForEntity(url, request, String.class);

        HttpStatusCode responseHttpStatus = result.getStatusCode();

        if (responseHttpStatus.equals(HttpStatus.OK)) { // 200
            jwt = result.getBody();
        }

        if (jwt != null) {
            LogUtils.trace(jwt);

            String accessToken = null;
            String refreshToken = null;

            try {
                JSONObject js = (JSONObject) new JSONParser().parse(jwt);
                accessToken = (String) js.get("access_token");
                refreshToken = (String) js.get("refresh_token");
            } catch (ParseException e) {
                LogUtils.error(e.toString(), e);
            }

            Damm dmm = new Damm();

            String key = dmm.getPassphrase();
            String passphrase = key + dmm.damm32Encode(key.toCharArray());

            try {
                String enc1 = CryptUtil.encrypt(accessToken.getBytes(), key);
                String enc2 = CryptUtil.encrypt(refreshToken.getBytes(), key);

                tokenRepository.save(new Token(user, clientId, enc1, enc2, CryptUtil.NO_IV));
            } catch (Exception e) {
                LogUtils.error(e.toString(), e);
            }

            return passphrase;
        }

        return null;
    }
}
