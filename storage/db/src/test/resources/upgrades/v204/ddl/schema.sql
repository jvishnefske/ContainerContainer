--#if postgresql
-- Partitions will be added to this table instead of this definition following converter v182
-- It is not here by default due to psql versions < 10 don't have PARTITION keyword
--#endif
CREATE TABLE node_events_tmp (
--#if postgresql mysql mssql derby
    tmp_event_id BIGINT        NOT NULL,
    timestamp    BIGINT        NOT NULL,
--#endif
--#if postgresql mysql derby
    event_type   SMALLINT      NOT NULL,
--#endif
--#if mssql
     event_type TINYINT       NOT NULL,
--#endif
--#if oracle
    tmp_event_id NUMBER(19, 0) NOT NULL,
    timestamp    NUMBER(19, 0) NOT NULL,
    event_type   NUMBER(5, 0)  NOT NULL,
--#endif
    path         VARCHAR(1344) NOT NULL,
--#if postgresql mysql mssql derby
    hints        VARCHAR(4096),
--#endif
--#if oracle
    hints        VARCHAR(4000),
--#endif
    CONSTRAINT node_events_tmp_pk PRIMARY KEY (tmp_event_id)
);

CREATE INDEX node_events_tmp_idx
    ON node_events_tmp (timestamp, tmp_event_id);

CREATE TABLE binaries_tasks
(
--#if postgresql mysql mssql derby
    id              BIGINT      NOT NULL,
--#endif
--#if oracle
    id              NUMBER(19, 0)      NOT NULL,
--#endif
    sha1            VARCHAR(40) NOT NULL,
--#if postgresql mysql mssql derby
    time            BIGINT      NOT NULL,
--#endif
--#if oracle
    time            NUMBER(19, 0)      NOT NULL,
--#endif
    local_repo_key  VARCHAR(64) NOT NULL,
    remote_url_hash INT,
--#if postgresql mysql mssql derby
    start_time      BIGINT,
--#endif
--#if oracle
    start_time      NUMBER(19, 0),
--#endif
    count           INT    NOT NULL,
    server_id       VARCHAR(128),
    CONSTRAINT binaries_tasks_pk PRIMARY KEY (id)
);

--#if postgresql mysql mssql oracle
CREATE INDEX binaries_tasks_count_idx ON binaries_tasks (count);
--#endif

CREATE INDEX binaries_tasks_time_idx ON binaries_tasks (time);

CREATE INDEX binaries_tasks_start_time_idx ON binaries_tasks (start_time);

CREATE INDEX binaries_tasks_server_id_idx ON binaries_tasks (server_id);

--#if derby
CREATE INDEX binaries_tasks_count_idx ON binaries_tasks (count);
--#endif

CREATE INDEX binaries_tasks_repo_key_idx ON binaries_tasks (local_repo_key);
