package org.oss_tsukuba.service;

import java.security.Principal;

import org.springframework.ui.Model;

public interface TokenService {

    /**
     * Remember the state of the stored token of the user of the principal, to
     * find out later whether the refresh token of the principal is still
     * unused.  Called when the principal is authenticated.
     */
    void rememberStoredToken(Principal principal);

    /**
     * Store the tokens of the principal with a new passphrase.
     *
     * @param authenticated whether the tokens of the principal have just been
     *     issued by an authentication for this generation
     * @return false when nothing is done since the refresh token of the
     *     principal may have been used already; authenticate again
     */
    boolean getToken(Principal principal, Model model, boolean authenticated);

    String getToken(String user, String pass);
}
