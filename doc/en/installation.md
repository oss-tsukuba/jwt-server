# JWT Server Installation

A command prompt of `#` means that the command is executed as root, and `$` means that it is executed as a regular user.
An identity provider that supports OpenID Connect (OIDC) can be used as the IdP server. This document uses Keycloak as an example. See [keycloak.md](keycloak.md) for the settings of Keycloak.

## OS

This document assumes Rocky Linux 9.

## Update the installed packages

Update the installed packages.
```
# dnf -y update
```

## Get the source code of the JWT server

### Install git

```
# dnf -y install git
```

### Get the source code

```
$ git clone https://github.com/oss-tsukuba/jwt-server.git
```

## Install and set up JDK

JDK 17 or later is required. Install the package of OpenJDK 21, and set up the Java environment.

```
# dnf -y install java-21-openjdk-devel
# alternatives --set java java-21-openjdk.x86_64
# alternatives --set javac java-21-openjdk.x86_64
```

## Install and set up MariaDB

### Install the MariaDB package

```
# dnf install -y mariadb-server
```

### Configuration

```
# vi /etc/my.cnf.d/charset.cnf
```

(new file)

```
[mysqld]
character-set-server=utf8mb4
skip-character-set-client-handshake

[client]
default-character-set = utf8mb4
```

### Start and enable MariaDB

```
# systemctl enable mariadb
# systemctl start mariadb
```

### Create a user and a database

Create a user for the JWT server to access the database. In this document, the user name is jwtserver, the password is DBPASSWORD, and the database name is jwtserverdb.
```
# mysql -u root
MariaDB [(none)]> CREATE USER 'jwtserver'@'localhost' IDENTIFIED BY 'DBPASSWORD';
MariaDB [(none)]> CREATE DATABASE jwtserverdb;
MariaDB [(none)]> GRANT ALL PRIVILEGES ON jwtserverdb.* TO 'jwtserver'@'localhost';
MariaDB [(none)]> FLUSH PRIVILEGES;
MariaDB [(none)]> quit
```

### Create the tables

```
$ mysql -u jwtserver -p jwtserverdb < jwt-server/ddl/jwt-server.ddl
Enter password: DBPASSWORD ... the password of the database user
```

## Install and set up Tomcat

### Install Tomcat

Tomcat 10.1 or later is required. If a package is not available, install it by the following procedure.
If a package is available, use the package.

Download and extract Tomcat 10.1.
Create a symbolic link for the future operation.
This document uses version 10.1.62. When a newer version is
released, it can be used by replacing the version.

```
$ wget https://archive.apache.org/dist/tomcat/tomcat-10/v10.1.62/bin/apache-tomcat-10.1.62.tar.gz
$ sudo tar -xf apache-tomcat-10.1.62.tar.gz -C /opt
$ sudo ln -s /opt/apache-tomcat-10.1.62 /opt/tomcat
```

Remove the web applications included in Tomcat (ROOT, docs, examples, host-manager and manager).

```
$ sudo sh -c 'rm -rf /opt/tomcat/webapps/*'
```

They are not used by the JWT server.
If the `ROOT` directory remains, the default page of Tomcat continues to be displayed instead of the JWT server, depending on when `ROOT.war` is placed in "Deploy the JWT server".

Create a user tomcat to run Tomcat.

```
# useradd -s /sbin/nologin tomcat
```

To use 53, which is the UID reserved for the tomcat user in RHEL-based Linux, create the user with the following option.

```
# useradd -u 53 -s /sbin/nologin tomcat
```

Change the owner of the files to tomcat.

```
# chown -R tomcat: /opt/apache-tomcat-10.1.62
```

Make the shell scripts executable.

```
# chmod +x /opt/tomcat/bin/*.sh
```

Create a file to start Tomcat.

```
# vi /etc/systemd/system/tomcat.service
```

(new file)
```
[Unit]
Description=Apache Tomcat 10 Web Application Server
After=network.target
[Service]
User=tomcat
Type=oneshot
PIDFile=/opt/tomcat/tomcat.pid
RemainAfterExit=yes

ExecStart=/opt/tomcat/bin/startup.sh
ExecStop=/opt/tomcat/bin/shutdown.sh

[Install]
WantedBy=multi-user.target
```

