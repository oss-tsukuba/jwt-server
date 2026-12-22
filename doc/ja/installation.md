# JWT Server インストール手順

コマンドプロンプトが「#」の場合はroot権限、「$」の場合は一般ユーザ権限での実行を意味する。
また、IdPサーバとしてOpenID Connect（OIDC）に対応したアイデンティティプロバイダーを利用できる。本書ではKeycloakを例に説明する。Keycloak側の設定は [keycloak.md](keycloak.md) を参照する。

## OS

Rocky Linux 9を前提とする。

## インストール済パッケージの更新

インストールされているパッケージを更新する。
```
# dnf -y update
```

## JWT Serverソースコードの取得

### gitパッケージのインストール

```
# dnf -y install git
```

### ソースコード取得

```
$ git clone https://github.com/oss-tsukuba/jwt-server.git
```

## JDKのインストールと設定

JDK17以上が必要なのでOpenJDK21のパッケージをインストールし、Java環境を設定する。

```
# dnf -y install java-21-openjdk-devel
# alternatives --set java java-21-openjdk.x86_64
# alternatives --set javac java-21-openjdk.x86_64
```

## mariadbのインストールと設定

### mariadb パッケージのインストール

```
# dnf install -y mariadb-server
```

### 環境設定

```
# vi /etc/my.cnf.d/charset.cnf
```

（新規作成）

```
[mysqld]
character-set-server=utf8mb4
skip-character-set-client-handshake

[client]
default-character-set = utf8mb4
```

### mariadbの起動と自動起動設定

```
# systemctl enable mariadb
# systemctl start mariadb
```

### ユーザ＆データベースの作成

JWT Serverからアクセスするためのユーザを作成する。仮に、ユーザ名をjwtserver、パスワードをDBPASSWORD、データベース名をjwtserverdbとする。
```
# mysql -u root
MariaDB [(none)]> CREATE USER 'jwtserver'@'localhost' IDENTIFIED BY 'DBPASSWORD';
MariaDB [(none)]> CREATE DATABASE jwtserverdb;
MariaDB [(none)]> GRANT ALL PRIVILEGES ON jwtserverdb.* TO 'jwtserver'@'localhost';
MariaDB [(none)]> FLUSH PRIVILEGES;
MariaDB [(none)]> quit
```

### テーブル作成

```
$ mysql -u jwtserver -p jwtserverdb < jwt-server/ddl/jwt-server.ddl
Enter password: DBPASSWORD …データベース・ユーザーのパスワード
```

## tomcat のインストールと設定

### tomcatのインストール

tomcat 10.1以上が必要なのでパッケージが存在しなければ下記の手順にてインストールする。
パッケージが存在すればパッケージを利用すればよい。

tomcat 10.1をダウンロードして解凍する。
今後の運用のためにシンボリックリンクも作成しておく。
本書ではバージョン10.1.62を利用しているが新しいバージョンが
リリースされている場合にはバージョンを置き換えることで利用できる。

```
$ wget https://archive.apache.org/dist/tomcat/tomcat-10/v10.1.62/bin/apache-tomcat-10.1.62.tar.gz
$ sudo tar -xf apache-tomcat-10.1.62.tar.gz -C /opt
$ sudo ln -s /opt/apache-tomcat-10.1.62 /opt/tomcat
```

tomcatに含まれているWebアプリケーション（ROOT、docs、examples、host-manager、manager）を削除する。

```
$ sudo sh -c 'rm -rf /opt/tomcat/webapps/*'
```

これらはJWT Serverでは利用しない。
`ROOT` ディレクトリが残っていると、「JWT Serverのデプロイ」で `ROOT.war` を配置するタイミングによっては、JWT Serverではなくtomcatの初期ページが表示され続ける。

tomcatの実行用ユーザtomcatを作成する。

```
# useradd -s /sbin/nologin tomcat
```

ただし、RHEL系Linuxでtomcatユーザ用に予約されているUIDとして53を利用する場合には下記のようにオプションをつけてユーザを作成する。

