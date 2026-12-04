package org.oss_tsukuba;

import static org.oss_tsukuba.dao.Error.*;

import java.util.Optional;

import javax.crypto.AEADBadTagException;

import jakarta.servlet.http.HttpServletRequest;

import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import org.json.simple.parser.ParseException;
import org.oss_tsukuba.dao.Error;
import org.oss_tsukuba.dao.ErrorRepository;
import org.oss_tsukuba.dao.Issue;
import org.oss_tsukuba.dao.IssueRepository;
import org.oss_tsukuba.dao.Token;
import org.oss_tsukuba.dao.TokenKey;
import org.oss_tsukuba.dao.TokenRepository;
import org.oss_tsukuba.service.TokenService;
import org.oss_tsukuba.utils.CryptUtil;
import org.oss_tsukuba.utils.Damm;
import org.oss_tsukuba.utils.ErrorLimiter;
import org.oss_tsukuba.utils.IssueUtil;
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
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

@RestController
public class JwtController {

    @Autowired
    private RestTemplate restTemplate;

    @Autowired
    TokenRepository tokenRepository;

    @Autowired
    ErrorRepository errorRepository;

    @Autowired
    private IssueRepository issueRepository;

    @Autowired
    private TokenService tokenService;

    @Autowired
    private ClientRegistrationRepository clientRegistrationRepository;

    @Autowired
    private UserLock userLock;

    @Value("${spring.security.oauth2.client.registration.oidc.client-id}")
    private String clientId;

    @Value("${spring.security.oauth2.client.registration.oidc.client-secret}")
    private String secret;

    @Value("${jwt-server.passphrase:}")
    private String initialPassphrase;

    private boolean initPassphrase;

    /*
     * the errors of an address are recorded up to 30 times per minute.
     * the addresses are kept up to 10000.
     */
    private ErrorLimiter errorLimiter = new ErrorLimiter(30, 60 * 1000, 10000);

    public JwtController() {
        this.initPassphrase = false;
    }

    /*
     * Records an error, and returns null as the response.
     *
     * This is called for unauthenticated requests.  To prevent them from
     * exhausting the resources of the server,
     * - do not sleep.  It occupies a request thread.  The passphrase has
     *   155 bits of entropy, and a delay is not required against guessing.
     * - do not record an error of a user who does not have a passphrase.
     *   Anyone can specify any user name.
     * - limit the number of errors recorded for each client address.
     */
    private String error(String user, String ipAddr, String hostname, int type) {
        try {
            // check the user first, so that the requests for unknown
            // users do not consume the limit of the address
            if (tokenRepository.existsById(new TokenKey(user, clientId)) &&
                    errorLimiter.allow(ipAddr)) {
                Error error = new Error(user, ipAddr, hostname, type);
                errorRepository.save(error);

                LogUtils.info(String.format("User error occured(%s, %s, %s)", error.getUser(), error.getError(), error.getIpAddr()));
            }
        } catch (Exception e) {
            LogUtils.error(e.toString(), e);
        }

        return null;
    }

    /* a wrong passphrase is not worth a stack trace */
    private void logDecryptError(Exception e) {
        if (e instanceof AEADBadTagException) {
            LogUtils.debug(e.toString());
        } else {
            LogUtils.error(e.toString(), e);
        }
    }

    private String getJwt(String refreshToken) {
        String jwt = null;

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

        HttpEntity<MultiValueMap<String, String>> request = new HttpEntity<MultiValueMap<String, String>>(
                params, headers);

        try {
            ResponseEntity<String> result = restTemplate.postForEntity(url, request, String.class);

            HttpStatusCode responseHttpStatusCode = result.getStatusCode();

            if (responseHttpStatusCode.equals(HttpStatus.OK)) { // 200
                jwt = result.getBody();
            }
        } catch (HttpClientErrorException e) {
            LogUtils.error(e.toString(), e);
        }

        return jwt;
    }

    private String checkPassphrase(String user, String ipAddr, String hostname, char[] code) {
        Damm damm = new Damm();

        // 文字数の検査
        if (!damm.isValidLength(code)) {
            // error
            LogUtils.debug("length error");
            return error(user, ipAddr, hostname, LENGTH_ERROR);
        }

        // 文字の検査
        if (!damm.isValidChar(code)) {
            // error
            LogUtils.debug("character error");
            return error(user, ipAddr, hostname, CHARACTER_ERROR);
        }

        // check digit の検査
        if (!damm.damm32Check(code)) {
            // error
            LogUtils.debug("check digit error");
            return error(user, ipAddr, hostname, CHECK_DIGIT_ERROR);
        }

        return "ok";
    }

    @PostMapping("/init_jwt")
    public String initJwt(@RequestParam(name = "passphrase", required = true) String passphrase,
            @RequestParam(name = "user", required = true) String user,
            @RequestParam(name = "password", required = true) String password, HttpServletRequest request) {
        String ipAddr = request.getRemoteAddr();
        String hostname = request.getRemoteHost();

        if (initPassphrase || "".equals(initialPassphrase)) {
            return null;
        }

        char[] code = passphrase.toCharArray();

        String ok = checkPassphrase(user, ipAddr, hostname, code);

        if (ok == null) {
            return null;
        }

        if (passphrase.equals(initialPassphrase)) {
            String newPassphrase = tokenService.getToken(user, password);

            if (newPassphrase != null) {

                initPassphrase = true;

                return newPassphrase;
            }
        }

        return null;
    }

