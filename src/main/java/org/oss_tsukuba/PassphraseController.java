package org.oss_tsukuba;

import java.io.IOException;
import java.io.Serializable;
import java.security.Principal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.oss_tsukuba.dao.Error;
import org.oss_tsukuba.dao.ErrorRepository;
import org.oss_tsukuba.dao.Issue;
import org.oss_tsukuba.dao.IssueRepository;
import org.oss_tsukuba.dao.TokenTime;
import org.oss_tsukuba.dao.TokenTimeRepository;
import org.oss_tsukuba.oauth2.EnhancedOAuth2AuthenticationToken;
import org.oss_tsukuba.service.TokenService;
import org.oss_tsukuba.utils.DateUtil;
import org.oss_tsukuba.utils.IssueUtil;
import org.oss_tsukuba.utils.OidcUtil;
import org.oss_tsukuba.utils.PropUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizationRequestRepository;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

@Controller
public class PassphraseController {

    private static final String REAUTHORIZATION = PassphraseController.class.getName() + ".reauthorization";

    private record Reauthorization(String state, String user, String principalName,
            AtomicReference<String> authorizedAccessToken) implements Serializable {
    }

    @Autowired
    private TokenService tokenService;

    @Autowired
    private ErrorRepository errorRepository;

    @Autowired
    private IssueRepository issueRepository;

    @Autowired
    private TokenTimeRepository tokenTimeRepository;

    @Autowired
    private DefaultOAuth2AuthorizationRequestResolver authorizationResolver;

    @Autowired
    private HttpSessionOAuth2AuthorizationRequestRepository authorizationRequests;

    @Value("${user-claim:}")
    private String userClaim;

    @Value("${replicated-jwt-servers:}")
    private String replicatedServers;

    private String version = PropUtils.getValue("version");

    private String getUserName(Principal principal) {
        String user = OidcUtil.getUserName(principal, userClaim);

        if (user == null) {
            // Without a user name nothing can be stored or looked up; show the error page.
            throw new IllegalStateException(String.format("User name is not available from the claim '%s'."
                    + " Check the user-claim property and the scope.",
                    "".equals(userClaim) ? "preferred_username" : userClaim));
        }

        return user;
    }

    @GetMapping(path = "/")
    public String getRoot(Model model) {

        return "redirect:menu";
    }

    @GetMapping(path = "/index")
    public String getIndex(Model model) {

        return "redirect:menu";
    }

    @GetMapping(path = "/menu")
    public String getMenu(Principal principal, Model model) {
        String user = getUserName(principal);

        model.addAttribute("version", version);

        Optional<TokenTime> opt = tokenTimeRepository.findById(user);
        TokenTime tokenTime = null;

        if (opt.isPresent()) {
            tokenTime = opt.get();
        }

        if (tokenTime == null ||
                tokenTime.getLogoutAt() != 0) {
            model.addAttribute("dipGen", true);
        } else {
            model.addAttribute("dipGen", false);
            Instant instant = Instant.ofEpochSecond(tokenTime.getLoginAt());
            model.addAttribute("date", DateUtil.format(instant));
        }

        return "menu";
    }

    @PostMapping(path = "/passphrase")
    public String getPassphrase(Principal principal, Model model, HttpServletRequest request,
            HttpServletResponse response) throws IOException {
        String user = getUserName(principal);

        try {
            return generatePassphrase(principal, user, model, request, true);
        } catch (OAuth2AuthorizationException e) {
            if (!OAuth2ErrorCodes.INVALID_GRANT.equals(e.getError().getErrorCode())
                    || !(principal instanceof EnhancedOAuth2AuthenticationToken token)) {
                throw e;
            }
            // The explicit-registration resolver defaults {action} to "authorize".
            HttpServletRequest loginRequest = new HttpServletRequestWrapper(request) {
                @Override
                public String getParameter(String name) {
                    return "action".equals(name) ? "login" : super.getParameter(name);
                }
            };
            var authorization = authorizationResolver.resolve(loginRequest, token.getAuthorizedClientRegistrationId());
            request.getSession().setAttribute(REAUTHORIZATION, new Reauthorization(
                    authorization.getState(), user, principal.getName(), new AtomicReference<>()));
            authorizationRequests.saveAuthorizationRequest(authorization, request, response);
            response.sendRedirect(authorization.getAuthorizationRequestUri());
            return null;
        }
    }