### Set up the port for Apache httpd

```
# vi /opt/tomcat/conf/server.xml
```
Disable port 8080: comment it out by enclosing it with `<!--` and `-->`.

```
<!--
<Connector port="8080" protocol="HTTP/1.1"
           connectionTimeout="20000"
           redirectPort="8443" />
-->
```

Enable port 8009: remove the enclosing `<!--` and `-->`, and change it as follows.

```
<Connector protocol="AJP/1.3"
           address="localhost"
           port="8009"
           redirectPort="8443"
           secret="SECRET" />
```

Specify the password for the access from Apache httpd to Tomcat after `secret=`. In this document, it is SECRET.

### Set up the sessions

```
# vi /opt/tomcat/conf/context.xml
```

Add the following just before `</Context>`.

```
    <Manager pathname="" maxActiveSessions="100000" />
```

  - pathname=""

    Do not save the sessions to a file when Tomcat is stopped. A session of a logged-in user includes the refresh token, so it should not be saved to a file. When Tomcat is restarted, the users logged in to the web pages need to log in again.

  - maxActiveSessions

    Maximum number of the sessions. A session is created even by an unauthenticated access, so this prevents a flood of accesses from exhausting the memory. When the limit is reached, accesses to the web pages result in an error, but accesses from jwt-logon and jwt-agent are not affected since they do not use a session. The web pages can be accessed again when the expired sessions are removed. The timeout of a session that is not logged in is specified by `jwt-server.login-timeout`.

### Enable and start Tomcat

```
# systemctl enable tomcat
# systemctl start tomcat
```

## Install and set up the JWT server

### Install Maven

```
# dnf -y install maven
```

### Configure the JWT server

```
$ vi jwt-server/src/main/resources/application.properties
```

The following is a configuration example common to OIDC providers such as Keycloak, SimpleSAMLphp and authentik. Replace each value for your environment.

```properties
# OIDC settings
spring.security.oauth2.client.registration.oidc.client-id=CLIENT_ID
spring.security.oauth2.client.registration.oidc.client-secret=CLIENT_SECRET
spring.security.oauth2.client.registration.oidc.provider=oidc
spring.security.oauth2.client.registration.oidc.scope=openid,offline_access
spring.security.oauth2.client.registration.oidc.authorization-grant-type=authorization_code
spring.security.oauth2.client.provider.oidc.issuer-uri=https://idp.example.org/ISSUER_PATH

# OAuth2 claim for user name
user-claim=userclaim

# contact address
contact-info=

# set redundant jwt-server's URLs
replicated-jwt-servers=

# MySQL settings
spring.datasource.url=jdbc:mysql://${MYSQL_HOST:localhost}:3306/jwtserverdb ... localhost for the host, and the database name for the path
spring.datasource.username=jwtserver ... the name of the database user
spring.datasource.password=DBPASSWORD ... the password of the database user
# don't change below
spring.datasource.driver-class-name=com.mysql.cj.jdbc.Driver
spring.jpa.database=MYSQL
spring.jpa.hibernate.ddl-auto=none
```

When migrating from the settings before the OIDC support, rename `spring.security.oauth2.client.registration.keycloak.*` to `spring.security.oauth2.client.registration.oidc.*`, and `spring.security.oauth2.client.provider.keycloak.*` to `spring.security.oauth2.client.provider.oidc.*`. Also change the `provider` value of the registration from `keycloak` to `oidc`. The client registration ID that the implementation looks up is `oidc`.

