# Keycloak 設定手順

本書ではJWT ServerでKeycloakを利用する際の最低限の設定について説明する。なお、Keycloakはすでにインストールされており、利用可能な状態であることを前提とする。

管理者ユーザでログインし設定を行う。

## レルムの作成

「Create realm」より、レルム「hpci」を作成する。

## クライアントの作成

レルム「hpci」配下に、クライアント「hpci-jwt-server」を作成する。「Client authentication」をONとし、confidentialクライアントとすることが望ましい（古いバージョンのKeycloakでは「Access Type」をconfidentialとする）。

「Valid redirect URIs」には、JWT ServerのリダイレクトURIを設定する。JWT ServerのURLが `https://jwt-server.example.org/` の場合は `https://jwt-server.example.org/login/oauth2/code/oidc` となる。設定しない場合、ログイン時に `Invalid parameter: redirect_uri` エラーとなる。

「Valid post logout redirect URIs」には、JWT ServerのURLを設定する。JWT ServerのURLが `https://jwt-server.example.org/` の場合は `https://jwt-server.example.org` となる。設定しない場合は「Valid redirect URIs」の値が使われるが、上記のリダイレクトURIとは一致しないため、「IdP Logout」の実行時にKeycloakで `Invalid redirect uri` エラーとなり、Keycloakからログアウトされない。

## ユーザの作成

「Users」メニューより、必要に応じてユーザを作成する。

## リフレッシュトークンのローテーションを有効にする場合

レルムの「Realm settings」→「Tokens」で「Revoke Refresh Token」を有効にすると、リフレッシュトークンは一度使うと無効になり、アクセストークンの取得のたびに新しいリフレッシュトークンが発行される。JWT Serverは新しいリフレッシュトークンを保存するので、この設定でも利用できる。

同じユーザーのトークン操作は、1台の JWT Server 内で順番に実行する。

ブラウザーからパスフレーズを生成するときは、まずセッション内のリフレッシュトークンを使う。jwt-agent や jwt-logon が先にそのトークンを使用した場合など、IdP が `invalid_grant` を返すと認可フローを開始し、認証成功後に新しいトークンを保存する。

この動作でトークンは生成できるが、IdP は使用済みのリフレッシュトークンを再利用と判断する。Keycloak はそのたびに `REFRESH_TOKEN_ERROR` イベントを記録し、そのログインで発行したトークンを無効にする。これを避けるには、ローテーションを有効にする場合に JWT Server の `application.properties` で `jwt-server.refresh-token-rotation=true` を設定する。設定すると、保存されているトークンがそのブラウザーのセッションで保存した後に変更されていて、セッション内のリフレッシュトークンが使用済みと分かる場合は、そのトークンを送らずに認可フローを開始する。ローテーションを有効にしない場合は設定しないこと。設定すると、jwt-agent や jwt-logon がアクセストークンを取得した後にトークンを再生成するたびに、不要な再認証が行われる。

データベースのレプリケーションが遅延または停止した冗長構成では、複数の JWT Server が同じリフレッシュトークンを送ることがある。Keycloak が再利用を検知すると、そのログインで発行したトークンが無効になる場合がある。新しいトークンを取得するにはパスフレーズを再生成する。

このため、JWT Server を冗長化する場合は、リフレッシュトークンのローテーションを有効にしないことを推奨する。ローテーションが無効であれば、使用済みのリフレッシュトークンも有効期限までは使えるので、データベースが遅れている JWT Server でもアクセストークンを取得できる。レプリケーションの停止がリフレッシュトークンの有効期限を超えた場合は、そのサーバでのトークンの取得は失敗するが、レプリケーションが再開して保存されているトークンが更新されれば解消される。

## ユーザ毎にトークンのScopeを変更する場合

Role毎にScopeを設定し、各ユーザにRoleを設定する。
Role:role-1に対してScope:scope-1を設定し、User:user1に設定する例をもとに説明する。

1.  **Realm Role を作成**

    -   `Realm roles` → `Create role`
    -   `role-1` を作成

2.  **Client Scope を作成**

    -   `Client scopes` → `Create client scope`
    -   `scope-1` を作成
    -   Protocol: `OpenID Connect`

3.  **Client Scope と Role を関連付け**

    -   `Client scopes` → `scope-1` → `Scope`
    -   `Assign role` で `role-1` を割り当てる

4.  **Include in token scope を ON にする【重要】**

    -   `Client scopes` → `scope-1` → `Settings`
    -   `Include in token scope` → **ON**

    OFF の場合、Role の判定が正しくても `scope-1` がアクセストークンの
    `scope` claim に含まれない。

5.  **Client に Client Scope を Optional で関連付け**

    -   `Clients` → 対象 Client → `Client scopes`
    -   `scope-1` を追加
    -   Assigned type: **Optional**

6.  **User と Role を関連付け**

    -   `Users` → `user1` → `Role mapping` → `Assign role`
    -   `role-1` を割り当てる
