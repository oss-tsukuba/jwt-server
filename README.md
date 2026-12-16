# JWT server

JWT server is a web application that stores refresh tokens of OAuth2 securely, and provides the access token using [jwt-agent](https://github.com/oss-tsukuba/jwt-agent.git) and [jwt-logon](https://github.com/oss-tsukuba/jwt-logon.git). The JWT server works with an OpenID Connect (OIDC) identity provider.  This document uses Keycloak as an example.

When you log in to the JWT server, access information will be provided, which includes a user name and passphrase to retrieve an access token by `jwt-agent` or `jwt-logon`.

JWT servers can be redundant using DBMS multi-source replication.  When `jwt-agent` or `jwt-logon` specifies multiple redundant JWT servers, an active JWT server is automatically selected.

# Documentation

 - [Release notes](RELNOTE.md)
 - Step-by-step installation on Rocky Linux 9: [English](doc/en/installation.md), [Japanese](doc/ja/installation.md)
 - Keycloak settings: [English](doc/en/keycloak.md), [Japanese](doc/ja/keycloak.md)
 - Redundant JWT servers: [English](doc/en/redundancy.md), [Japanese](doc/ja/redundancy.md)

# System Requirements

 - OpenID Connect (OIDC) identity provider, such as [Keycloak](https://www.keycloak.org/)
 - Web Application Server
 - DBMS (MySQL/MariaDB)

# Build Requirements

- JDK (17 or later)
- Apache Maven (3.6.3 or later)

# Build jwt-server war file

## Set up property file

Change `src/main/resources/application.properties` for your environment.

### Identity provider settings (OIDC)

Register a confidential client on the identity provider (in a realm for Keycloak), and specify it as follows. Register `https://${HOST}/login/oauth2/code/oidc` as a valid redirect URI of the client when the JWT server's URL is `https://${HOST}/`. To log out of the identity provider by "IdP Logout" in the menu, also register `https://${HOST}` as a valid post logout redirect URI (see [doc/en/keycloak.md](doc/en/keycloak.md) for Keycloak). The identity provider must issue a refresh token to the client; add `offline_access` to `scope` if it is required. Use `oidc` as both the registration ID and provider ID because the application looks up this registration by name.

Configuration example:

```properties
spring.security.oauth2.client.registration.oidc.client-id=${CLIENT}
spring.security.oauth2.client.registration.oidc.client-secret=${SECRET}
spring.security.oauth2.client.registration.oidc.provider=oidc
spring.security.oauth2.client.registration.oidc.scope=openid
spring.security.oauth2.client.registration.oidc.authorization-grant-type=authorization_code
spring.security.oauth2.client.provider.oidc.issuer-uri=https://${KEYCLOAK}:443/auth/realms/${REALM}
```

- `client-id`: Client ID registered with the identity provider
- `client-secret`: Secret for the client
- `provider`: `oidc`
- `scope`: Comma-separated scopes, including `openid`. Add any scopes required by the configuration of your identity provider or application.
- `authorization-grant-type`: `authorization_code`
- `issuer-uri`: Issuer URI of the identity provider. For Keycloak, it includes the realm; use the path for your deployment (which may omit `/auth`). The application obtains endpoint URLs, including the token endpoint, through OIDC discovery.

#### Refresh token rotation

With refresh token rotation enabled ("Revoke Refresh Token" in Keycloak), the JWT server stores each new refresh token. On a single JWT server, token operations for the same user run one at a time.

Generating a passphrase in the browser first tries the refresh token in the browser session. If the identity provider rejects it with `invalid_grant`, for example because `jwt-agent` or `jwt-logon` has already used it, the JWT server starts the authorization flow and stores the newly issued tokens after successful authentication.

This works, but the identity provider may treat the used refresh token as reuse.  For example, Keycloak records a `REFRESH_TOKEN_ERROR` event and revokes the tokens of that login each time.  To avoid it, specify `jwt-server.refresh-token-rotation=true` when refresh token rotation is enabled.  Then, if the JWT server knows that the refresh token in the browser session has already been used, because the stored token has been changed since the browser session stored it, it starts the authorization flow without sending the refresh token.  Do not specify it when refresh token rotation is not enabled; the user would be authenticated again without need each time a token is re-generated after `jwt-agent` or `jwt-logon` retrieved an access token.

In a redundant setup, multiple JWT servers can still send the same refresh token while database replication is delayed or stopped. The identity provider may invalidate the tokens from that login if it detects reuse, as Keycloak does. Re-generate the passphrase to obtain new tokens.

For this reason, it is recommended not to enable refresh token rotation in a redundant setup. Without rotation, a refresh token that has already been used remains valid until it expires, so a JWT server whose database is behind can still retrieve access tokens. If the replication stops for longer than the lifetime of the refresh token, retrievals on that server fail until the replication resumes and the stored token is updated.

### OAuth2 token setting

Specify the claim for the user name.

```
user-claim=${USERCLAIM}
```
- user-claim: claim in the OAuth2 token for the user name

If this setting is missing, the `preferred_username` claim is used.

The claim must identify the user uniquely, and must not be changeable by the user. The stored tokens, the authentication errors and the dates of issue are kept for each value of the claim. If users can change the value, a user who changes it to the name of another user can overwrite the stored tokens of that user, which makes the passphrase of that user invalid, and can see the authentication errors and the dates of issue of that user. Depending on the identity provider and its settings, `preferred_username` can be changed by the user. In that case, specify a claim that cannot be changed.

### Database settings

Create a user `${USER}` and a database `${DB}`, and create the tables with `ddl/jwt-server.ddl`.
Change the following for your DBMS.

```
spring.datasource.url=jdbc:mysql://${MYSQL_HOST:localhost}:3306/${DB}
spring.datasource.username=${USER}
spring.datasource.password=${PASSWORD}
```

- spring.datasource.url: URL for the database (e.g. jdbc:mysql://localhost:3306/${DB})
- spring.datasource.username: username for the database
- spring.datasource.password: password for the user

### Other settings (optional)

```
contact-info=
replicated-jwt-servers=
jwt-server.idp-connect-timeout=10
jwt-server.idp-read-timeout=30
jwt-server.login-timeout=600
jwt-server.refresh-token-rotation=false
```

 - contact-info: Contact information of the administrator displayed in the error page.  It is displayed as HTML.

 - replicated-jwt-servers: Space-separated URLs of the redundant JWT servers.  If specified, the usage of `jwt-agent` with all the JWT servers is displayed.  Each URL must end with `/`, for example `https://jwt1.example.org/ https://jwt2.example.org/`; otherwise the JWT server that displays the usage is listed twice.

 - jwt-server.idp-connect-timeout, jwt-server.idp-read-timeout: Timeouts in seconds to connect to the token endpoint of the identity provider, and to wait for its response.  The defaults are 10 and 30.  When the identity provider does not respond, the request fails after the timeout, and the stored tokens are not modified.  With refresh token rotation, if the read timeout is too short, the rotated refresh token may be lost, and the token needs to be re-generated.

 - jwt-server.login-timeout: Timeout in seconds of a session until the user logs in.  The default is 600.  A session is created even by an unauthenticated access, so it expires early until the user logs in.  The login fails if it takes longer than this at the identity provider.  After the login, the timeout follows the setting of the web application server.

 - jwt-server.refresh-token-rotation: Specify `true` when refresh token rotation is enabled on the identity provider ("Revoke Refresh Token" in Keycloak).  The default is `false`.  See "Refresh token rotation" above.

### Initial passphrase (for development and testing only)

```
jwt-server.passphrase=${PASSPHRASE}
```

 - jwt-server.passphrase: Initial passphrase.  It must be in the same format as the passphrases generated by the JWT server, for example, one generated before.

If you specify this, you can get a passphrase for `${USER}` to retrieve an access token with the following command using a secret API when the JWT server's URL is `https://${HOST}/`.  This is useful for automated testing, where the passphrase needs to be obtained from the command line without a web browser.  This API can be used only once, and requires the resource owner password credentials grant to be enabled for the client on the identity provider (direct access grants in Keycloak).

```
curl -X POST -d "user=${USER}" -d "password=${PASSWORD}" -d "passphrase=${PASSPHRASE}" https://${HOST}/init_jwt
```

Do not specify this in production, and remove this setting after use, for the following reasons.

- Whether the API has been used is kept only in memory.  As long as this setting remains, the API can be used again every time the JWT server is restarted, and once on each of the redundant JWT servers.
- The tokens are stored for the `user` parameter as it is, which is the user name to log in to the identity provider.  It is not checked against the user claim (`user-claim`) of the issued token.  If they are different, someone who knows the initial passphrase and has an account of the identity provider can overwrite the stored tokens of another user.

## Build

Build `target/jwt-server.war` with the following command.

```
mvn package
```

# Deploy the JWT server

Deploy `target/jwt-server.war` as `ROOT.war` on the web application server such as Tomcat (10.1 or later).  Use the latest release of the web application server.

Remove the web applications included in the distribution of Tomcat (`ROOT`, `docs`, `examples`, `host-manager` and `manager` in `webapps`) before deploying. They are not used by the JWT server. If the `ROOT` directory of the distribution remains, the default page of Tomcat may be displayed instead of the JWT server, depending on when `ROOT.war` is placed. In that case, stop Tomcat, remove the `ROOT` directory, and start Tomcat.

This document assumes that the war file is deployed as `ROOT.war`, so that the JWT server's URL is `https://${HOST}/`.  If it is deployed with another name, for example `jwt-server.war`, the URL is `https://${HOST}/jwt-server/`.  In that case, add the context path (`/jwt-server`) to the redirect URI, the post logout redirect URI, the URLs of `replicated-jwt-servers`, the URL of the API, and the patterns of the request limits in this document.

`application.properties` includes the client secret and the password of the database, and is stored in the war file.  Make the war file and the source directory readable only by the user who needs them, for example,

```
sudo install -o tomcat -g tomcat -m 600 target/jwt-server.war /opt/tomcat/webapps/ROOT.war
```

## Use https only

The passphrases and the tokens are sent in cleartext if the JWT server is accessed by http.  Redirect http to https, or do not accept http, by the web server in front of the JWT server.  For example, for Apache HTTP Server,

```
<VirtualHost *:80>
    RewriteEngine On
    RewriteRule ^ https://%{HTTP_HOST}%{REQUEST_URI} [R=301,L]
</VirtualHost>
```

## Limit the sessions

A session is created even by an unauthenticated access to the web pages.  Limit the number of the sessions by the web application server, so that a flood of requests does not exhaust the memory.  For example, for Tomcat, add the following in `conf/context.xml`.  `pathname=""` disables saving the sessions, which include the refresh tokens of the logged-in users, to a file at shutdown.

```
<Manager pathname="" maxActiveSessions="100000" />
```

When the limit is reached, the web pages return an error until the sessions expire, but jwt-logon and jwt-agent are not affected since they do not use a session.

## Limit the requests

`/jwt` and `/chpass` are accessed by jwt-logon and jwt-agent without authentication.  The JWT server records the errors of a user who has a passphrase up to 30 times per minute for each client address (each /64 prefix for IPv6), but does not limit the requests themselves.  To prevent a flood of requests from making the service unavailable, and from filling the database with the errors, limit the requests by the web server or the load balancer in front of the JWT server.

The following is an example for Apache HTTP Server with mod_qos.

```
QS_ErrorResponseCode 429
# concurrent connections of a client address
QS_SrvMaxConnPerIP 50
# requests to /jwt and /chpass of a client address (600 requests in 60 seconds)
# /init_jwt is for testing, and is included to be safe
SetEnvIf Request_URI "^/(jwt|chpass|init_jwt)$" JwtApi=1
QS_ClientEventLimitCount 600 60 JwtApi
# concurrent requests to /jwt and /chpass of all clients
QS_LocRequestLimitMatch "^/(jwt|chpass|init_jwt)$" 100
```

Note that many users may share a client address such as a login node or a NAT gateway, and that jwt-agent accesses the JWT server periodically.  When a client address exceeds the limit of `QS_ClientEventLimitCount`, all the requests from the address are rejected until the period expires.  If a load balancer or a reverse proxy is in front of the web server, limit the requests there, since the client address is the address of the proxy.

The errors in the `errors` table are not deleted automatically.  Delete the old records if necessary.  See [doc/en/installation.md](doc/en/installation.md) for details.

# Upgrade the JWT server

Check the [release notes](RELNOTE.md) of all the versions after the current one.  When upgrading across several versions, the steps of every version in between are required.  For example, both of the sections below are required when upgrading from 1.2.0 or earlier to 1.3.1.

The general procedure is as follows.

1. Change `application.properties` if required, and build the war file.
2. Stop the web server, and then the web application server.
3. Back up the database, and change the database schema if required.
4. Deploy the war file.
5. Start the web application server, and then the web server.

See [doc/en/installation.md](doc/en/installation.md) for the commands.

## From 1.3.0 to 1.3.1

No change is required for the properties, the issued passphrases and the database schema.  `spring.main.allow-circular-references=true` is not required in `application.properties` anymore, and can be removed.

The stored tokens of a user are converted to a new format when the user obtains an access token or changes the passphrase.  JWT server 1.3.0 or earlier cannot decrypt the new format, and it results in an authentication error.

- When the JWT servers are redundant, upgrade all the servers at the same time.
- When downgrading to 1.3.0 or earlier, the tokens need to be re-generated by the web pages.
- The tokens not yet converted, and the tokens in the backups of the database remain in the old format.  If the database or its backup may have been disclosed, re-generate the tokens, and revoke the refresh tokens at the identity provider.

It is recommended to add the indexes on the `user` column of the `errors` and `issues` tables, which are looked up by the user for each retrieval of an access token and for the web pages.  The JWT server works without them, but the whole tables are scanned.  Run the following on every server when the JWT servers are redundant, since these tables are not replicated.  The JWT server does not need to be stopped.

```sql
ALTER TABLE `errors` ADD INDEX `user` (`user`);
ALTER TABLE `issues` ADD INDEX `user` (`user`);
```

The settings in "Deploy the JWT server" above are also recommended: the latest release of the web application server, the permission of the war file, "Use https only", "Limit the sessions" and "Limit the requests".

## From 1.2.0 or earlier to 1.3.0

### Property names

Rename `spring.security.oauth2.client.registration.keycloak.*` to `spring.security.oauth2.client.registration.oidc.*` and `spring.security.oauth2.client.provider.keycloak.*` to `spring.security.oauth2.client.provider.oidc.*`, and change the registration's `provider` value from `keycloak` to `oidc`.

### Redirect URI

The path of the redirect URI changes from `/login/oauth2/code/keycloak` to `/login/oauth2/code/oidc`.  Update the valid redirect URIs of the client on the identity provider.  Otherwise, the login fails at the identity provider (`Invalid parameter: redirect_uri` in Keycloak).

### Column lengths

Extend the column lengths of the existing tables, since re-running `ddl/jwt-server.ddl` does not change existing tables.  Stop the JWT server and back up the database before running the following.  Do not omit `NOT NULL`, since `MODIFY` replaces the whole column definition.

When the JWT servers are redundant, run it on every server, since not all the tables are replicated.

```sql
ALTER TABLE `errors`
  MODIFY `user` varchar(255) NOT NULL;
ALTER TABLE `issues`
  MODIFY `user` varchar(255) NOT NULL;
ALTER TABLE `tokens`
  MODIFY `user` varchar(255) NOT NULL,
  MODIFY `audience` varchar(255) NOT NULL,
  MODIFY `iv` varchar(255) NOT NULL;
ALTER TABLE `token_time`
  MODIFY `user` varchar(255) NOT NULL;
```

### Replication of the token_time table (redundant JWT servers)

It is recommended to replicate the `token_time` table as well, so that the date of issue is displayed on every server.  See [doc/en/redundancy.md](doc/en/redundancy.md) for the procedure.