The properties are as follows.

  - spring.security.oauth2.client.registration.oidc.client-id

    Client ID of the JWT server.

  - spring.security.oauth2.client.registration.oidc.client-secret

    Secret of the client.

  - spring.security.oauth2.client.registration.oidc.provider

    Specify `oidc`.

  - spring.security.oauth2.client.registration.oidc.scope

    Specify the requested scopes as a comma-separated list that includes `openid` and `offline_access`. Add any other scopes required by the identity provider or the application.

    - `openid` requests OpenID Connect authentication and the ID token that the JWT server uses to verify the user's login.
    - `offline_access` requests a refresh token when the authorization code is exchanged. The JWT server uses this refresh token to obtain new access tokens without requiring the user to interact with the browser. Configure the identity provider to allow the client to receive a refresh token.

  - spring.security.oauth2.client.registration.oidc.authorization-grant-type

    Specify `authorization_code`.

  - spring.security.oauth2.client.provider.oidc.issuer-uri

    The value of `issuer` returned by the OIDC discovery of the provider. For Keycloak, it is a URL that includes the realm (e.g. `https://keycloak.example.org/realms/REALM`).

  - spring.security.oauth2.client.registration.oidc.client-authentication-method (if necessary)

    Specify `client_secret_post` when the client ID and the secret are sent in the request body, for example, for SimpleSAMLphp.

  - user-claim

    Claim of the token used as the user ID. If it is not specified, `preferred_username` is used.

    The claim must identify the user uniquely, and must not be changeable by the user. The stored tokens, the history of the authentication errors and the history of the dates of issue are kept for each value of the claim. If users can change the value, a user who changes it to the name of another user can overwrite the stored tokens of that user (which makes the passphrase of that user invalid), and can see the histories of the authentication errors and the dates of issue of that user. Depending on the identity provider and its settings, `preferred_username` can be changed by the user. In that case, specify a claim that cannot be changed.

  - contact-info

    Contact information of the administrator displayed in the error page. It is displayed as HTML. It can be omitted if not necessary.

  - replicated-jwt-servers

    Space-separated URLs of the JWT servers when the JWT servers are redundant. If specified, the usage with the redundant JWT servers is displayed. Each URL must end with `/` (e.g. `https://jwt1.example.org/ https://jwt2.example.org/`). It can be omitted if not necessary.

  - spring.datasource.url

    URL of the database. MySQL is assumed.

  - spring.datasource.username

    Name of the database user.

  - spring.datasource.password

    Password of the database user.

  - spring.datasource.driver-class-name

    Class name of the driver. Do not change it.

  - spring.jpa.database

    Kind of the database (DBMS). Do not change it.

  - spring.jpa.hibernate.ddl-auto

    How the schema of the database is generated. Leave it as `none`. If `update` is specified, the type of the columns that store the tokens is changed, and the tokens cannot be stored.

  - jwt-server.login-timeout (optional)

    Timeout in seconds of a session that is not logged in. The default is 600 seconds. A session is created even by an unauthenticated access, so the timeout is short until the user logs in. The login fails if it takes longer than this at the identity provider. After the login, the timeout follows the setting of Tomcat (30 minutes by default).

  - jwt-server.idp-connect-timeout, jwt-server.idp-read-timeout (optional)

    Timeouts in seconds to connect to the token endpoint of the identity provider, and to wait for its response. The defaults are 10 seconds and 30 seconds. When the identity provider does not respond, the request fails after the timeout, and the stored tokens are not modified. With refresh token rotation, if the read timeout is too short, the rotated refresh token may not be received, and the token needs to be re-generated.

  - jwt-server.refresh-token-rotation (optional)

    Specify `true` when refresh token rotation ("Revoke Refresh Token" in Keycloak) is enabled on the identity provider. The default is `false`. If specified, when a token is re-generated in the web pages and the refresh token in the session is known to have been used, the user is authenticated again without sending it, which avoids being recorded as reuse by the identity provider. Do not specify it when the rotation is not enabled. See [keycloak.md](keycloak.md) for details.

#### Examples for other standard providers