```
# useradd -u 53 -s /sbin/nologin tomcat
```

ファイルのオーナーをtomcatに変更する。

```
# chown -R tomcat: /opt/apache-tomcat-10.1.62
```

シェルスクリプトを実行可能にする。

```
# chmod +x /opt/tomcat/bin/*.sh
```

起動用のファイルを作成する。

```
# vi /etc/systemd/system/tomcat.service
```

（新規作成）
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

### apache httpdと連携するポートの設定

```
# vi /opt/tomcat/conf/server.xml
```
※ポート8080番の提供停止: 前後を「<!--」および「-->」で囲ってコメントにする

```
<!--
<Connector port="8080" protocol="HTTP/1.1"
           connectionTimeout="20000"
           redirectPort="8443" />
-->
```

※ポート8009番へのアクセスを提供: 前後の「<!--」および「-->」を削除し、下記のように変更する

```
<Connector protocol="AJP/1.3"
           address="localhost"
           port="8009"
           redirectPort="8443"
           secret="SECRET" />
```

「secret=」に続けてapache httpdからtomcatへの連携アクセスに用いるパスワードを設定する。本書では仮にSECRETとする。

### セッションの設定

```
# vi /opt/tomcat/conf/context.xml
```

`</Context>` の直前に下記を追加する。

```
    <Manager pathname="" maxActiveSessions="100000" />
```

  - pathname=""

    tomcat の停止時にセッションをファイルに保存しない。ログイン中のセッションにはリフレッシュトークンが含まれるため、ファイルに保存しないようにする。tomcat を再起動すると、Web 画面にログイン中のユーザは再度ログインが必要となる。

  - maxActiveSessions

    セッション数の上限。セッションは未認証のアクセスでも作成されるため、大量のアクセスによりメモリが不足することを防ぐ。上限に達すると Web 画面へのアクセスはエラーとなるが、jwt-logon、jwt-agent からのアクセスはセッションを利用しないため影響を受けない。有効期限が切れたセッションが削除されるとアクセスできるようになる。ログインしていないセッションの有効期限は `jwt-server.login-timeout` で設定する。

### tomcatサービス登録および起動

```
# systemctl enable tomcat
# systemctl start tomcat
```

## JWT Serverのインストールと設定

### Maven のインストール

```
# dnf -y install maven
```

### JWT Serverの設定

```
$ vi jwt-server/src/main/resources/application.properties
```

