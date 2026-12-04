package org.oss_tsukuba.service;

import java.security.Principal;

import org.springframework.ui.Model;

public interface TokenService {

    /**
     * Remember the state of the stored token of the user of the principal, to
     * find out later whether the refresh token of the principal has been used.
     * Called when the principal is authenticated.
     */
    void rememberStoredToken(Principal principal);

    void getToken(Principal principal, Model model, boolean refresh);

    String getToken(String user, String pass);
}