Google and Okta can be used with the standard settings of Spring Security. The redirect URI to register on the provider is `https://jwt.example.org/login/oauth2/code/oidc` when the JWT server is served at `https://jwt.example.org/`. [Provider settings of Spring Security](https://docs.spring.io/spring-security/reference/6.5/servlet/oauth2/login/core.html)

##### Google

Create an OAuth client for a web application on Google, and register the redirect URI of the JWT server. Specify the issued client ID and secret.

```properties
spring.security.oauth2.client.registration.oidc.client-id=CLIENT_ID
spring.security.oauth2.client.registration.oidc.client-secret=CLIENT_SECRET
spring.security.oauth2.client.registration.oidc.provider=google
spring.security.oauth2.client.provider.google.authorization-uri=https://accounts.google.com/o/oauth2/v2/auth?access_type=offline&prompt=consent
user-claim=sub
```

`access_type=offline` requests a refresh token, and `prompt=consent` displays the consent screen even to a user who has already granted the access. Note that the access token of Google is not a JWT. [OpenID Connect settings of Google](https://developers.google.com/identity/openid-connect/openid-connect)

##### Okta

Create an OIDC web application on Okta, and register the redirect URI of the JWT server. Enable Authorization Code and Refresh Token as the grant types. This example uses the custom authorization server `default`. Replace `YOUR_OKTA_DOMAIN` with the Okta domain of your environment, and allow these grants for the client in the access policy of the authorization server. [Refresh token settings of Okta](https://developer.okta.com/docs/guides/refresh-tokens/) · [Authorization servers of Okta](https://developer.okta.com/docs/concepts/auth-servers/)

```properties
spring.security.oauth2.client.registration.oidc.client-id=CLIENT_ID
spring.security.oauth2.client.registration.oidc.client-secret=CLIENT_SECRET
spring.security.oauth2.client.registration.oidc.provider=okta
spring.security.oauth2.client.registration.oidc.scope=openid,profile,email,offline_access
spring.security.oauth2.client.registration.oidc.authorization-grant-type=authorization_code
spring.security.oauth2.client.registration.oidc.client-authentication-method=client_secret_post
spring.security.oauth2.client.provider.okta.issuer-uri=https://YOUR_OKTA_DOMAIN/oauth2/default
user-claim=sub
```

`offline_access` requests a refresh token. The JWT server sends the client ID and the secret in the request body when it refreshes the tokens, so set the client authentication method of the token endpoint to `client_secret_post` on Okta as well. [Client authentication methods of Okta](https://developer.okta.com/docs/api/openapi/okta-oauth/guides/client-auth)

### Build the JWT server

```
$ cd jwt-server
$ mvn package
```

### Deploy the JWT server

```
$ sudo install -o tomcat -g tomcat -m 600 target/jwt-server.war /opt/tomcat/webapps/ROOT.war
```

`application.properties` includes the secret of the client and the password of the database, and is also stored in the war file. Make the war file readable only by the tomcat user as above. Also make the directory of the source code unreadable by the other users.

```
$ chmod 700 .
```

If Tomcat is running, the placed war file is automatically extracted and started.

If the default page of Tomcat is displayed instead of the JWT server after the deployment, the `ROOT` directory included in Tomcat remains. Stop Tomcat, remove the `/opt/tomcat/webapps/ROOT` directory, and start Tomcat.

```
# systemctl stop tomcat
# rm -rf /opt/tomcat/webapps/ROOT
# systemctl start tomcat
```

## Install and set up Apache httpd

### Connect Apache httpd to Tomcat

```
# vi /etc/httpd/conf.d/proxy-ajp.conf
```

(new file)

```
ProxyPass / ajp://localhost:8009/ secret=SECRET
ProxyPassReverse / ajp://localhost:8009/ secret=SECRET
```

Specify the same value as the password specified in `server.xml` of Tomcat for `secret=`. If the values do not match, the access results in a 403 error.

Change the setting of SELinux to allow the network connection to Tomcat.

```
# setsebool -P httpd_can_network_connect 1
```

### Redirect http to https

The `ProxyPass` setting is also applied to http (port 80). The passphrases and the tokens are sent and received without encryption if the JWT server is accessed by http, so redirect all the accesses by http to https. https (mod_ssl) is assumed to be configured.

```
# vi /etc/httpd/conf.d/redirect.conf
```

(new file)

```
<VirtualHost *:80>
    RewriteEngine On
    RewriteRule ^ https://%{HTTP_HOST}%{REQUEST_URI} [R=301,L]
</VirtualHost>
```

If port 80 is not used, `Listen 80` in `/etc/httpd/conf/httpd.conf` may be commented out.

### Limit the requests (recommended)

`/jwt` and `/chpass` are accessed by jwt-logon and jwt-agent without authentication. The JWT server records the errors of a user who has a passphrase up to 30 times per minute for each client address (each /64 prefix for IPv6), but does not limit the requests themselves. To prevent a flood of requests from making the service unavailable, and from filling the database with the errors, limit the requests by Apache httpd.

The following is an example with mod_qos. Install mod_qos from EPEL.

```
# dnf -y install epel-release
# dnf -y install mod_qos
```

```
# vi /etc/httpd/conf.d/qos.conf
```

(new file)

```
# status code when a limit is exceeded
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

  - QS_SrvMaxConnPerIP

    Maximum number of the concurrent connections from an address. The connections over the limit are closed.

  - QS_ClientEventLimitCount

    Maximum number of the requests to `/jwt` and `/chpass` from an address. When it is exceeded, all the requests from the address, including those to the web pages, are rejected until the specified seconds pass. The other addresses are not affected.

  - QS_LocRequestLimitMatch

    Maximum number of the requests to `/jwt` and `/chpass` processed at the same time. It prevents the threads of Tomcat and the connections of the database from being occupied by `/jwt` and `/chpass`.

The values above are examples. Decide them considering the following.

  - When many users share an address such as a login node or a NAT gateway, the requests of all those users are counted as those of one address. jwt-agent accesses the JWT server periodically before the token expires.
  - jwt-logon and jwt-agent fail for a request over the limit. When the JWT servers are redundant, they try the next JWT server. The limits are independent for each JWT server.
  - If a load balancer or a reverse proxy is in front of Apache httpd, the client address is the address of it. In that case, limit the requests there.

The records of the errors (the `errors` table) are not deleted automatically. Delete the old records if necessary. When the JWT servers are redundant, delete them on each server, since the `errors` table is not replicated.

```
MariaDB [jwtserverdb]> DELETE FROM errors WHERE date < NOW() - INTERVAL 90 DAY;
```

### Enable and start Apache httpd

```
# systemctl enable httpd
# systemctl start httpd
```

# Upgrade the JWT server

Some versions of the JWT server require a procedure to change the database schema. Be sure to check the release notes.

If a change of the database schema is required, run the updated DDL on MySQL to update the database. If there is no change of the database schema, this step is not required; proceed to the next step.

```
$ mysql -u jwtserver -p jwtserverdb < jwt-server/ddl/jwt-server.ddl
Enter password: DBPASSWORD ... the password of the database user
```

Note that the DDL is written with `CREATE TABLE IF NOT EXISTS`, so re-running the DDL only adds new tables, and does not change the column definitions of the existing tables. If a change of the existing tables is required, follow the procedure for each version below.

Build the JWT server according to "Build the JWT server", and confirm that it is built successfully.

Stop Apache httpd, and then Tomcat.

```
# systemctl stop httpd
# systemctl stop tomcat
```

Deploy the JWT server according to "Deploy the JWT server".

Start Tomcat, and then Apache httpd.

```
# systemctl start tomcat
# systemctl start httpd
```

## Upgrade from 1.3.0 to 1.3.1

No change is required for the properties and the issued passphrases. No change is required for the database schema either, but it is recommended to add the indexes below. `spring.main.allow-circular-references=true` is not required in `application.properties` anymore, and can be removed.

When upgrading from 1.2.0 or earlier to 1.3.1, the procedure of "Upgrade from 1.2.0 or earlier to 1.3.0" (the changes of the property names, the redirect URI and the column lengths) is also required.

The stored tokens are converted to the new format when the user obtains an access token or changes the passphrase. JWT server 1.3.0 or earlier cannot decrypt the new format, and it results in an authentication error, so upgrade all the servers at the same time when the JWT servers are redundant. When downgrading to 1.3.0 or earlier, the tokens need to be re-generated.

The tokens not yet converted, and the tokens in the backups of the database remain in the old format. If the database or its backup may have been disclosed, re-generate the tokens, and revoke the refresh tokens at the identity provider.

The following settings are also recommended.

  - update Tomcat to the latest version
  - "Set up the sessions"
  - the permission of the war file in "Deploy the JWT server"
  - "Redirect http to https"
  - "Limit the requests (recommended)"

### Add the indexes (recommended)

The `errors` and `issues` tables are looked up by `user` for each retrieval of an access token and for each display of the web pages. Without an index on `user`, the whole table is scanned, so it is recommended to add the indexes. The JWT server works without them. The JWT server does not need to be stopped.

```
$ mysql -u jwtserver -p jwtserverdb
Enter password: DBPASSWORD ... the password of the database user
MariaDB [jwtserverdb]> ALTER TABLE `errors` ADD INDEX `user` (`user`);
MariaDB [jwtserverdb]> ALTER TABLE `issues` ADD INDEX `user` (`user`);
MariaDB [jwtserverdb]> quit
```

When the JWT servers are redundant, run it on every server. The `errors` and `issues` tables are not replicated.

## Upgrade from 1.2.0 or earlier to 1.3.0

The property names, the redirect URI and the database schema are changed in 1.3.0. The following is required in addition to the upgrade procedure above.

### Change the property names

According to "Configure the JWT server", before the build, change `spring.security.oauth2.client.registration.keycloak.*` and `spring.security.oauth2.client.provider.keycloak.*` in `application.properties` to `oidc`, and change the `provider` value from `keycloak` to `oidc`.

### Change the redirect URI

With the change of the property names, the path of the redirect URI of the JWT server changes from `/login/oauth2/code/keycloak` to `/login/oauth2/code/oidc`. If the path before the change is registered in "Valid redirect URIs" of the client settings of Keycloak, update it to the path after the change. Otherwise, the login fails with an `Invalid parameter: redirect_uri` error at Keycloak.

### Change the column lengths

The column lengths of `user` of the `errors`, `issues`, `tokens` and `token_time` tables, and `audience` and `iv` of the `tokens` table are extended to varchar(255). Do the following after stopping Apache httpd and Tomcat, and before the deployment.

Back up the database.

```
$ mysqldump -u jwtserver -p jwtserverdb > jwtserverdb-backup.sql
Enter password: DBPASSWORD ... the password of the database user
```

Change the column lengths. Do not omit `NOT NULL`, since `MODIFY` replaces the whole column definition.

```
$ mysql -u jwtserver -p jwtserverdb
Enter password: DBPASSWORD ... the password of the database user
MariaDB [jwtserverdb]> ALTER TABLE `errors`
    ->   MODIFY `user` varchar(255) NOT NULL;
MariaDB [jwtserverdb]> ALTER TABLE `issues`
    ->   MODIFY `user` varchar(255) NOT NULL;
MariaDB [jwtserverdb]> ALTER TABLE `tokens`
    ->   MODIFY `user` varchar(255) NOT NULL,
    ->   MODIFY `audience` varchar(255) NOT NULL,
    ->   MODIFY `iv` varchar(255) NOT NULL;
MariaDB [jwtserverdb]> ALTER TABLE `token_time`
    ->   MODIFY `user` varchar(255) NOT NULL;
```

Confirm the result.

```
MariaDB [jwtserverdb]> SHOW CREATE TABLE `errors`;
MariaDB [jwtserverdb]> SHOW CREATE TABLE `issues`;
MariaDB [jwtserverdb]> SHOW CREATE TABLE `tokens`;
MariaDB [jwtserverdb]> SHOW CREATE TABLE `token_time`;
MariaDB [jwtserverdb]> quit
```

When the JWT servers are redundant, run the `ALTER TABLE` statements above on every server. Only some of the tables are replicated by the settings of [redundancy.md](redundancy.md), and the changes of the `errors` and `issues` tables are not applied to the other servers. For the replicated tables, it is safe to run the same `ALTER TABLE` again on the other servers.

If `ALTER TABLE` fails with `Specified key was too long`, the row format of InnoDB may be COMPACT or REDUNDANT. Change the row format by `ALTER TABLE tokens ROW_FORMAT=DYNAMIC;`, and run it again.

### Replicate the token_time table (redundant JWT servers, recommended)

When the JWT servers are redundant, it is recommended to replicate the `token_time` table as well, so that the date of issue is displayed on every server. See "Add the replication of the token_time table to existing redundant servers" in [redundancy.md](redundancy.md) for the procedure.

# Change the scopes for each user

To change the scopes for each user, see [keycloak.md](keycloak.md) and set up Keycloak to change the scopes for each user. In addition, specify the following property for the JWT server.

```properties
spring.security.oauth2.client.registration.oidc.scope=openid,scope-1,scope-2
```

scope-1 and scope-2 are the scopes to be changed for each user. Specify all the scopes here. All the scopes specified here must be associated with the client on Keycloak. If a scope that is not associated is specified, the login fails with an `invalid_scope` error.