Keycloak、SimpleSAMLphp、authentik などの OIDC プロバイダーに共通する設定例を示す。各値は利用環境に合わせて置き換える。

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
spring.datasource.url=jdbc:mysql://${MYSQL_HOST:localhost}:3306/jwtserverdb …ホスト部にlocalhost、パス部にデータベース名を記載
spring.datasource.username=jwtserver …データベース・ユーザー名を記載
spring.datasource.password=DBPASSWORD …データベース・ユーザー用パスワードを記載
# don't change below
spring.datasource.driver-class-name=com.mysql.cj.jdbc.Driver
spring.jpa.database=MYSQL
spring.jpa.hibernate.ddl-auto=none
```

OIDC対応前の設定から移行する場合は、`spring.security.oauth2.client.registration.keycloak.*` を `spring.security.oauth2.client.registration.oidc.*` に、`spring.security.oauth2.client.provider.keycloak.*` を `spring.security.oauth2.client.provider.oidc.*` に変更する。また、登録設定の `provider` の値を `keycloak` から `oidc` に変更する。実装が参照するクライアント登録 ID は `oidc` とする。

各設定値の内容は以下の通りである。

  - spring.security.oauth2.client.registration.oidc.client-id

    JWT ServerのクライアントIDを設定する。

  - spring.security.oauth2.client.registration.oidc.client-secret

    クライアントのシークレットを設定する。

  - spring.security.oauth2.client.registration.oidc.provider

    `oidc` を設定する。

  - spring.security.oauth2.client.registration.oidc.scope

    要求するスコープをカンマ区切りで指定し、`openid` と `offline_access` を含める。アイデンティティプロバイダーやアプリケーションの設定に応じて、必要なスコープを追加する。

    - `openid` は、OpenID Connect による認証を要求し、JWT Server がログインの確認に使う ID トークンを取得するために必要である。
    - `offline_access` は、認可コードの交換時にリフレッシュトークンの発行を要求するために指定する。JWT Server は取得したリフレッシュトークンを使い、ユーザがブラウザで操作していないときも新しいアクセストークンを取得する。プロバイダー側でもクライアントへのリフレッシュトークンの発行を許可する。

  - spring.security.oauth2.client.registration.oidc.authorization-grant-type

    `authorization_code` を設定する。

  - spring.security.oauth2.client.provider.oidc.issuer-uri

    プロバイダーの OIDC Discovery が返す `issuer` の値を設定する。Keycloak の場合はレルムを含む URL になる（例 `https://keycloak.example.org/realms/REALM`）。

  - spring.security.oauth2.client.registration.oidc.client-authentication-method（必要な場合）

    SimpleSAMLphp などでクライアント ID とシークレットをリクエスト本文で送る場合は `client_secret_post` を指定する。

  - user-claim

    ユーザIDとして利用するトークンのクレームを設定する。設定しない場合は `preferred_username` が使われる。

    このクレームは、ユーザを一意に識別でき、ユーザ自身が変更できないものでなければならない。保存されるトークン、認証エラーの履歴、発行日時の履歴は、このクレームの値ごとに管理される。ユーザが値を変更できる場合、他のユーザの名前に変更したユーザは、そのユーザの保存済みトークンを上書きでき（そのユーザのパスフレーズが無効になる）、そのユーザの認証エラーと発行日時の履歴を閲覧できる。アイデンティティプロバイダーやその設定によっては `preferred_username` をユーザが変更できるので、その場合は変更できないクレームを指定する。

  - contact-info

    エラー画面に表示する管理者の連絡先等を設定する。HTMLとして表示される。必要ない場合は設定しなくてもよい。

  - replicated-jwt-servers

    JWT Serverを冗長化した場合に複数のJWT ServerのURLを空白区切りで設定する。設定すると冗長化したJWT Serverの利用方法が表示される。それぞれのURLは `/` で終わること（例 `https://jwt1.example.org/ https://jwt2.example.org/`）。必要ない場合は設定しなくてもよい。

  - spring.datasource.url

    データベースのURLを設定する。MySQLを利用する想定である。

  - spring.datasource.username

    データベース・ユーザー名を設定する。

  - spring.datasource.password

    データベース・ユーザーのパスワードを設定する。

  - spring.datasource.driver-class-name

    ドライバのクラス名を設定する。変更不要である。

  - spring.jpa.database

    データベース（DBMS）の種類を設定する。変更不要である。

  - spring.jpa.hibernate.ddl-auto

    データベースのスキーマの生成方法を設定する。`none` のまま変更しないこと。`update` を設定すると、トークンを格納するカラムの型が変更され、トークンを保存できなくなる。

  - jwt-server.login-timeout（省略可）

    ログインしていないセッションの有効期限を秒で設定する。省略時は 600 秒である。セッションは未認証のアクセスでも作成されるため、ログインするまでは短い有効期限とする。アイデンティティプロバイダーでのログインにこれより長い時間がかかると、ログインに失敗する。ログイン後の有効期限は tomcat の設定（省略時は30分）に従う。

  - jwt-server.idp-connect-timeout, jwt-server.idp-read-timeout（省略可）

    アイデンティティプロバイダーのトークンエンドポイントへの接続、および応答待ちのタイムアウトを秒で設定する。省略時はそれぞれ 10 秒、30 秒である。アイデンティティプロバイダーが応答しない場合、この時間が経過するとエラーとなり、保存されているトークンは変更されない。リフレッシュトークンのローテーションを利用している場合、応答待ちのタイムアウトを短くしすぎると、更新後のリフレッシュトークンを受け取れずトークンの再生成が必要になることがある。

  - jwt-server.refresh-token-rotation（省略可）

    アイデンティティプロバイダーでリフレッシュトークンのローテーション（Keycloak の「Revoke Refresh Token」）を有効にしている場合に `true` を設定する。省略時は `false` である。設定すると、Web 画面でトークンを再生成する際、セッション内のリフレッシュトークンが使用済みと分かる場合はそれを送らずに再認証を行い、アイデンティティプロバイダーに再利用として記録されることを避ける。ローテーションを有効にしていない場合は設定しないこと。詳細は [keycloak.md](keycloak.md) を参照する。