    @PostMapping("/chpass")
    public String changePassphrase(@RequestParam(name = "user", required = true) String user,
            @RequestParam(name = "pass", required = true) String pass, HttpServletRequest request) {
        String ipAddr = request.getRemoteAddr();
        String hostname = request.getRemoteHost();

        if (hostname.equals(ipAddr)) {
            hostname = "";
        }

        char[] code = pass.toCharArray();

        String ok = checkPassphrase(user, ipAddr, hostname, code);

        if (ok == null) {
            return null;
        }

        String newPassphrase = null;

        // decrypt; serialized with the token refresh of the same user
        userLock.lock(user);
        try {
            String key = pass.substring(0, pass.length() - 1);
            Optional<Token> optional = tokenRepository.findById(new TokenKey(user, clientId));
            if (optional.isEmpty()) {
                // unknown user, or no passphrase is issued
                return error(user, ipAddr, hostname, DECRYPT_ERROR);
            }
            Token passphrase = optional.get();

            // refresh token
            byte[] byteRefresh = CryptUtil.decrypt(passphrase.getRefreshToken(), key, passphrase.getIv());

            // access token
            byte[] byteAccess = CryptUtil.decrypt(passphrase.getAccessToken(), key, passphrase.getIv());


            Damm dmm = new Damm();

            String newKey = dmm.getPassphrase();
            newPassphrase = newKey + dmm.damm32Encode(newKey.toCharArray());

            String enc1 = CryptUtil.encrypt(byteAccess, newKey);
            String enc2 = CryptUtil.encrypt(byteRefresh, newKey);

            tokenRepository.save(new Token(user, clientId, enc1, enc2, CryptUtil.NO_IV));

            LogUtils.info(String.format("User:%s changed passphrase from %s", user, ipAddr));
        } catch (Exception e) {
            logDecryptError(e);
            return error(user, ipAddr, hostname, DECRYPT_ERROR);
        } finally {
            userLock.unlock(user);
        }

        Issue issue = new Issue(user, ipAddr, hostname, Issue.CHANGE_PASSPHRASE);
        IssueUtil.udpateIssue(issueRepository, issue);

        return newPassphrase;
    }

    @PostMapping("/jwt")
    public String getJwt(@RequestParam(name = "user", required = true) String user,
            @RequestParam(name = "pass", required = true) String pass, HttpServletRequest request) {
        String ipAddr = request.getRemoteAddr();
        String hostname = request.getRemoteHost();

        if (hostname.equals(ipAddr)) {
            // 名前が引けない場合は空文字列にする。
            hostname = "";
        }

        String accessToken = null;

        char[] code = pass.toCharArray();

        String ok = checkPassphrase(user, ipAddr, hostname, code);

        if (ok == null) {
            return null;
        }

        // decrypt, refresh and store; serialized per user, since a refresh
        // token can be used only once with refresh token rotation
        userLock.lock(user);
        try {
            String key = pass.substring(0, pass.length() - 1);
            Optional<Token> optional = tokenRepository.findById(new TokenKey(user, clientId));
            if (optional.isEmpty()) {
                // unknown user, or no passphrase is issued
                return error(user, ipAddr, hostname, DECRYPT_ERROR);
            }
            Token passphrase = optional.get();

            // refresh token
            byte[] byteRefresh = CryptUtil.decrypt(passphrase.getRefreshToken(), key, passphrase.getIv());
            String refreshToken = new String(byteRefresh);

            // get JWT
            String jwt;
            try {
                jwt = getJwt(refreshToken);
            } catch (ResourceAccessException | HttpServerErrorException e) {
                // cannot connect to the identity provider, timed out,
                // or a server error.  the stored tokens are not modified
                LogUtils.error(e.toString());
                return error(user, ipAddr, hostname, SERVER_DOWN);
            }

            if (jwt != null) {
                try {
                    JSONObject js = (JSONObject) new JSONParser().parse(jwt);
                    accessToken = (String) js.get("access_token");
                    String newRefreshToken = (String) js.get("refresh_token");
                    if (newRefreshToken != null) {
                        refreshToken = newRefreshToken;
                    }
                } catch (ParseException e) {
                    LogUtils.error(e.toString(), e);
                }

                if (accessToken == null) {
                    // do not record this as an issue of an access token
                    LogUtils.error("no access token in the response of the identity provider");
                    return error(user, ipAddr, hostname, UNEXPECTED_ERROR);
                }

                try {
                    String enc1 = CryptUtil.encrypt(accessToken.getBytes(), key);
                    String enc2 = CryptUtil.encrypt(refreshToken.getBytes(), key);

                    passphrase.setAccessToken(enc1);
                    passphrase.setRefreshToken(enc2);
                    passphrase.setIv(CryptUtil.NO_IV);

                    tokenRepository.save(passphrase);
                } catch (Exception e) {
                    // The access token is still returned, since it is
                    // valid.  With refresh token rotation, the stored
                    // refresh token has been used, and the next request
                    // fails until the token is re-generated.
                    LogUtils.error(String.format("Failed to store the refreshed tokens of user %s."
                            + " With refresh token rotation, the token needs to be re-generated: %s", user, e), e);
                    error(user, ipAddr, hostname, UNEXPECTED_ERROR);
                }
            } else {
                return error(user, ipAddr, hostname, EXPIRED_ERROR);
            }
        } catch (Exception e) {
            logDecryptError(e);
            return error(user, ipAddr, hostname, DECRYPT_ERROR);
        } finally {
            userLock.unlock(user);
        }

        Issue issue = new Issue(user, ipAddr, hostname, Issue.TOKEN);
        IssueUtil.udpateIssue(issueRepository, issue);

        return accessToken;
    }
}
