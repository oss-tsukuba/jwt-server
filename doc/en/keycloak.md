# Keycloak Settings

This document describes the minimum settings to use Keycloak with the JWT server. Keycloak is assumed to be already installed and available.

Log in as an administrator to configure it.

## Create a realm

Create a realm "hpci" by "Create realm".

## Create a client

Create a client "hpci-jwt-server" in the realm "hpci". It is recommended to turn on "Client authentication" to make it a confidential client (set "Access Type" to confidential in older versions of Keycloak).

Specify the redirect URI of the JWT server in "Valid redirect URIs". It is `https://jwt-server.example.org/login/oauth2/code/oidc` when the URL of the JWT server is `https://jwt-server.example.org/`. If it is not specified, the login fails with an `Invalid parameter: redirect_uri` error.

Specify the URL of the JWT server in "Valid post logout redirect URIs". It is `https://jwt-server.example.org` when the URL of the JWT server is `https://jwt-server.example.org/`. If it is not specified, the value of "Valid redirect URIs" is used, but it does not match the redirect URI above, so "IdP Logout" fails with an `Invalid redirect uri` error at Keycloak, and the user is not logged out of Keycloak.

## Create users

Create users by the "Users" menu if necessary.

## When refresh token rotation is enabled

When "Revoke Refresh Token" is enabled in "Realm settings" → "Tokens" of the realm, a refresh token becomes invalid once it is used, and a new refresh token is issued for each retrieval of an access token. The JWT server stores the new refresh token, so it can be used with this setting.

The token operations for the same user run one at a time within a JWT server.

Generating a passphrase in the browser first uses the refresh token in the session. If the IdP returns `invalid_grant`, for example because jwt-agent or jwt-logon has already used the token, the JWT server starts the authorization flow, and stores the new tokens after successful authentication.

The tokens can be generated in this way, but the IdP treats the used refresh token as reuse. Keycloak records a `REFRESH_TOKEN_ERROR` event and revokes the tokens issued by that login each time. To avoid it, specify `jwt-server.refresh-token-rotation=true` in `application.properties` of the JWT server when the rotation is enabled. Then, if the refresh token in the session is known to have been used, because the stored token has been changed since the browser session stored it, the JWT server starts the authorization flow without sending the token. Do not specify it when the rotation is not enabled. If specified, the user is authenticated again without need each time a token is re-generated after jwt-agent or jwt-logon retrieved an access token.

In a redundant setup where the database replication is delayed or stopped, multiple JWT servers may send the same refresh token. When Keycloak detects the reuse, the tokens issued by that login may be revoked. Re-generate the passphrase to obtain new tokens.

For this reason, it is recommended not to enable refresh token rotation when the JWT servers are redundant. Without the rotation, a refresh token that has already been used remains valid until it expires, so a JWT server whose database is behind can still retrieve access tokens. If the replication stops for longer than the lifetime of the refresh token, the retrievals of the tokens on that server fail, but they succeed again when the replication resumes and the stored token is updated.

## Change the scopes of the token for each user

Set a scope for each role, and assign the roles to each user.
The following is an example that sets Scope: scope-1 for Role: role-1, and assigns it to User: user1.

1.  **Create a realm role**

    -   `Realm roles` → `Create role`
    -   Create `role-1`

2.  **Create a client scope**

    -   `Client scopes` → `Create client scope`
    -   Create `scope-1`
    -   Protocol: `OpenID Connect`

3.  **Associate the client scope with the role**

    -   `Client scopes` → `scope-1` → `Scope`
    -   Assign `role-1` by `Assign role`

4.  **Turn on Include in token scope (important)**

    -   `Client scopes` → `scope-1` → `Settings`
    -   `Include in token scope` → **ON**

    If it is OFF, `scope-1` is not included in the `scope` claim of the
    access token even if the role is evaluated correctly.

5.  **Associate the client scope with the client as Optional**

    -   `Clients` → the client → `Client scopes`
    -   Add `scope-1`
    -   Assigned type: **Optional**

6.  **Associate the user with the role**

    -   `Users` → `user1` → `Role mapping` → `Assign role`
    -   Assign `role-1`