#### 他標準プロバイダーの設定例

Google と Okta は Spring Security の標準設定で利用できる。プロバイダー側に登録するリダイレクト URI は、JWT Server を `https://jwt.example.org/` で公開する場合、`https://jwt.example.org/login/oauth2/code/oidc` とする。[Spring Security のプロバイダー設定](https://docs.spring.io/spring-security/reference/6.5/servlet/oauth2/login/core.html)

##### Google

Google でウェブアプリケーション用の OAuth クライアントを作成し、JWT Server のリダイレクト URI を登録する。発行されたクライアント ID とシークレットを設定する。

```properties
spring.security.oauth2.client.registration.oidc.client-id=CLIENT_ID
spring.security.oauth2.client.registration.oidc.client-secret=CLIENT_SECRET
spring.security.oauth2.client.registration.oidc.provider=google
spring.security.oauth2.client.provider.google.authorization-uri=https://accounts.google.com/o/oauth2/v2/auth?access_type=offline&prompt=consent
user-claim=sub
```

`access_type=offline` でリフレッシュトークンを要求し、`prompt=consent` で既に許可したユーザにも同意画面を表示する。ただし、GoogleのアクセストークンはJWTではない。[Google の OpenID Connect 設定](https://developers.google.com/identity/openid-connect/openid-connect)

##### Okta

Okta で OIDC の Web アプリケーションを作成し、JWT Server のリダイレクト URI を登録する。グラントタイプは Authorization Code と Refresh Token を有効にする。この例ではカスタム認可サーバー `default` を使う。`YOUR_OKTA_DOMAIN` を利用環境の Okta ドメインに置き換え、認可サーバーのアクセスポリシーでクライアントにこれらのグラントを許可する。[Okta のリフレッシュトークン設定](https://developer.okta.com/docs/guides/refresh-tokens/) · [Okta の認可サーバー](https://developer.okta.com/docs/concepts/auth-servers/)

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

`offline_access` でリフレッシュトークンを要求する。JWT Server はトークン更新時にクライアント ID とシークレットをリクエスト本文で送るため、Okta 側でもトークンエンドポイントのクライアント認証方式を `client_secret_post` に設定する。[Okta のクライアント認証方式](https://developer.okta.com/docs/api/openapi/okta-oauth/guides/client-auth)

### JWT Serverのビルド

```
$ cd jwt-server
$ mvn package
```

### JWT Serverのデプロイ

```
$ sudo install -o tomcat -g tomcat -m 600 target/jwt-server.war /opt/tomcat/webapps/ROOT.war
```

`application.properties` はクライアントのシークレットとデータベースのパスワードを含み、warファイルにも格納される。warファイルは上記のように tomcat ユーザのみが読めるようにする。ソースコードのディレクトリも他のユーザが読めないようにする。

```
$ chmod 700 .
```

tomcatが起動していれば、配置したwarファイルは自動的に展開されて起動する。

デプロイ後にJWT Serverではなくtomcatの初期ページが表示される場合は、tomcatに含まれていた `ROOT` ディレクトリが残っている。tomcatを停止し、`/opt/tomcat/webapps/ROOT` ディレクトリを削除してからtomcatを起動する。

```
# systemctl stop tomcat
# rm -rf /opt/tomcat/webapps/ROOT
# systemctl start tomcat
```

## apache httpd のインストールと設定

### apache httpd から tomcat への連携設定

```
# vi /etc/httpd/conf.d/proxy-ajp.conf
```

（新規作成）

```
ProxyPass / ajp://localhost:8009/ secret=SECRET
ProxyPassReverse / ajp://localhost:8009/ secret=SECRET
```

「secret=」にはtomcatの `server.xml` で設定したパスワードと同じ値を設定する。値が一致しない場合、アクセスは403エラーとなる。

SELinuxの設定を変更し、tomcatへのネットワーク接続を許可する。

```
# setsebool -P httpd_can_network_connect 1
```

### http から https へのリダイレクト

`ProxyPass` の設定は http（80番ポート）にも適用される。http でアクセスするとパスフレーズやトークンが暗号化されずに送受信されるため、http へのアクセスはすべて https にリダイレクトする。https（mod_ssl）は設定済とする。

```
# vi /etc/httpd/conf.d/redirect.conf
```

（新規作成）

```
<VirtualHost *:80>
    RewriteEngine On
    RewriteRule ^ https://%{HTTP_HOST}%{REQUEST_URI} [R=301,L]
</VirtualHost>
```

80番ポートを利用しない場合は、`/etc/httpd/conf/httpd.conf` の `Listen 80` をコメントにしてもよい。

### リクエスト数の制限（推奨）

`/jwt` および `/chpass` は jwt-logon、jwt-agent から認証なしでアクセスされる。JWT Server は、パスフレーズを持つユーザのエラーをクライアントのアドレス毎（IPv6 の場合は /64 のプレフィックス毎）に1分あたり30件まで記録するが、リクエストそのものは制限しない。大量のリクエストによりサービスが利用できなくなること、およびエラーの記録によりデータベースが肥大することを防ぐため、apache httpd でリクエスト数を制限する。

ここでは mod_qos を利用する例を示す。mod_qos は EPEL からインストールする。

```
# dnf -y install epel-release
# dnf -y install mod_qos
```

```
# vi /etc/httpd/conf.d/qos.conf
```

（新規作成）

```
# 制限を超えたときのステータスコード
QS_ErrorResponseCode 429

# クライアントのアドレス毎の同時接続数
QS_SrvMaxConnPerIP 50

# クライアントのアドレス毎の /jwt、/chpass へのリクエスト数（60秒あたり600回）
# /init_jwt はテスト用であるが、念のため対象に含める
SetEnvIf Request_URI "^/(jwt|chpass|init_jwt)$" JwtApi=1
QS_ClientEventLimitCount 600 60 JwtApi

# /jwt、/chpass を同時に処理する数（全クライアントの合計）
QS_LocRequestLimitMatch "^/(jwt|chpass|init_jwt)$" 100
```

  - QS_SrvMaxConnPerIP

    一つのアドレスからの同時接続数の上限。超えた接続は切断される。

  - QS_ClientEventLimitCount

    一つのアドレスからの `/jwt`、`/chpass` へのリクエスト数の上限。超えると、指定した秒数が経過するまで、そのアドレスからのリクエストは Web 画面も含めてすべて拒否される。他のアドレスには影響しない。

  - QS_LocRequestLimitMatch

    `/jwt`、`/chpass` を同時に処理する数の上限。tomcat のスレッドやデータベースの接続が `/jwt`、`/chpass` で占有されることを防ぐ。

上記の値は例である。次の点を考慮して決めること。

  - ログインノードや NAT のように多数のユーザが同じアドレスを共有する場合、そのユーザ全員のリクエストが一つのアドレスとして数えられる。jwt-agent はトークンの有効期限が切れる前に定期的にアクセスする。
  - 制限を超えたリクエストに対し jwt-logon、jwt-agent はエラーとなる。冗長構成の場合は次の JWT Server を試みる。制限は JWT Server 毎に独立である。
  - apache httpd の前段にロードバランサやリバースプロキシがある場合、クライアントのアドレスはそれらのアドレスとなる。その場合は前段の装置で制限する。

エラーの記録（`errors` テーブル）は自動では削除されない。必要に応じて古い記録を削除する。冗長構成の場合 `errors` テーブルはレプリケーションされないため、それぞれのサーバで削除する。

```
MariaDB [jwtserverdb]> DELETE FROM errors WHERE date < NOW() - INTERVAL 90 DAY;
```

### apache httpd の自動起動設定および起動

```
# systemctl enable httpd
# systemctl start httpd
```

# JWT Serverの更新

JWT Serverのバージョンによってはデータベース・スキーマの変更手順が必要な可能性がありますので、リリースノートを必ず確認してください。

データベース・スキーマの変更が必要な場合は更新されたDDLをMySQL上で実行しデータベースを更新します。データベース・スキーマの変更がない場合、この手順は不要なので次の手順に進んでください。

```
$ mysql -u jwtserver -p jwtserverdb < jwt-server/ddl/jwt-server.ddl
Enter password: DBPASSWORD …データベース・ユーザーのパスワード
```

なお、DDLは `CREATE TABLE IF NOT EXISTS` で記述されているため、DDLの再実行では新規テーブルの追加のみが行われ、既存テーブルのカラム定義の変更は反映されません。既存テーブルの変更が必要な場合は、後述のバージョン毎の手順に従ってください。

「JWT Serverのビルド」の手順に従ってビルドし、正常にビルドできることを確認します。

apache httpd、tomcat の順で停止します。

```
# systemctl stop httpd
# systemctl stop tomcat
```

「JWT Serverのデプロイ」の手順に従い、デプロイを実施します。

tomcat、apache httpd の順で起動します。

```
# systemctl start tomcat
# systemctl start httpd
```

## 1.3.0 から 1.3.1 への更新

設定プロパティ、発行済のパスフレーズの変更は不要です。データベース・スキーマの変更も必須ではありませんが、下記のインデックスの追加を推奨します。`application.properties` の `spring.main.allow-circular-references=true` は不要になったので、削除して構いません。

1.2.0 以前から 1.3.1 へ更新する場合は、「1.2.0 以前から 1.3.0 への更新」の作業（設定プロパティ名、リダイレクトURI、カラム長の変更）もあわせて必要です。

保存されているトークンは、ユーザがアクセストークンを取得するか、パスフレーズを変更した時に新しい形式に変換されます。1.3.0 以前の JWT Server は新しい形式を復号できず認証エラーとなるため、冗長構成の場合はすべてのサーバを同時に更新してください。1.3.0 以前に戻す場合はトークンの再生成が必要です。

変換されていないトークン、およびデータベースのバックアップに含まれるトークンは、古い形式のままです。データベースやそのバックアップが漏洩した可能性がある場合は、トークンを再生成し、アイデンティティプロバイダーでリフレッシュトークンを無効にしてください。

あわせて下記の設定を行うことを推奨します。

  - tomcat を最新のバージョンに更新する
  - 「セッションの設定」
  - 「JWT Serverのデプロイ」の war ファイルのアクセス権
  - 「http から https へのリダイレクト」
  - 「リクエスト数の制限（推奨）」

### インデックスの追加（推奨）

`errors`、`issues` テーブルは、アクセストークンの取得のたび、およびWebページの表示のたびに `user` で検索されます。`user` のインデックスがない場合はテーブル全体を走査するため、インデックスを追加することを推奨します。追加しなくても JWT Server は動作します。JWT Server を停止する必要はありません。

```
$ mysql -u jwtserver -p jwtserverdb
Enter password: DBPASSWORD …データベース・ユーザーのパスワード
MariaDB [jwtserverdb]> ALTER TABLE `errors` ADD INDEX `user` (`user`);
MariaDB [jwtserverdb]> ALTER TABLE `issues` ADD INDEX `user` (`user`);
MariaDB [jwtserverdb]> quit
```

冗長構成の場合は、すべてのサーバで実行してください。`errors`、`issues` テーブルはレプリケーションされません。

## 1.2.0 以前から 1.3.0 への更新

1.3.0 では設定プロパティ名、リダイレクトURI、データベース・スキーマが変更されています。上記の更新手順に加えて、以下の作業が必要です。

### 設定プロパティ名の変更

「JWT Serverの設定」に従い、ビルド前に `application.properties` の `spring.security.oauth2.client.registration.keycloak.*` と `spring.security.oauth2.client.provider.keycloak.*` を `oidc` に変更し、`provider` の値を `keycloak` から `oidc` に変更します。

### リダイレクトURIの変更

設定プロパティ名の変更にともない、JWT ServerのリダイレクトURIのパスが `/login/oauth2/code/keycloak` から `/login/oauth2/code/oidc` に変わります。Keycloakのクライアント設定の「Valid redirect URIs」に変更前のパスを登録している場合は、変更後のパスに更新してください。更新しないと、ログイン時にKeycloakで `Invalid parameter: redirect_uri` エラーとなります。

### カラム長の変更

`errors`、`issues`、`tokens`、`token_time` テーブルの `user`、および `tokens` テーブルの `audience`、`iv` のカラム長が varchar(255) に拡張されています。apache httpd と tomcat を停止した後、デプロイの前に以下を実施します。

データベースのバックアップを取得します。

```
$ mysqldump -u jwtserver -p jwtserverdb > jwtserverdb-backup.sql
Enter password: DBPASSWORD …データベース・ユーザーのパスワード
```

カラム長を変更します。`MODIFY` はカラム定義全体を置き換えるため、`NOT NULL` を省略しないでください。

```
$ mysql -u jwtserver -p jwtserverdb
Enter password: DBPASSWORD …データベース・ユーザーのパスワード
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

変更結果を確認します。

```
MariaDB [jwtserverdb]> SHOW CREATE TABLE `errors`;
MariaDB [jwtserverdb]> SHOW CREATE TABLE `issues`;
MariaDB [jwtserverdb]> SHOW CREATE TABLE `tokens`;
MariaDB [jwtserverdb]> SHOW CREATE TABLE `token_time`;
MariaDB [jwtserverdb]> quit
```

冗長構成の場合は、すべてのサーバで上記の `ALTER TABLE` を実行してください。[redundancy.md](redundancy.md) の設定でレプリケーションされるのは一部のテーブルのみで、`errors`、`issues` テーブルの変更は他のサーバに反映されません。レプリケーションされるテーブルについても、他のサーバで同じ `ALTER TABLE` を再度実行して問題ありません。

`ALTER TABLE` が `Specified key was too long` で失敗する場合は、InnoDBの行フォーマットが COMPACT または REDUNDANT になっている可能性があります。`ALTER TABLE tokens ROW_FORMAT=DYNAMIC;` で行フォーマットを変更してから再度実行してください。

### token_time テーブルのレプリケーション（冗長構成の場合、推奨）

冗長構成の場合は、すべてのサーバで発行日時が表示されるよう、`token_time` テーブルもレプリケーションすることを推奨します。手順は [redundancy.md](redundancy.md) の「既存の冗長構成に token_time テーブルのレプリケーションを追加する場合」を参照してください。

# ユーザ毎にScopeを変更する場合

ユーザ毎にScopeを変更する場合は [keycloak.md](keycloak.md) を参照しユーザ毎にScopeを変更する設定を行ってください。さらにJWT Serverでは、下記のプロパティを設定してください。

```properties
spring.security.oauth2.client.registration.oidc.scope=openid,scope-1,scope-2
```

scope-1 および scope-2 はユーザ毎に変更させたいScopeです。すべてのScopeをここに記述してください。ここに記述するScopeは、すべてKeycloakでクライアントに関連付けておく必要があります。関連付けられていないScopeを記述すると、ログイン時に `invalid_scope` エラーとなります。
