-- Dedicated read-only monitoring account; isolated local test environment.
CREATE USER 'exporter'@'%' IDENTIFIED BY 'loadtest-metrics-only' WITH MAX_USER_CONNECTIONS 3;
GRANT PROCESS, REPLICATION CLIENT, SELECT ON *.* TO 'exporter'@'%';