    boolean completeReauthorization(HttpServletRequest request, HttpServletResponse response,
            Authentication authentication) throws IOException {
        HttpSession session = request.getSession(false);
        if (session == null || !(session.getAttribute(REAUTHORIZATION) instanceof Reauthorization pending)
                || !pending.state().equals(request.getParameter("state"))
                || !(authentication instanceof EnhancedOAuth2AuthenticationToken token)
                || !pending.principalName().equals(token.getName())
                || !pending.user().equals(OidcUtil.getUserName(token, userClaim))
                || !pending.authorizedAccessToken().compareAndSet(null, token.getAccessToken().getTokenValue())) {
            return false;
        }
        response.sendRedirect(response.encodeRedirectURL(request.getContextPath() + "/passphrase"));
        return true;
    }

    @GetMapping(path = "/passphrase")
    public String getPassphraseAfterReauthorization(Principal principal, Model model, HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null && session.getAttribute(REAUTHORIZATION) instanceof Reauthorization pending
                && principal instanceof EnhancedOAuth2AuthenticationToken token) {
            String authorized = pending.authorizedAccessToken().get();
            // An empty marker keeps this request consumed even if the callback is repeated.
            if (token.getAccessToken().getTokenValue().equals(authorized)
                    && pending.authorizedAccessToken().compareAndSet(authorized, "")) {
                return generatePassphrase(principal, pending.user(), model, request, false);
            }
        }
        return "redirect:menu";
    }

    private String generatePassphrase(Principal principal, String user, Model model, HttpServletRequest request,
            boolean refresh) {
        model.addAttribute("error", 0);
        tokenService.getToken(principal, model, refresh);

        // the URL of the JWT server, which ends with "/"
        String uri = ServletUriComponentsBuilder.fromContextPath(request).path("/").toUriString();
        model.addAttribute("uri", "-s " + uri);

        String ipAddr = request.getRemoteAddr();
        String hostname = request.getRemoteHost();

        if (hostname.equals(ipAddr)) {
            hostname = "";
        }

        Issue issue = new Issue(user, ipAddr, hostname, Issue.PASSPHRASE);
        model.addAttribute("date", DateUtil.format(issue.getDate()));
        model.addAttribute("offset", OffsetDateTime.now().getOffset());

        model.addAttribute("redundancy", false);

        if (replicatedServers != null && !"".equals(replicatedServers)) {
            String[] servers = replicatedServers.split(" ");
            String otherUrl = "-s " + uri;
            boolean otherExist = false;

            for (String server: servers) {
                if (!uri.equals(server)) {
                    otherExist = true;
                    otherUrl += (" -s " + server);
                }
            }

            model.addAttribute("redundancy", otherExist);
            model.addAttribute("otherUrl", otherUrl);
        }

        // record the issue only when the tokens are stored
        if (Integer.valueOf(0).equals(model.getAttribute("error"))) {
            IssueUtil.udpateIssue(issueRepository, issue);
        }

        return "passphrase";
    }

    /* the page numbers displayed in the pagination bar */
    private static final int PAGE_RANGE = 5;

    private void addPageRange(Model model, Page<?> page) {
        int last = Math.max(page.getTotalPages() - 1, 0);
        int current = Math.min(page.getNumber(), last);

        model.addAttribute("pageFrom", Math.max(current - PAGE_RANGE, 0));
        model.addAttribute("pageTo", current + Math.min(PAGE_RANGE, last - current));
        model.addAttribute("pageLast", last);
    }

    @GetMapping(path = "/errors")
    public String getErrros(Principal principal, Model model, Pageable pageable) {
        String user = getUserName(principal);
        Page<Error> errors = errorRepository.findByUserOrderByIdDesc(pageable, user);
        model.addAttribute("page", errors);
        addPageRange(model, errors);
        model.addAttribute("errors", errors.getContent());
        model.addAttribute("url", "errors");
        model.addAttribute("offset", OffsetDateTime.now().getOffset());

        return "errors";
    }

    @GetMapping(path = "/issues")
    public String getIssues(Principal principal, Model model, Pageable pageable) {
        String user = getUserName(principal);
        Page<Issue> issues = issueRepository.findByUserOrderByDateDesc(pageable, user);
        model.addAttribute("page", issues);
        addPageRange(model, issues);
        model.addAttribute("issues", issues.getContent());
        model.addAttribute("url", "issues");
        model.addAttribute("offset", OffsetDateTime.now().getOffset());

        return "issues";
    }

}
