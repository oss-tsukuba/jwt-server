# JWT Server の冗長化設定

それぞれのJWT Serverが利用するMariaDB Serverをマルチソースレプリケーション化する
ことでJWT Serverを冗長構成で稼働させることができる。

## 本書前提

* JWT Serverが利用するMariaDB Serverの設定ができている（JWT Serverのインストールマニュアル参照）
* データベース名はjwtserverdbとする
* ２台のJWT Serverでの冗長構成とし、それぞれが利用するMariaDB ServerをServer1、Server2と呼ぶ

## Server1の設定

### 設定ファイルの変更

つぎの内容のファイルを作成し、/etc/my.cnf.d 配下に配置する。仮にmysql.cnfとする。

```
[mysqld]
log-bin
server-id=1
log-basename=master1

auto_increment_increment=5
auto_increment_offset=1

replicate-do-table=jwtserverdb.tokens
replicate-do-table=jwtserverdb.token_time

master_retry_count=0
```

- log-bin: バイナリログを有効化する。
- server-id: ユニークなIDを指定する。
- log-basename: ログのファイル名を指定する。
- auto_increment_increment, auto_increment_offset: Server2と重複しないように連続するカラム値の間隔を指定する。
- replicate-do-table: レプリケーションを実行するテーブルを指定する。複数のテーブルを指定する場合は、テーブル毎に1行ずつ記述する。指定したテーブル以外はレプリケーションされない。
- master_retry_count: マスタに接続できない場合に接続を試みる回数を指定する（0:無限）。

サーバを再起動する。

```
# systemctl restart mariadb
```

### マスタ/スレーブの設定

レプリケーション用のユーザ（replica）を作成し権限を設定する。パスワード（PASSWORD）はServer2の設定で利用する。

```
CREATE USER 'replica'@'%' IDENTIFIED BY 'PASSWORD';
RESET MASTER;
GRANT REPLICATION SLAVE ON *.* TO 'replica'@'%';
```

スレーブの設定を行う。

```
CHANGE MASTER TO
 MASTER_HOST = 'Server2',
 MASTER_PORT = 3306,
 MASTER_USER = 'replica',
 MASTER_PASSWORD = 'PASSWORD',
 MASTER_CONNECT_RETRY = 10,
 MASTER_USE_GTID = slave_pos;
START SLAVE;
```

- MASTER_HOST: マスタのホストを設定する。ここではServer2を指定する。
- MASTER_PORT: Server2のポート番号を指定する。
- MASTER_USER: レプリケーション用にServer2で作成したユーザを指定する。
- MASTER_PASSWORD: Server2で指定したパスワードを指定する。
- MASTER_CONNECT_RETRY: 接続を試行する間隔を指定する（デフォルトは60秒）。
- MASTER_USE_GTID: GTIDを利用してレプリケーションを行う。

## Server2の設定

### 設定ファイルの変更

つぎの内容のファイルを作成し、/etc/my.cnf.d 配下に配置する。仮にmysql.cnfとする。

```
[mysqld]
log-bin
server-id=2
log-basename=master2

auto_increment_increment=5
auto_increment_offset=2

replicate-do-table=jwtserverdb.tokens
replicate-do-table=jwtserverdb.token_time

master_retry_count=0
```

- log-bin: バイナリログを有効化する。
- server-id: ユニークなIDを指定する。
- log-basename: ログのファイル名を指定する。
- auto_increment_increment, auto_increment_offset: Server1と重複しないように連続するカラム値の間隔を指定する。
- replicate-do-table: レプリケーションを実行するテーブルを指定する。複数のテーブルを指定する場合は、テーブル毎に1行ずつ記述する。指定したテーブル以外はレプリケーションされない。
- master_retry_count: マスタに接続できない場合に接続を試みる回数を指定する（0:無限）。

サーバを再起動する。

```
# systemctl restart mariadb
```

### マスタ/スレーブの設定

レプリケーション用のユーザ（replica）を作成し権限を設定する。パスワード（PASSWORD）はServer1の設定で利用する。

```
CREATE USER 'replica'@'%' IDENTIFIED BY 'PASSWORD';
RESET MASTER;
GRANT REPLICATION SLAVE ON *.* TO 'replica'@'%';
```

スレーブの設定を行う。

```
CHANGE MASTER TO
 MASTER_HOST = 'Server1',
 MASTER_PORT = 3306,
 MASTER_USER = 'replica',
 MASTER_PASSWORD = 'PASSWORD',
 MASTER_CONNECT_RETRY = 10,
 MASTER_USE_GTID = slave_pos;
START SLAVE;
```

- MASTER_HOST: マスタのホストを設定する。ここではServer1を指定する。
- MASTER_PORT: Server1のポート番号を指定する。
- MASTER_USER: レプリケーション用にServer1で作成したユーザを指定する。
- MASTER_PASSWORD: Server1で指定したパスワードを指定する。
- MASTER_CONNECT_RETRY: 接続を試行する間隔を指定する（デフォルトは60秒）。
- MASTER_USE_GTID: GTIDを利用してレプリケーションを行う。

## 既存の冗長構成に token_time テーブルのレプリケーションを追加する場合

`replicate-do-table=jwtserverdb.token_time` を設定していない冗長構成では、`token_time` テーブルの内容がサーバ間で異なっている。そのまま設定を追加すると、一方のサーバにのみ存在するユーザの行が他方で追加された際に `Duplicate entry` エラーとなり、レプリケーションが停止する。

設定を追加する前に、すべてのJWT Serverを停止し、それぞれのMariaDB Serverで `token_time` テーブルの内容を削除しておく。

```
# mysql -u root
MariaDB [(none)]> SET sql_log_bin = 0;
MariaDB [(none)]> DELETE FROM jwtserverdb.token_time;
MariaDB [(none)]> quit
```

その後、それぞれのサーバの設定ファイルに `replicate-do-table=jwtserverdb.token_time` を追加し、MariaDB Serverを再起動する。

```
# systemctl restart mariadb
```

`token_time` テーブルはメニュー画面にトークンの発行日時を表示するために利用している。内容を削除すると、次にトークンを発行するまで発行日時が表示されなくなるが、発行済みのトークンには影響しない。

## 運用時の障害について

### サーバダウン時

一方のサーバがダウンし復旧した場合、何もせずとも同期が再開し正常に稼働する。

### Server1、Server2のネットワーク障害時

Server1、Server2間のネットワークに障害が発生し、その間にServer1、およびServer2の両者にて
パスフレーズの変更が行われた場合、ネットワーク障害解消後にサーバ間の状態に齟齬が生じる。
この状態を解消させるにはどちらかのサーバにてパスフレーズの変更を行う必要がある。
また、トークンの取得が行われた場合も齟齬は生じるが、トークンの再取得にてその状態は
解消される。

### リフレッシュトークンのローテーションを有効にしている場合

Keycloakでリフレッシュトークンのローテーションを有効にしている場合、レプリケーションが遅延または停止している間に
複数のサーバでトークンの取得が行われると、使用済みのリフレッシュトークンが使われることになり、
保存されているトークンがすべてのサーバで使えなくなる。この状態はレプリケーションが再開しても解消されず、
トークンの再生成が必要となる。このため、冗長構成ではリフレッシュトークンのローテーションを有効にしないことを推奨する。
詳細は [keycloak.md](keycloak.md) を参照する。
