# Redundant JWT Servers

JWT servers can be redundant by multi-source replication of the MariaDB
servers used by each JWT server.

## Assumptions

* The MariaDB server used by the JWT server is set up (see the installation manual of the JWT server)
* The database name is jwtserverdb
* Two JWT servers are redundant, and the MariaDB servers used by them are called Server1 and Server2

## Settings of Server1

### Change the configuration file

Create a file with the following content, and place it under /etc/my.cnf.d. In this document, it is mysql.cnf.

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

- log-bin: Enable the binary log.
- server-id: Specify a unique ID.
- log-basename: Specify the file name of the logs.
- auto_increment_increment, auto_increment_offset: Specify the interval of the successive column values so that they do not conflict with those of Server2.
- replicate-do-table: Specify the table to be replicated. To specify multiple tables, write one line for each table. The tables that are not specified are not replicated.
- master_retry_count: Specify the number of attempts to connect to the master when it cannot be connected (0: infinite).

Restart the server.

```
# systemctl restart mariadb
```

### Master/slave settings

Create a user for the replication (replica), and grant the privilege. The password (PASSWORD) is used in the settings of Server2.

```
CREATE USER 'replica'@'%' IDENTIFIED BY 'PASSWORD';
RESET MASTER;
GRANT REPLICATION SLAVE ON *.* TO 'replica'@'%';
```

Set up the slave.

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

- MASTER_HOST: Specify the host of the master. Server2 is specified here.
- MASTER_PORT: Specify the port number of Server2.
- MASTER_USER: Specify the user created on Server2 for the replication.
- MASTER_PASSWORD: Specify the password specified on Server2.
- MASTER_CONNECT_RETRY: Specify the interval of the connection attempts (the default is 60 seconds).
- MASTER_USE_GTID: Replicate using GTID.

## Settings of Server2

### Change the configuration file

Create a file with the following content, and place it under /etc/my.cnf.d. In this document, it is mysql.cnf.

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

- log-bin: Enable the binary log.
- server-id: Specify a unique ID.
- log-basename: Specify the file name of the logs.
- auto_increment_increment, auto_increment_offset: Specify the interval of the successive column values so that they do not conflict with those of Server1.
- replicate-do-table: Specify the table to be replicated. To specify multiple tables, write one line for each table. The tables that are not specified are not replicated.
- master_retry_count: Specify the number of attempts to connect to the master when it cannot be connected (0: infinite).

Restart the server.

```
# systemctl restart mariadb
```

### Master/slave settings

Create a user for the replication (replica), and grant the privilege. The password (PASSWORD) is used in the settings of Server1.

```
CREATE USER 'replica'@'%' IDENTIFIED BY 'PASSWORD';
RESET MASTER;
GRANT REPLICATION SLAVE ON *.* TO 'replica'@'%';
```

Set up the slave.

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

- MASTER_HOST: Specify the host of the master. Server1 is specified here.
- MASTER_PORT: Specify the port number of Server1.
- MASTER_USER: Specify the user created on Server1 for the replication.
- MASTER_PASSWORD: Specify the password specified on Server1.
- MASTER_CONNECT_RETRY: Specify the interval of the connection attempts (the default is 60 seconds).
- MASTER_USE_GTID: Replicate using GTID.

## Add the replication of the token_time table to existing redundant servers

In a redundant setup without `replicate-do-table=jwtserverdb.token_time`, the contents of the `token_time` table are different among the servers. If the setting is added as it is, the replication stops with a `Duplicate entry` error when a row of a user that exists only on one server is added on the other server.

Before adding the setting, stop all the JWT servers, and delete the contents of the `token_time` table on each MariaDB server.

```
# mysql -u root
MariaDB [(none)]> SET sql_log_bin = 0;
MariaDB [(none)]> DELETE FROM jwtserverdb.token_time;
MariaDB [(none)]> quit
```

Then, add `replicate-do-table=jwtserverdb.token_time` to the configuration file of each server, and restart the MariaDB servers.

```
# systemctl restart mariadb
```

The `token_time` table is used to display the date of issue of the token in the menu page. When the contents are deleted, the date of issue is not displayed until a token is issued next time, but the issued tokens are not affected.

## Failures in operation

### Server down

When one of the servers goes down and recovers, the synchronization resumes and the servers work normally without any operation.

### Network failure between Server1 and Server2

When the network between Server1 and Server2 fails, and a passphrase is changed on both Server1 and Server2
during the failure, the states of the servers become inconsistent after the network recovers.
To resolve it, the passphrase needs to be changed on either server.
The states also become inconsistent when a token is retrieved, but it is resolved by retrieving
a token again.

### When refresh token rotation is enabled

When refresh token rotation is enabled in Keycloak, and tokens are retrieved on multiple servers
while the replication is delayed or stopped, a refresh token that has already been used is used,
and the stored tokens become unusable on all the servers. This is not resolved even when the replication resumes,
and the tokens need to be re-generated. For this reason, it is recommended not to enable refresh token rotation in a redundant setup.
See [keycloak.md](keycloak.md) for details.
