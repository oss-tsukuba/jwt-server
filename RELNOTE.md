Release note for JWT server 1.3.1
=================================

[2026.12.7]

### Security fixes
* generate an initialization vector (IV) for each encryption of the
  stored tokens.  The access token and the refresh token of a user
  were encrypted with the same key and the same IV, which allows
  someone who can read the database and knows the access token to
  recover the refresh token without the passphrase
* fix a race condition in the key derivation.  Concurrent requests
  could fail to decrypt the stored tokens, or could encrypt them with
  an unintended key, which makes the passphrase unusable
* prevent unauthenticated requests to /jwt and /chpass from exhausting
  the resources of the server.  A failed request no longer sleeps,
  which occupied a request thread for up to 4 seconds.  An error is
  recorded only for a user who has a passphrase, and up to 30 errors
  per minute for each client address (each /64 prefix for IPv6)
* set timeouts to access the token endpoint of the identity provider.
  Without them, the request threads were occupied when the identity
  provider did not respond.  The timeouts can be changed by
  `jwt-server.idp-connect-timeout` and `jwt-server.idp-read-timeout`
  in seconds, and the defaults are 10 and 30
* shorten the timeout of a session until the user logs in, since a
  session is created even by an unauthenticated access.  The timeout
  until the login can be changed by `jwt-server.login-timeout` in
  seconds, and the default is 600

### Updated features
* update Spring Boot from 3.3.3 to 3.5.16, and MySQL Connector/J
* do not mention Keycloak in the error messages of the web page,
  since OIDC identity providers other than Keycloak are supported
* use the default algorithm of SecureRandom to generate a passphrase
  instead of SHA1PRNG
* add indexes on the `user` column of the `errors` and `issues`
  tables, which are looked up by the user for each retrieval of an
  access token and for the web pages
* limit the page numbers displayed in the web pages of the
  authentication errors and the dates of issue to those around the
  current page
* add automated tests, which are run by `mvn package`
* remove an unused dependency
  (spring-boot-starter-oauth2-resource-server), and set the version in
  pom.xml to the version of the JWT server

### Bug fixes
* fix the dates displayed in the web pages.  The date formatters were
  shared by the request threads, which could display a wrong date by
  concurrent requests, and the year of the date of issue was wrong
  around the new year
* fix the stored tokens being revoked by the identity provider when
  refresh token rotation is enabled, since a refresh token that had
  already been used was used again
  - access tokens are retrieved at the same time with the same
    passphrase.  /jwt, /chpass and the generation of a token are now
    serialized for each user within a JWT server
  - a token is re-generated in the same browser session after an
    access token was retrieved by jwt-agent or jwt-logon.  It failed
    with "Possibly Unauthorized".  The user is now authenticated again
    by the identity provider, without a login page when the user is
    still logged in, and the newly issued tokens are stored.  When
    `jwt-server.refresh-token-rotation=true` is specified, the used
    refresh token is not sent to the identity provider, which would
    record it as reuse.  Specify it only when refresh token rotation
    is enabled
  - redundant JWT servers with delayed or stopped replication remain
    a limitation (see README.md)
* authenticate again when a token is generated after the session of
  the identity provider ended, instead of displaying "Possibly
  Unauthorized"
* /jwt records an error instead of an issue of an access token, when
  the response of the identity provider does not include an access
  token.  It records "server down" instead of "invalid passphrase",
  when the identity provider returns a server error
* display an error when the tokens cannot be stored in the generation
  of a token.  The passphrase was displayed as successfully stored,
  although it was not usable.  /jwt still returns the access token
  when the refreshed tokens cannot be stored, but logs it and records
  an error
* do not record the date of issue of a passphrase when the generation
  fails
* display the time of the generation as the time the token was
  generated in the menu, instead of the time of the login
* display an error instead of the error page, when the response of
  the identity provider does not include an access token in the
  generation of a token
* fix /index being denied
* fix the web pages of the authentication errors and the dates of
  issue displaying a link to a page 0 when there is no record
* fix the URL in the displayed jwt-agent command being broken when
  the URL of the JWT server includes "passphrase"
* fix a typo in the kind of the dates of issue ("change passphrase")

### Documentation
* describe the following settings in README.md and
  doc/ja/installation.md.  They are recommended
  - limit the requests by the web server, since the JWT server does
    not limit the requests to /jwt and /chpass
  - redirect http to https
  - limit the number of the sessions, and do not save the sessions to
    a file
  - restrict the permission of the war file, which includes the client
    secret and the password of the database
