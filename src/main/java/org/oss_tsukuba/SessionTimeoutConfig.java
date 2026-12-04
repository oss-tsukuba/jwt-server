package org.oss_tsukuba;

import java.io.IOException;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler;
import org.springframework.stereotype.Component;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.servlet.http.HttpSessionEvent;
import jakarta.servlet.http.HttpSessionListener;

/*
 * A session is created by an unauthenticated request, for example, to
 * keep the request during the login.  Anyone can create sessions, and
 * they consume the memory until they expire.  Expire a session early
 * until the user logs in.
 */
@Component
public class SessionTimeoutConfig implements HttpSessionListener {

    private static final String TIMEOUT_ATTR = SessionTimeoutConfig.class.getName() + ".timeout";

    /* this should be long enough to log in to the identity provider */
    @Value("${jwt-server.login-timeout:600}")
    private int loginTimeout;

    @Override
    public void sessionCreated(HttpSessionEvent se) {
        HttpSession session = se.getSession();
        int timeout = session.getMaxInactiveInterval();

        // 0 or less means that the session never expires
        if (timeout <= 0 || timeout > loginTimeout) {
            session.setAttribute(TIMEOUT_ATTR, timeout);
            session.setMaxInactiveInterval(loginTimeout);
        }
    }

    /* restores the timeout of the session after the login */
    public class SuccessHandler extends SavedRequestAwareAuthenticationSuccessHandler {

        @Override
        public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response,
                Authentication authentication) throws ServletException, IOException {
            HttpSession session = request.getSession(false);

            if (session != null) {
                Object timeout = session.getAttribute(TIMEOUT_ATTR);

                if (timeout instanceof Integer) {
                    session.setMaxInactiveInterval((Integer) timeout);
                    session.removeAttribute(TIMEOUT_ATTR);
                }
            }

            super.onAuthenticationSuccess(request, response, authentication);
        }
    }

    public SuccessHandler successHandler() {
        return new SuccessHandler();
    }
}
