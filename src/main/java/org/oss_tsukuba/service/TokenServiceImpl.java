package org.oss_tsukuba.service;

import static org.oss_tsukuba.dao.Error.*;

import java.security.Principal;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;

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

    private static String EXP_CLAIM = "exp";

    static private SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");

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

                return df.format(Date.from(instant));
            } catch (ParseException | IllegalArgumentException e) {
                LogUtils.error(e.toString(), e);
            }

        }

        return date;
    }

    /*
     * The refresh token of a principal is used by nobody but the retrieval of
     * an access token with the stored token (/jwt), which replaces the stored
     * refresh token.  Thus the refresh token of the principal is still unused
     * as long as the stored (encrypted) refresh token is the same as when the
     * principal was authenticated or its tokens were stored.
     */
    private String getStoredToken(String user) {
        return tokenRepository.findById(new TokenKey(user, clientId))
                .map(token -> token.getRefreshToken()).orElse("");
    }

    private JSONObject refresh(String refreshToken) throws RestClientException, ParseException {
        ClientRegistration registration =
                clientRegistrationRepository.findByRegistrationId("oidc");

        String url = registration.getProviderDetails().getTokenUri();

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        MultiValueMap<String, String> params = new LinkedMultiValueMap<String, String>();
        params.add("grant_type", "refresh_token");
        params.add("client_id", clientId);
        params.add("refresh_token", refreshToken);
        params.add("client_secret", secret);
        HttpEntity<MultiValueMap<String, String>> request = new HttpEntity<MultiValueMap<String, String>>(params,
                headers);

        ResponseEntity<String> result = new RestTemplate().postForEntity(url, request, String.class);

        LogUtils.trace(result.getBody());

        return (JSONObject) new JSONParser().parse(result.getBody());
    }

    @Override
    public void rememberStoredToken(Principal principal) {
        String user = OidcUtil.getUserName(principal, userClaim);

        if (user != null && principal instanceof EnhancedOAuth2AuthenticationToken) {
            ((EnhancedOAuth2AuthenticationToken) principal).setStoredToken(getStoredToken(user));
        }
    }

    @Override
    public boolean getToken(Principal principal, Model model, boolean authenticated) {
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
                return true;
            }

            // Do not use a refresh token that may have been used already;
            // using it again makes the identity provider revoke the tokens
            // when refresh token rotation is enabled.
            String accessToken = oauth2token.getAccessToken().getTokenValue();
            String refreshToken = oauth2token.getRefreshToken().getTokenValue();
            Instant expiresAt = oauth2token.getAccessToken().getExpiresAt();

            Damm dmm = new Damm();

            String key = dmm.getPassphrase();
            String passphrase = key + dmm.damm32Encode(key.toCharArray());

            // serialized with the token refresh of the same user
            userLock.lock(user);
            try {
                if (!authenticated) {
                    if (!getStoredToken(user).equals(oauth2token.getStoredToken())) {
                        // The refresh token may have been used.
                        return false;
                    }

                    // The refresh token is unused.  Refresh the tokens to make
                    // sure that the login is still valid.
                    Instant requestedAt = Instant.now();
                    JSONObject js;

                    try {
                        js = refresh(refreshToken);
                    } catch (HttpClientErrorException.BadRequest e) {
                        // The login is not valid anymore.
                        LogUtils.info(String.format("User:%s needs to authenticate again (%s)", user, e.getMessage()));
                        return false;
                    } catch (RestClientException e) {
                        LogUtils.error(e.toString(), e);

                        model.addAttribute("error", 1);
                        errorRepository.save(new Error(user, "", "jwt-server", SERVER_DOWN));
                        return true;
                    }

                    accessToken = (String) js.get("access_token");
                    expiresAt = null;

                    if (js.get("expires_in") instanceof Number) {
                        expiresAt = requestedAt.plusSeconds(((Number) js.get("expires_in")).longValue());
                    }

                    if (js.get("refresh_token") != null) {
                        refreshToken = (String) js.get("refresh_token");
                        oauth2token.setRefreshToken(new OAuth2RefreshToken(refreshToken, requestedAt));
                    }
                }

                byte[] iv = CryptUtil.generateIV();
                byte[] enc1 = CryptUtil.encrypt(accessToken.getBytes(), key, iv);
                byte[] enc2 = CryptUtil.encrypt(refreshToken.getBytes(), key, iv);
                String storedToken = Base64.getEncoder().encodeToString(enc2);

                tokenRepository.save(new Token(user, clientId, Base64.getEncoder().encodeToString(enc1),
                        storedToken, Base64.getEncoder().encodeToString(iv)));

                oauth2token.setStoredToken(storedToken);

                LogUtils.info(String.format("User:%s changed passphrase from Web Browser", user));

                // save login time
                long loginAt = oauth2token.getAccessToken().getIssuedAt().getEpochSecond();
                tokenTimeRepository.save(new TokenTime(user, loginAt, 0));
            } catch (Exception e) {
                LogUtils.error(e.toString(), e);

                model.addAttribute("error", 2);
                errorRepository.save(new Error(user, "", "jwt-server", UNEXPECTED_ERROR));
                return true;
            } finally {
                userLock.unlock(user);
            }

            String expDate = getExpDate(accessToken);
            if (expDate.isEmpty() && expiresAt != null) {
                expDate = df.format(Date.from(expiresAt));
            }

            model.addAttribute("passphrase", passphrase);
            model.addAttribute("user", user);
            model.addAttribute("token", accessToken);
            model.addAttribute("exp", expDate);
        }

        return true;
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

        ResponseEntity<String> result = new RestTemplate().postForEntity(url, request, String.class);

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
                byte[] iv = CryptUtil.generateIV();
                byte[] enc1 = CryptUtil.encrypt(accessToken.getBytes(), key, iv);
                byte[] enc2 = CryptUtil.encrypt(refreshToken.getBytes(), key, iv);

                tokenRepository.save(new Token(user, clientId, Base64.getEncoder().encodeToString(enc1),
                        Base64.getEncoder().encodeToString(enc2), Base64.getEncoder().encodeToString(iv)));
            } catch (Exception e) {
                LogUtils.error(e.toString(), e);
            }

            return passphrase;
        }

        return null;
    }
}