* describe that the initial passphrase (`jwt-server.passphrase`) should
  not be specified in production, since /init_jwt can be used again
  after a restart, and does not check the user claim
* correct the requirements to Apache Maven 3.6.3 or later, and
  Tomcat 10.1 or later
* describe `contact-info` and `replicated-jwt-servers` in README.md
* describe the settings for an OIDC identity provider in README.md
  and doc/ja/installation.md, which assumed Keycloak.  Keycloak is
  used as an example
* recommend not to enable refresh token rotation for redundant JWT
  servers
* describe that the claim for the user name must identify the user
  uniquely and must not be changeable by the user, since the stored
  tokens and the histories are kept for each value of the claim
* remove the web applications included in the distribution of Tomcat
  before deploying.  If its `ROOT` directory remains, the default
  page of Tomcat may be displayed instead of the JWT server, depending
  on when the war file is placed
* update the version of Tomcat in doc/ja/installation.md to 10.1.62

### Upgrade notes
* the following notes are for upgrading from 1.3.0.  When upgrading
  from 1.2.0 or earlier, the upgrade notes for 1.3.0 are also
  required, including the change of the column lengths of the existing
  tables
* it is recommended to add the indexes on the `user` column of the
  `errors` and `issues` tables (see README.md for the procedure).
  The JWT server works without them
* no other change is required for the database schema, and no change
  for the passphrases issued by 1.3.0 or earlier.  The stored tokens
  of a user are converted to the new format when the user obtains an
  access token or changes the passphrase
* `spring.main.allow-circular-references=true` is not required in
  `application.properties` anymore.  It can be removed, and the JWT
  server also works with it
* `mvn package` runs the tests, and downloads the plugins for them at
  the first build
* JWT server 1.3.0 or earlier cannot decrypt the tokens in the new
  format, and it results in an authentication error.  For redundant
  JWT servers, upgrade all the servers at the same time.  When
  downgrading, re-generate the tokens by the web pages
* the tokens not yet converted, and the tokens in the backups of the
  database remain in the old format.  If the database or its backup
  may have been disclosed, re-generate the tokens, and revoke the
  refresh tokens at the identity provider

Release note for JWT server 1.3.0
=================================

[2026.11.26]

### New features
* support OpenID Connect (OIDC) identity providers
* support opaque access tokens

### Updated features
* support token refresh with or without refresh token rotation (see
  README.md for the limitations with refresh token rotation)
* display an error message when unauthorized
* display an error instead of failing when the identity provider does
  not issue a refresh token or the user name claim is not available

### Upgrade notes
* rename `spring.security.oauth2.client.registration.keycloak.*` and
  `spring.security.oauth2.client.provider.keycloak.*` to `...oidc.*`,
  and change the `provider` value from `keycloak` to `oidc`
* change the valid redirect URI of the client on the identity provider
  from `/login/oauth2/code/keycloak` to `/login/oauth2/code/oidc`
* extend the column lengths of the existing tables: `user`, `audience`
  and `iv` to varchar(255) (see README.md for the procedure)
* for redundant JWT servers, it is recommended to replicate the
  `token_time` table as well, so that the date of issue is displayed on
  every server (see doc/ja/redundancy.md for the procedure)

Release note for JWT server 1.2.0
=================================

[2025.3.10]

### Updated features
* display the date of issue when logged in if already issued
* change "Date of Issue" in the advanced menu to show only the most recent log

Release note for JWT server 1.1.0
=================================

[2024.12.16]

### New feature
* use "Spring OAuth2 Client" instead of "Keycloak Spring Security Adapter"

### Updated feature
* record token issues

Release note for JWT server 1.0.1
=================================

[2024.4.12]

### New application properties
* replicated-jwt-servers - specifies replicated JWT servers for displaying jwt-agent usage.

Release note for JWT server 1.0.0
=================================

[2024.2.29]

JWT server is a web application that stores refresh tokens of OAuth2 securely, and provides the access token using [jwt-agent](https://github.com/oss-tsukuba/jwt-agent.git) and [jwt-logon](https://github.com/oss-tsukuba/jwt-logon.git).  The JWT server assumes the use of Keycloak as an identity provider.

When you log in to the JWT server, access information will be provided, which includes a user name and passphrase to retrieve an access token by `jwt-agent` or `jwt-logon`.

JWT servers can be redundant using DBMS multi-source replication.  When `jwt-agent` or `jwt-logon` specifies multiple redundant JWT servers, an active JWT server is automatically selected.
