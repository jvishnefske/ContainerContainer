CREATE TABLE unique_ids (
--#if postgresql mysql mssql derby
  index_type VARCHAR(32) NOT NULL,
  current_id BIGINT      NOT NULL,
--#endif
--#if oracle
  index_type VARCHAR2(32)  NOT NULL,
  current_id NUMBER(19, 0) NOT NULL,
--#endif
  CONSTRAINT unique_ids_pk PRIMARY KEY (index_type)
);

CREATE TABLE binaries (
--#if postgresql mysql mssql derby
  sha1       VARCHAR(40) NOT NULL,
  md5        VARCHAR(32) NOT NULL,
  bin_length BIGINT   NOT NULL,
  sha256     VARCHAR(64) NOT NULL,
--#endif
--#if oracle
  sha1       VARCHAR2(40)      NOT NULL,
  md5        VARCHAR2(32)      NOT NULL,
  bin_length NUMBER(19, 0) NOT NULL,
  sha256     VARCHAR2(64)      NOT NULL,
--#endif
  CONSTRAINT binaries_pk PRIMARY KEY (sha1)
);
CREATE UNIQUE INDEX binaries_md5_idx ON binaries (md5);
CREATE INDEX binaries_sha256_idx ON binaries (sha256);

CREATE TABLE binary_blobs (
--#if postgresql mysql mssql derby
  sha1 VARCHAR(40) NOT NULL,
--#endif
--#if postgresql
  data BYTEA,
--#endif
--#if mysql
  data LONGBLOB,
--#endif
--#if mssql
  data VARBINARY(MAX),
--#endif
--#if oracle
  sha1 VARCHAR2(40) NOT NULL,
--#endif
--#if derby oracle
  data BLOB,
--#endif
  CONSTRAINT binary_blobs_pk PRIMARY KEY (sha1)
);

CREATE TABLE nodes(
--#if postgresql mysql mssql derby
    node_id            BIGINT        NOT NULL,
--#endif
--#if postgresql derby
    node_type          SMALLINT      NOT NULL,
--#endif
--#if mysql
  node_type           TINYINT       NOT NULL,
--#endif
--#if mssql
  node_type           BIT           NOT NULL,
--#endif
--#if postgresql mysql mssql derby
    repo               VARCHAR(64)   NOT NULL,
    node_path          VARCHAR(1024) NOT NULL,
    node_name          VARCHAR(255)  NOT NULL,
--#endif
--#if postgresql mssql derby
    depth              SMALLINT      NOT NULL,
--#endif
--#if mysql
  depth               TINYINT       NOT NULL,
--#endif
--#if postgresql mysql mssql derby
    created            BIGINT        NOT NULL,
    created_by         VARCHAR(64),
    modified           BIGINT        NOT NULL,
    modified_by        VARCHAR(64),
    updated            BIGINT,
    bin_length         BIGINT,
    sha1_actual        VARCHAR(40),
    sha1_original      VARCHAR(1024),
    md5_actual         VARCHAR(32),
    md5_original       VARCHAR(1024),
    sha256             VARCHAR(64),
    repo_path_checksum VARCHAR(40),
--#endif
--#if oracle
  node_id             NUMBER(19, 0)  NOT NULL,
  node_type           NUMBER(5, 0)   NOT NULL,
  repo                VARCHAR2(64)   NOT NULL,
  node_path           VARCHAR2(1024) NOT NULL,
  node_name           VARCHAR2(255)  NOT NULL,
  depth               NUMBER(5, 0)   NOT NULL,
  created             NUMBER(19, 0)  NOT NULL,
  created_by          VARCHAR2(64),
  modified            NUMBER(19, 0)  NOT NULL,
  modified_by         VARCHAR2(64),
  updated             NUMBER(19, 0),
  bin_length          NUMBER(19, 0),
  sha1_actual         VARCHAR2(40),
  sha1_original       VARCHAR2(1024),
  md5_actual          VARCHAR2(32),
  md5_original        VARCHAR2(1024),
  sha256              VARCHAR2(64),
  repo_path_checksum  VARCHAR2(40),
--#endif
--#if postgresql mysql derby oracle
    CONSTRAINT nodes_pk PRIMARY KEY (node_id),
--#endif
--#if mssql
  CONSTRAINT nodes_pk PRIMARY KEY NONCLUSTERED (node_id),
--#endif
    CONSTRAINT nodes_binaries_fk FOREIGN KEY (sha1_actual) REFERENCES binaries (sha1)
);
--#if postgresql
CREATE UNIQUE INDEX nodes_repo_path_name_idx ON nodes (repo varchar_pattern_ops, node_path varchar_pattern_ops,
                                                       node_name varchar_pattern_ops);
CREATE INDEX nodes_node_path_idx ON nodes (node_path varchar_pattern_ops);
CREATE INDEX nodes_name_path_idx ON nodes (node_name varchar_pattern_ops, node_path varchar_pattern_ops);
--#endif
--#if mysql
CREATE INDEX nodes_repo_path_name_idx ON nodes (repo, node_path(255), node_name);
CREATE INDEX nodes_node_path_idx ON nodes (node_path(255));
CREATE INDEX nodes_name_path_idx ON nodes (node_name, node_path(255));
--#endif
--#if mssql
CREATE UNIQUE CLUSTERED INDEX nodes_repo_path_name_idx ON nodes (repo, node_path, node_name);
--#endif
--#if derby oracle
CREATE UNIQUE INDEX nodes_repo_path_name_idx ON nodes (repo, node_path, node_name);
--#endif
--#if mssql derby oracle
CREATE INDEX nodes_node_path_idx ON nodes (node_path);
CREATE INDEX nodes_name_path_idx ON nodes (node_name, node_path);
--#endif
CREATE INDEX nodes_sha1_actual_idx ON nodes (sha1_actual);
CREATE INDEX nodes_md5_actual_idx ON nodes (md5_actual);
CREATE INDEX nodes_sha256_idx ON nodes (sha256);
CREATE INDEX nodes_repo_created_idx ON nodes (repo, created);
--#if postgresql
CREATE INDEX nodes_pom_files_idx ON nodes (repo, depth, node_path varchar_pattern_ops) WHERE node_name LIKE '%.pom';
--#endif

--#if postgresql
ALTER TABLE nodes ALTER COLUMN node_path SET STATISTICS 1000;
ALTER TABLE nodes ALTER COLUMN sha256 SET STATISTICS 1000;
ALTER TABLE nodes ALTER COLUMN sha1_actual SET STATISTICS 1000;
ALTER TABLE nodes ALTER COLUMN repo SET STATISTICS 1000;
ALTER TABLE nodes ALTER COLUMN node_name SET STATISTICS 1000;
--#endif

--#if postgresql
-- Due to Postgres limitations:
-- Values larger than 1/3 of a buffer page cannot be indexed.
-- Customers that migrate from Mysql to Postgres with prop_value > 2712B
-- node_props indexed differently with the indexes:
-- CREATE INDEX node_props_node_id_idx ON node_props(node_id);
-- CREATE INDEX node_props_prop_key_node_id_idx ON node_props(prop_key, node_id);
--#endif

--#if postgresql
CREATE TABLE node_props
(
--#endif
--#if mysql mssql derby oracle
CREATE TABLE node_props (
--#endif
--#if postgresql mysql mssql derby
    prop_id    BIGINT NOT NULL,
    node_id    BIGINT NOT NULL,
    prop_key   VARCHAR(255),
    prop_value VARCHAR(4000),
--#endif
--#if oracle
  prop_id    NUMBER(19, 0) NOT NULL,
  node_id    NUMBER(19, 0) NOT NULL,
  prop_key   VARCHAR2(255),
  prop_value VARCHAR2(4000),
--#endif
    CONSTRAINT node_props_pk PRIMARY KEY (prop_id),
    CONSTRAINT node_props_nodes_fk FOREIGN KEY (node_id) REFERENCES nodes (node_id)
);
--#if mysql
CREATE INDEX node_props_node_prop_value_idx ON node_props(node_id, prop_key, prop_value(255));
CREATE INDEX node_props_prop_key_value_idx ON node_props (prop_key, prop_value(255));
--#endif
--#if mssql
CREATE INDEX node_props_prop_key_value_idx ON node_props (prop_key) INCLUDE(prop_value);
CREATE INDEX node_props_prop_value_key_idx ON node_props (prop_value) INCLUDE(prop_key);
CREATE INDEX node_props_node_prop_value_idx ON node_props(node_id) INCLUDE(prop_key, prop_value);
--#endif
--#if derby
CREATE INDEX node_props_node_id_idx ON node_props(node_id);
--#endif
--#if derby oracle
CREATE INDEX node_props_node_prop_value_idx ON node_props(node_id, prop_key, prop_value);
CREATE INDEX node_props_prop_key_value_idx ON node_props (prop_key, prop_value);
--#endif
--#if oracle
CREATE INDEX node_prop_nuget_lower_idx ON node_props (LOWER(prop_key), LOWER(prop_value));
--#endif

--#if postgresql
CREATE INDEX node_props_node_prop_value_idx ON node_props (node_id, prop_key varchar_pattern_ops, prop_value varchar_pattern_ops);
CREATE INDEX node_props_prop_key_value_idx ON node_props (prop_key varchar_pattern_ops, prop_value varchar_pattern_ops);
CREATE INDEX node_props_prop_value_key_idx ON node_props (prop_value varchar_pattern_ops, prop_key varchar_pattern_ops);
CREATE INDEX node_prop_nuget_partial_idx ON node_props ((lower(prop_value))) WHERE lower(prop_key)='nuget.id';
--#endif

--#if postgresql
ALTER TABLE node_props ALTER COLUMN prop_key SET STATISTICS 1000;
ALTER TABLE node_props ALTER COLUMN prop_value SET STATISTICS 1000;
--#endif

--#if postgresql
CREATE TABLE node_meta_infos
(
--#endif
--#if mysql mssql derby oracle
CREATE TABLE node_meta_infos (
--#endif
--#if postgresql mysql mssql derby
    node_id           BIGINT NOT NULL,
    props_modified    BIGINT,
    props_modified_by VARCHAR(64),
    props_md5         VARCHAR(32),
--#endif
--#if oracle
  node_id           NUMBER(19, 0) NOT NULL,
  props_modified    NUMBER(19, 0),
  props_modified_by VARCHAR2(64),
  props_md5         VARCHAR2(32),
--#endif
    CONSTRAINT node_meta_infos_pk PRIMARY KEY (node_id),
    CONSTRAINT node_meta_infos_nodes_fk FOREIGN KEY (node_id) REFERENCES nodes (node_id)
);

CREATE TABLE watches (
--#if postgresql mysql mssql derby
  watch_id BIGINT      NOT NULL,
  node_id  BIGINT      NOT NULL,
  username VARCHAR(255) NOT NULL,
  since    BIGINT      NOT NULL,
--#endif
--#if oracle
  watch_id NUMBER(19, 0) NOT NULL,
  node_id  NUMBER(19, 0) NOT NULL,
  username VARCHAR2(255)  NOT NULL,
  since    NUMBER(19, 0) NOT NULL,
--#endif
  CONSTRAINT watches_pk PRIMARY KEY (watch_id),
  CONSTRAINT watches_nodes_fk FOREIGN KEY (node_id) REFERENCES nodes (node_id)
);
CREATE INDEX watches_node_id_idx ON watches (node_id);

CREATE TABLE stats (
--#if postgresql mysql mssql derby
  node_id            BIGINT NOT NULL,
  download_count     BIGINT,
  last_downloaded    BIGINT,
  last_downloaded_by VARCHAR(64),
--#endif
--#if oracle
  node_id            NUMBER(19, 0) NOT NULL,
  download_count     NUMBER(19, 0),
  last_downloaded    NUMBER(19, 0),
  last_downloaded_by VARCHAR2(64),
--#endif
  CONSTRAINT stats_pk PRIMARY KEY (node_id),
  CONSTRAINT stats_nodes_fk FOREIGN KEY (node_id) REFERENCES nodes (node_id)
);

CREATE TABLE stats_remote (
--#if postgresql mysql mssql derby
  node_id            BIGINT NOT NULL,
  origin             VARCHAR(64),
  download_count     BIGINT,
  last_downloaded    BIGINT,
  last_downloaded_by VARCHAR(64),
--#endif
--#if oracle
  node_id            NUMBER(19, 0) NOT NULL,
  origin             VARCHAR2(64),
  download_count     NUMBER(19, 0),
  last_downloaded    NUMBER(19, 0),
  last_downloaded_by VARCHAR2(64),
--#endif
  path VARCHAR(1024),
  CONSTRAINT stats_remote_pk PRIMARY KEY (node_id, origin),
  CONSTRAINT stats_remote_nodes_fk FOREIGN KEY (node_id) REFERENCES nodes (node_id)
);

CREATE TABLE indexed_archives (
--#if postgresql mysql mssql derby
  archive_sha1        VARCHAR(40) NOT NULL,
  indexed_archives_id BIGINT   NOT NULL,
--#endif
--#if oracle
  archive_sha1        VARCHAR2(40)      NOT NULL,
  indexed_archives_id NUMBER(19, 0) NOT NULL,
--#endif
  CONSTRAINT indexed_archives_pk PRIMARY KEY (archive_sha1),
  CONSTRAINT indexed_archives_id_uq UNIQUE (indexed_archives_id),
  CONSTRAINT indexed_archives_binaries_fk FOREIGN KEY (archive_sha1) REFERENCES binaries (sha1)
);

CREATE TABLE archive_paths (
--#if postgresql mysql mssql derby
  path_id    BIGINT NOT NULL,
  entry_path VARCHAR(1024),
--#endif
--#if oracle
  path_id    NUMBER(19, 0) NOT NULL,
  entry_path VARCHAR2(1024),
--#endif
--#if postgresql mysql derby oracle
  CONSTRAINT archive_paths_pk PRIMARY KEY (path_id)
--#endif
--#if mssql
  CONSTRAINT archive_paths_pk PRIMARY KEY NONCLUSTERED (path_id)
--#endif
);
--#if postgresql derby oracle
CREATE UNIQUE INDEX archive_paths_path_idx ON archive_paths (entry_path);
--#endif
--#if mysql
CREATE INDEX archive_paths_path_idx ON archive_paths (entry_path(255));
--#endif
--#if mssql
CREATE UNIQUE CLUSTERED INDEX archive_paths_path_idx ON archive_paths (entry_path);
--#endif

CREATE TABLE archive_names (
--#if postgresql mysql mssql derby
  name_id    BIGINT NOT NULL,
  entry_name VARCHAR(255),
--#endif
--#if oracle
  name_id    NUMBER(19, 0) NOT NULL,
  entry_name VARCHAR2(255),
--#endif
--#if postgresql mysql derby oracle
  CONSTRAINT archive_names_pk PRIMARY KEY (name_id)
--#endif
--#if mssql
  CONSTRAINT archive_names_pk PRIMARY KEY NONCLUSTERED (name_id)
--#endif
);
--#if postgresql mysql derby oracle
CREATE UNIQUE INDEX archive_names_name_idx ON archive_names (entry_name);
--#endif
--#if mssql
CREATE UNIQUE CLUSTERED INDEX archive_names_name_idx ON archive_names (entry_name);
--#endif

CREATE TABLE indexed_archives_entries (
--#if postgresql mysql mssql derby
  indexed_archives_id BIGINT NOT NULL,
  entry_path_id       BIGINT NOT NULL,
  entry_name_id       BIGINT NOT NULL,
--#endif
--#if oracle
  indexed_archives_id NUMBER(19, 0) NOT NULL,
  entry_path_id       NUMBER(19, 0) NOT NULL,
  entry_name_id       NUMBER(19, 0) NOT NULL,
--#endif
  CONSTRAINT indexed_archives_entries_pk PRIMARY KEY (indexed_archives_id, entry_path_id, entry_name_id),
  CONSTRAINT indexed_archives_id_fk FOREIGN KEY (indexed_archives_id) REFERENCES indexed_archives (indexed_archives_id),
  CONSTRAINT entry_path_id_fk FOREIGN KEY (entry_path_id) REFERENCES archive_paths (path_id),
  CONSTRAINT entry_name_id_fk FOREIGN KEY (entry_name_id) REFERENCES archive_names (name_id)
);
CREATE INDEX indexed_entries_path_idx ON indexed_archives_entries (entry_path_id);
CREATE INDEX indexed_entries_name_idx ON indexed_archives_entries (entry_name_id);

--#if postgresql mssql derby oracle
CREATE SEQUENCE node_events_event_id_seq
--#endif
--#if postgresql mssql derby
    START WITH 1;
--#endif
--#if oracle
    START WITH 1
    MAXVALUE 9999999999999999999;
--#endif

CREATE TABLE node_events (
--#if postgresql derby
  event_id   BIGINT        NOT NULL,
--#endif
--#if mysql
  event_id   BIGINT        NOT NULL AUTO_INCREMENT,
--#endif
--#if mssql
  event_id   BIGINT        NOT NULL DEFAULT NEXT VALUE FOR node_events_event_id_seq,
--#endif
--#if postgresql mysql mssql derby
  timestamp  BIGINT        NOT NULL,
--#endif
--#if postgresql mysql derby
  event_type SMALLINT      NOT NULL,
--#endif
--#if mssql
  event_type TINYINT       NOT NULL,
--#endif
--#if oracle
    event_id   NUMBER(19, 0)                              NOT NULL,
    timestamp  NUMBER(19, 0)                              NOT NULL,
    event_type NUMBER(5, 0)                               NOT NULL,
--#endif
  path       VARCHAR(1344) NOT NULL,
--#if postgresql mysql mssql derby
  hints      VARCHAR(4096),
--#endif
--#if oracle
    hints      VARCHAR(4000),
--#endif
  repo      VARCHAR(64),
  CONSTRAINT node_events_pk PRIMARY KEY (event_id)
);
CREATE INDEX node_events_timestamp_event_id_type_idx
  ON node_events (timestamp, event_id, event_type);

CREATE INDEX node_events_repo_event_id
    ON node_events (repo, event_id);

--#if mssql derby
CREATE TABLE node_events_tmp (
     tmp_event_id   BIGINT    NOT NULL,
     timestamp  BIGINT        NOT NULL,
--#endif
--#if mssql
     event_type TINYINT       NOT NULL,
--#endif
--#if derby
     event_type SMALLINT      NOT NULL,
--#endif
--#if mssql derby
     path       VARCHAR(1344) NOT NULL,
     hints      VARCHAR(4096),
     CONSTRAINT node_events_tmp_pk PRIMARY KEY (tmp_event_id)
);
CREATE INDEX node_events_tmp_idx
  ON node_events_tmp (timestamp, tmp_event_id);
--#endif

--#if postgresql mssql derby oracle
CREATE SEQUENCE storage_events_event_id_seq
--#endif
--#if postgresql mssql derby
    START WITH 1;
--#endif
--#if oracle
    START WITH 1
    MAXVALUE 9999999999999999999;
--#endif

CREATE TABLE storage_events (
--#if postgresql derby
    event_id   BIGINT   NOT NULL,
--#endif
--#if mysql
    event_id   BIGINT        NOT NULL AUTO_INCREMENT,
--#endif
--#if mssql
    event_id   BIGINT      NOT NULL DEFAULT NEXT VALUE FOR storage_events_event_id_seq,
--#endif
--#if postgresql mysql mssql derby
    timestamp  BIGINT   NOT NULL,
    event_type SMALLINT NOT NULL,
    sha1       VARCHAR(40) NOT NULL,
    sha256     VARCHAR(64) NOT NULL,
    bin_length BIGINT   NOT NULL,
--#endif
--#if oracle
    event_id   NUMBER(19, 0) NOT NULL,
    timestamp  NUMBER(19, 0) NOT NULL,
    event_type NUMBER(5, 0)  NOT NULL,
    sha1       VARCHAR2(40)      NOT NULL,
    sha256     VARCHAR2(64)      NOT NULL,
    bin_length NUMBER(19, 0) NOT NULL,
--#endif
    data       VARCHAR(1024),
    CONSTRAINT storage_events_pk PRIMARY KEY (event_id)
);
--#if postgresql mysql mssql derby
CREATE INDEX storage_events_sha1_type_idx
    ON storage_events (sha1, event_type);
CREATE INDEX storage_events_bin_size_idx
    ON storage_events (bin_length);
--#endif
--#if oracle
CREATE INDEX storage_events_sha1_type_idx ON storage_events (sha1, event_type);
CREATE INDEX storage_events_bin_size_idx ON storage_events (bin_length);
--#endif

--#if postgresql
-- Partitions will be added to this table instead of this definition following converter v182
-- It is not here by default due to psql versions < 10 don't have PARTITION keyword
--#endif
--#if postgresql mysql oracle
CREATE TABLE node_events_tmp (
--#endif
--#if postgresql mysql
    tmp_event_id BIGINT        NOT NULL,
    timestamp    BIGINT        NOT NULL,
    event_type   SMALLINT      NOT NULL,
--#endif
--#if oracle
    tmp_event_id NUMBER(19, 0) NOT NULL,
    timestamp    NUMBER(19, 0) NOT NULL,
    event_type   NUMBER(5, 0)  NOT NULL,
--#endif
--#if postgresql mysql oracle
    path         VARCHAR(1344) NOT NULL,
--#endif
--#if postgresql mysql
    hints        VARCHAR(4096),
--#endif
--#if oracle
    hints        VARCHAR(4000),
--#endif
--#if postgresql mysql oracle
    CONSTRAINT node_events_tmp_pk PRIMARY KEY (tmp_event_id)
);
CREATE INDEX node_events_tmp_idx
    ON node_events_tmp (timestamp, tmp_event_id);
--#endif

CREATE TABLE tasks (
--#if postgresql mysql mssql derby
  task_type    VARCHAR(32)   NOT NULL,
  task_context VARCHAR(2048) NOT NULL,
  created      BIGINT,
--#endif
--#if postgresql
  task_id      BIGSERIAL     NOT NULL,
--#endif
--#if mssql
  task_id      BIGINT IDENTITY(1,1),
--#endif
--#if derby
  task_id      BIGINT GENERATED ALWAYS AS IDENTITY (START WITH 1, INCREMENT BY 1),
--#endif
--#if oracle
  task_type    VARCHAR2(32)   NOT NULL,
  task_context VARCHAR2(2048) NOT NULL,
  created      NUMBER(19, 0),
  task_id      NUMBER(19, 0) GENERATED ALWAYS AS IDENTITY,
--#endif
--#if postgresql mssql derby oracle
  CONSTRAINT tasks_pk PRIMARY KEY (task_id)
--#endif
--#if mysql
  task_id      BIGINT        NOT NULL AUTO_INCREMENT,
  CONSTRAINT pk_tasks PRIMARY KEY (task_id)
--#endif
);
--#if postgresql mssql derby oracle
CREATE INDEX tasks_type_context_idx ON tasks (task_type, task_context);
--#endif
--#if mysql
CREATE INDEX tasks_type_context_idx ON tasks (task_type, task_context(255));
--#endif

--#include conversion/{db}/{db}_v35_create_jobs_table.sql
CREATE INDEX jobs_index ON jobs (started, finished, job_status, job_type);

CREATE TABLE configs (
--#if postgresql mysql mssql derby
  config_name    VARCHAR(255) NOT NULL,
  last_modified  BIGINT       NOT NULL,
--#endif
--#if postgresql
  data           BYTEA        NOT NULL,
--#endif
--#if mysql
  data                LONGBLOB     NOT NULL,
--#endif
--#if mssql
  data        VARBINARY(MAX) NOT NULL,
--#endif
--#if oracle
  config_name VARCHAR2(255) NOT NULL,
  last_modified             NUMBER(19, 0),
--#endif
--#if derby oracle
  data                BLOB         NOT NULL,
--#endif
  CONSTRAINT configs_pk PRIMARY KEY (config_name)
);

CREATE TABLE builds
(
--#if postgresql mysql mssql derby
    build_id     BIGINT       NOT NULL,
    build_name   VARCHAR(255) NOT NULL,
    build_number VARCHAR(255) NOT NULL,
    build_date   BIGINT       NOT NULL,
    ci_url       VARCHAR(1024),
    created      BIGINT       NOT NULL,
    created_by   VARCHAR(64),
    modified     BIGINT,
    modified_by  VARCHAR(64),
    repo         VARCHAR(64)  NOT NULL DEFAULT 'artifactory-build-info',
--#endif
--#if postgresql mssql derby
    immutable    SMALLINT              DEFAULT NULL,
--#endif
--#if mysql
    immutable    TINYINT               DEFAULT NULL,
--#endif
--#if oracle
    build_id     NUMBER(19, 0)                                 NOT NULL,
    build_name   VARCHAR2(255)                                 NOT NULL,
    build_number VARCHAR2(255)                                 NOT NULL,
    build_date   NUMBER(19, 0)                                 NOT NULL,
    ci_url       VARCHAR2(1024),
    created      NUMBER(19, 0)                                 NOT NULL,
    created_by   VARCHAR2(64),
    modified     NUMBER(19, 0),
    modified_by  VARCHAR2(64),
    repo         VARCHAR2(64) DEFAULT 'artifactory-build-info' NOT NULL,
    immutable    NUMBER(5, 0) DEFAULT NULL,
--#endif
    CONSTRAINT builds_pk PRIMARY KEY (build_id)
);
CREATE UNIQUE INDEX builds_name_num_date_repo_idx ON builds (build_name, build_number, build_date, repo);
--#if postgresql
CREATE INDEX repo_build_name_date_desc_idx ON builds (repo, build_name, build_date DESC) INCLUDE (build_id, build_number);
--#endif
--#if mysql mssql derby oracle
CREATE INDEX repo_build_name_date_idx ON builds (repo, build_name, build_date);
--#endif

CREATE TABLE build_promotions
(
--#if postgresql mysql mssql derby
    build_id          BIGINT      NOT NULL,
    created           BIGINT      NOT NULL,
    created_by        VARCHAR(64),
    status            VARCHAR(64) NOT NULL,
    repo              VARCHAR(64),
    promotion_comment VARCHAR(1024),
    ci_user           VARCHAR(64),
--#endif
--#if oracle
    build_id          NUMBER(19, 0) NOT NULL,
    created           NUMBER(19, 0) NOT NULL,
    created_by        VARCHAR2(64),
    status            VARCHAR2(64)  NOT NULL,
    repo              VARCHAR2(64),
    promotion_comment VARCHAR2(1024),
    ci_user           VARCHAR2(64),
--#endif
    CONSTRAINT build_promotions_pk PRIMARY KEY (build_id, created),
    CONSTRAINT build_promotions_builds_fk FOREIGN KEY (build_id) REFERENCES builds (build_id)
);
CREATE INDEX build_promotions_status_idx ON build_promotions (status);

CREATE TABLE build_props (
--#if postgresql mysql mssql derby
  prop_id    BIGINT NOT NULL,
  build_id   BIGINT NOT NULL,
  prop_key   VARCHAR(255),
  prop_value VARCHAR(2048),
--#endif
--#if oracle
  prop_id    NUMBER(19, 0) NOT NULL,
  build_id   NUMBER(19, 0) NOT NULL,
  prop_key   VARCHAR2(255),
  prop_value VARCHAR2(2048),
--#endif
  CONSTRAINT build_props_pk PRIMARY KEY (prop_id),
  CONSTRAINT build_props_builds_fk FOREIGN KEY (build_id) REFERENCES builds (build_id)
);
CREATE INDEX build_props_build_id_idx ON build_props (build_id);
CREATE INDEX build_props_prop_key_idx ON build_props (prop_key);
--#if postgresql mssql derby oracle
CREATE INDEX build_props_prop_value_idx ON build_props (prop_value);
--#endif
--#if mysql
CREATE INDEX build_props_prop_value_idx ON build_props (prop_value(255));
--#endif

CREATE TABLE build_modules (
--#if postgresql mysql mssql derby
  module_id      BIGINT        NOT NULL,
  build_id       BIGINT        NOT NULL,
  module_name_id VARCHAR(1024) NOT NULL,
  type           VARCHAR(64),
--#endif
--#if oracle
  module_id      NUMBER(19, 0) NOT NULL,
  build_id       NUMBER(19, 0) NOT NULL,
  module_name_id VARCHAR2(1024) NOT NULL,
  type           VARCHAR2(64),
--#endif
  CONSTRAINT build_modules_pk PRIMARY KEY (module_id),
  CONSTRAINT build_modules_builds_fk FOREIGN KEY (build_id) REFERENCES builds (build_id)
);
CREATE INDEX build_modules_build_id_idx ON build_modules (build_id);

CREATE TABLE build_artifacts (
--#if postgresql mysql mssql derby
  artifact_id   BIGINT        NOT NULL,
  module_id     BIGINT        NOT NULL,
  artifact_name VARCHAR(1024) NOT NULL,
  artifact_type VARCHAR(64),
  sha1          VARCHAR(40),
  md5           VARCHAR(32),
--#endif
--#if oracle
  artifact_id   NUMBER(19, 0)  NOT NULL,
  module_id     NUMBER(19, 0)  NOT NULL,
  artifact_name VARCHAR2(1024) NOT NULL,
  artifact_type VARCHAR2(64),
  sha1          VARCHAR2(40),
  md5           VARCHAR2(32),
--#endif
  CONSTRAINT build_artifacts_pk PRIMARY KEY (artifact_id),
  CONSTRAINT build_artifacts_modules_fk FOREIGN KEY (module_id) REFERENCES build_modules (module_id)
);
CREATE INDEX build_artifacts_module_id_idx ON build_artifacts (module_id);
CREATE INDEX build_artifacts_sha1_idx ON build_artifacts (sha1);
CREATE INDEX build_artifacts_md5_idx ON build_artifacts (md5);

CREATE TABLE build_dependencies (
--#if postgresql mysql mssql derby
  dependency_id      BIGINT        NOT NULL,
  module_id          BIGINT        NOT NULL,
  dependency_name_id VARCHAR(1024) NOT NULL,
  dependency_scopes  VARCHAR(4000),
  dependency_type    VARCHAR(64),
  sha1               VARCHAR(40),
  md5                VARCHAR(32),
--#endif
--#if oracle
  dependency_id      NUMBER(19, 0)  NOT NULL,
  module_id          NUMBER(19, 0)  NOT NULL,
  dependency_name_id VARCHAR2(1024) NOT NULL,
  dependency_scopes  VARCHAR2(4000),
  dependency_type    VARCHAR2(64),
  sha1               VARCHAR2(40),
  md5                VARCHAR2(32),
--#endif
  CONSTRAINT build_dependencies_pk PRIMARY KEY (dependency_id),
  CONSTRAINT build_dependencies_modules_fk FOREIGN KEY (module_id) REFERENCES build_modules (module_id)
);
CREATE INDEX build_dependencies_module_idx ON build_dependencies (module_id);
CREATE INDEX build_dependencies_sha1_idx ON build_dependencies (sha1);
CREATE INDEX build_dependencies_md5_idx ON build_dependencies (md5);

--#include conversion/{db}/{db}_v220_create_build_release_bundles_table.sql

CREATE TABLE module_props (
--#if postgresql mysql mssql derby
  prop_id    BIGINT NOT NULL,
  module_id  BIGINT NOT NULL,
  prop_key   VARCHAR(255),
  prop_value VARCHAR(2048),
--#endif
--#if oracle
  prop_id    NUMBER(19, 0) NOT NULL,
  module_id  NUMBER(19, 0) NOT NULL,
  prop_key   VARCHAR2(255),
  prop_value VARCHAR2(2048),
--#endif
  CONSTRAINT module_props_pk PRIMARY KEY (prop_id),
  CONSTRAINT module_props_modules_fk FOREIGN KEY (module_id) REFERENCES build_modules (module_id)
);
CREATE INDEX module_props_module_id_idx ON module_props (module_id);
CREATE INDEX module_props_prop_key_idx ON module_props (prop_key);
--#if postgresql mssql derby oracle
CREATE INDEX module_props_prop_value_idx ON module_props (prop_value);
--#endif
--#if mysql
CREATE INDEX module_props_prop_value_idx ON module_props (prop_value(255));
--#endif

CREATE TABLE db_properties(
--#if postgresql mysql mssql derby
                              installation_date           BIGINT       NOT NULL,
--#endif
--#if oracle
                              installation_date           NUMBER       NOT NULL,
--#endif
                              artifactory_version         VARCHAR(128) NOT NULL,
                              artifactory_revision        INT,
--#if postgresql mysql mssql derby
                              artifactory_release         BIGINT,
--#endif
--#if oracle
                              artifactory_release         NUMBER,
--#endif
                              artifactory_product_version VARCHAR(128) NOT NULL,
                              CONSTRAINT db_properties_pk PRIMARY KEY (installation_date)
);

CREATE TABLE artifactory_servers (
  server_id                VARCHAR(128) NOT NULL,
--#if postgresql mysql mssql derby
  start_time               BIGINT      NOT NULL,
--#endif
--#if oracle
  start_time               NUMBER      NOT NULL,
--#endif
  context_url              VARCHAR(255),
  membership_port          INT,
  server_state             VARCHAR(12) NOT NULL,
  server_role              VARCHAR(255) NOT NULL,
--#if postgresql mysql mssql derby
  last_heartbeat           BIGINT      NOT NULL,
--#endif
--#if oracle
  last_heartbeat           NUMBER      NOT NULL,
--#endif
  artifactory_version      VARCHAR(128) NOT NULL,
  artifactory_revision     INT,
--#if postgresql mysql mssql derby
  artifactory_release      BIGINT,
--#endif
--#if oracle
  artifactory_release      NUMBER,
--#endif
  artifactory_running_mode VARCHAR(12) NOT NULL,
  license_hash             VARCHAR(41) NOT NULL,
  CONSTRAINT artifactory_servers_pk PRIMARY KEY (server_id)
);

--#if postgresql
CREATE UNLOGGED TABLE distributed_locks (
--#endif
--#if mysql mssql derby oracle
CREATE TABLE distributed_locks (
--#endif
  category       VARCHAR(128)   NOT NULL,
  lock_key       VARCHAR(255)      NOT NULL,
  owner          VARCHAR(64)   NOT NULL,
--#if postgresql mysql mssql derby
  owner_thread   BIGINT     NOT NULL,
--#endif
--#if oracle
  owner_thread   NUMBER(19, 0)  NOT NULL,
--#endif
  owner_thread_name     VARCHAR(64)   NOT NULL,
--#if postgresql mysql mssql derby
  acquire_time   BIGINT     NOT NULL,
--#endif
--#if oracle
  acquire_time   NUMBER(19, 0)  NOT NULL,
--#endif
  CONSTRAINT locks_pk PRIMARY KEY (category,lock_key)
);
--#if postgresql
CREATE INDEX distributed_locks_owner ON distributed_locks (owner);
CREATE INDEX lock_key_idx ON distributed_locks (lock_key varchar_pattern_ops);
--#endif

CREATE TABLE artifact_bundles (
--#if postgresql mysql mssql derby
  id                BIGINT        NOT NULL,
--#endif
--#if oracle
  id                NUMBER        NOT NULL,
--#endif
  name              VARCHAR(255)  NOT NULL,
  version           VARCHAR(255)   NOT NULL,
  status            VARCHAR(64)   NOT NULL,
--#if postgresql mysql mssql derby
  date_created      BIGINT        NOT NULL,
  date_distributed  BIGINT                ,
--#endif
--#if oracle
  date_created      NUMBER        NOT NULL,
  date_distributed  NUMBER                ,
--#endif
  signature         VARCHAR(1024) NOT NULL,
--#if postgresql mysql derby
  type              VARCHAR(32)   NOT NULL DEFAULT 'TARGET',
--#endif
--#if mssql oracle
  type              VARCHAR(32)   DEFAULT 'TARGET' NOT NULL,
--#endif
  storing_repo      VARCHAR(64),
--#if postgresql mysql mssql derby
  keep              SMALLINT,
--#endif
--#if oracle
  keep              NUMBER(5, 0),
--#endif
  source_service_id VARCHAR(255),
  CONSTRAINT bundle_pk PRIMARY KEY (id)
);
CREATE INDEX name_ver_sta_date_typ_repo_idx ON artifact_bundles(name,version,status,date_created,type,storing_repo);
CREATE UNIQUE INDEX name_version_idx ON artifact_bundles (name, version, type);

CREATE TABLE bundle_files (
--#if postgresql mysql mssql derby
  id                         BIGINT        NOT NULL,
  node_id                    BIGINT        NOT NULL,
  bundle_id                  BIGINT        NOT NULL,
--#endif
--#if oracle
  id                         NUMBER        NOT NULL,
  node_id                    NUMBER        NOT NULL,
  bundle_id                  NUMBER        NOT NULL,
--#endif
  repo_path                  VARCHAR(1090) NOT NULL,
  original_component_details VARCHAR(1000)         ,
  CONSTRAINT node_id_nodes_fk FOREIGN KEY (node_id) REFERENCES nodes (node_id),
  CONSTRAINT bundle_id_bundle_files_fk FOREIGN KEY (bundle_id) REFERENCES artifact_bundles (id),
  CONSTRAINT bundle_node_pk PRIMARY KEY (id)
);
CREATE INDEX bundle_id_bundle_files_idx ON bundle_files (bundle_id);
--#if postgresql
CREATE INDEX pattern_bundle_files_repo_path_idx ON bundle_files (repo_path varchar_pattern_ops);
--#endif
--#if mysql
CREATE INDEX repo_path_bundle_files_idx ON bundle_files (repo_path(255));
--#endif
--#if mssql derby oracle
CREATE INDEX repo_path_bundle_files_idx ON bundle_files (repo_path);
--#endif
CREATE INDEX bundle_files_node_id_idx ON bundle_files (node_id);

CREATE TABLE bundle_blobs (
--#if postgresql mysql mssql derby
  id        BIGINT NOT NULL,
--#endif
--#if postgresql
  data      BYTEA   NOT NULL,
--#endif
--#if mysql
  data      LONGBLOB   NOT NULL,
--#endif
--#if mssql
  data      VARBINARY(MAX)   NOT NULL,
--#endif
--#if oracle
  id        NUMBER NOT NULL,
--#endif
--#if derby oracle
  data      BLOB   NOT NULL,
--#endif
--#if postgresql mysql mssql derby
  bundle_id BIGINT NOT NULL,
--#endif
--#if oracle
  bundle_id NUMBER NOT NULL,
--#endif
  CONSTRAINT bundle_blobs_pk PRIMARY KEY (id),
  CONSTRAINT bundle_id_bundle_blobs_fk FOREIGN KEY (bundle_id) REFERENCES artifact_bundles (id)
);
CREATE UNIQUE INDEX bundle_id_idx on bundle_blobs (bundle_id);

CREATE TABLE trusted_keys (
--#if postgresql mysql mssql derby
  kid         VARCHAR(6)    NOT NULL,
  trusted_key VARCHAR(4000) NOT NULL,
  fingerprint VARCHAR(255)  NOT NULL,
  key_type    VARCHAR(255)  NOT NULL DEFAULT 'PGP',
  alias       VARCHAR(255)  NOT NULL,
  issued      BIGINT,
  issued_by   VARCHAR(255),
  expiry      BIGINT,
--#endif
--#if oracle
  kid         VARCHAR2(6)    NOT NULL,
  trusted_key VARCHAR2(4000) NOT NULL,
  fingerprint VARCHAR2(255)  NOT NULL,
  key_type    VARCHAR2(255)  DEFAULT 'PGP' NOT NULL,
  alias       VARCHAR2(255)  NOT NULL,
  issued      NUMBER,
  issued_by   VARCHAR2(255),
  expiry      NUMBER,
--#endif
  CONSTRAINT trusted_keys_pk PRIMARY KEY (kid)
);

CREATE UNIQUE INDEX trusted_keys_alias ON trusted_keys (alias);

--#if postgresql mssql derby oracle
--#include conversion/{db}/{db}_v18_ui_session.sql
--#endif
--#if mysql
CREATE TABLE UI_SESSION (
--#endif

--#if mssql derby oracle
CREATE INDEX UI_SESSION_IX1 ON UI_SESSION (LAST_ACCESS_TIME);
--#endif

--#if mssql derby oracle
--#include conversion/{db}/{db}_v20_ui_session_attributes.sql
--#endif

--#if mssql derby oracle
CREATE INDEX UI_SESSION_ATTRIBUTES_IX1 ON UI_SESSION_ATTRIBUTES (SESSION_ID);
--#endif

--#if mssql derby
CREATE TABLE UI_SESSION_V2
(
--#endif
--#if mssql
    PRIMARY_ID            VARCHAR(36),
--#endif
--#if mysql mssql
	SESSION_ID VARCHAR(36),
--#endif
--#if derby
    PRIMARY_ID            VARCHAR(36) NOT NULL,
    SESSION_ID            VARCHAR(36) NOT NULL,
--#endif
--#if mysql mssql derby
	CREATION_TIME BIGINT NOT NULL,
	LAST_ACCESS_TIME BIGINT NOT NULL,
	MAX_INACTIVE_INTERVAL INT NOT NULL,
--#endif
--#if mssql derby
    EXPIRY_TIME           BIGINT NOT NULL,
--#endif
--#if mysql mssql derby
	PRINCIPAL_NAME VARCHAR(100),
--#endif
--#if mysql
	CONSTRAINT UI_SESSION_PK PRIMARY KEY (SESSION_ID)
--#endif
--#if mssql derby
    CONSTRAINT UI_SESSION_V2_PK PRIMARY KEY (PRIMARY_ID)
--#endif
--#if mysql mssql derby
);
--#endif

--#if postgresql mysql
CREATE INDEX UI_SESSION_IX1 ON UI_SESSION (LAST_ACCESS_TIME);
--#endif
--#if mssql derby
CREATE INDEX UI_SESSION_V2_IX1 ON UI_SESSION_V2 (LAST_ACCESS_TIME);
--#endif

--#if postgresql
--#include conversion/{db}/{db}_v20_ui_session_attributes.sql
--#endif
--#if mysql
CREATE TABLE UI_SESSION_ATTRIBUTES (
	SESSION_ID VARCHAR(36),
--#endif
--#if mssql derby
CREATE TABLE UI_SESSION_V2_ATTRIBUTES
(
--#endif
--#if mssql
    SESSION_PRIMARY_ID VARCHAR(36),
--#endif
--#if derby
    SESSION_PRIMARY_ID VARCHAR(36) NOT NULL,
--#endif
--#if mysql mssql derby
	ATTRIBUTE_NAME VARCHAR(200),
--#endif
--#if mysql
	ATTRIBUTE_BYTES LONGBLOB,
	CONSTRAINT UI_SESSION_ATTRIBUTES_PK PRIMARY KEY (SESSION_ID, ATTRIBUTE_NAME),
	CONSTRAINT UI_SESSION_ATTRIBUTES_FK FOREIGN KEY (SESSION_ID) REFERENCES UI_SESSION(SESSION_ID) ON DELETE CASCADE
--#endif
--#if mssql
    ATTRIBUTE_BYTES    IMAGE,
--#endif
--#if derby
    ATTRIBUTE_BYTES    BLOB,
--#endif
--#if mssql derby
    CONSTRAINT UI_SESSION_V2_ATTRIBUTES_PK PRIMARY KEY (SESSION_PRIMARY_ID, ATTRIBUTE_NAME),
    CONSTRAINT UI_SESSION_V2_ATTRIBUTES_FK FOREIGN KEY (SESSION_PRIMARY_ID) REFERENCES UI_SESSION_V2 (PRIMARY_ID) ON DELETE CASCADE
--#endif
--#if mysql mssql derby
);
--#endif

--#if postgresql mysql
CREATE INDEX UI_SESSION_ATTRIBUTES_IX1 ON UI_SESSION_ATTRIBUTES (SESSION_ID);
--#endif

--#if postgresql mysql oracle
--#include conversion/{db}/{db}_v214_create_ui_session_v2_table.sql
--#endif
--#if mssql derby
CREATE INDEX UI_SESSION_V2_ATTRIBUTES_IX1 ON UI_SESSION_V2_ATTRIBUTES (SESSION_PRIMARY_ID);
--#endif

--#if postgresql mysql mssql oracle
CREATE TABLE node_events_errors
(
--#endif
--#if derby
CREATE TABLE node_events_errors (
--#endif
--#if postgresql mysql mssql derby
    error_id         BIGINT        NOT NULL,
    operation_key    VARCHAR(255),
    event_category   VARCHAR(255),
    first_error_time BIGINT        NOT NULL,
    last_error_time  BIGINT        NOT NULL,
    error_count      SMALLINT      NOT NULL,
    error_message    VARCHAR(4000) NOT NULL,
--#endif
--#if oracle
    error_id         NUMBER(19, 0)      NOT NULL,
    operation_key    VARCHAR2(255),
    event_category   VARCHAR2(255),
    first_error_time NUMBER(19, 0)      NOT NULL,
    last_error_time  NUMBER(19, 0)      NOT NULL,
    error_count      NUMBER(5, 0)       NOT NULL,
    error_message    VARCHAR2(4000)     NOT NULL,
--#endif
    -- set NOT NULL once remove event_time
--#if postgresql mysql mssql derby
    event_id         BIGINT,
--#endif
--#if oracle
    event_id         NUMBER(19, 0),
--#endif
    -- deprecated (remove once moving legacy replication and mds to persistent queue)
--#if postgresql mysql mssql derby
    event_time       BIGINT        NOT NULL,
    event_type       SMALLINT      NOT NULL,
    path             VARCHAR(1344) NOT NULL,
--#endif
--#if oracle
    event_time       NUMBER(19, 0)      NOT NULL,
    event_type       NUMBER(5, 0)       NOT NULL,
    path             VARCHAR2(1344)     NOT NULL,
--#endif
    CONSTRAINT node_events_errors_pk PRIMARY KEY (error_id),
    CONSTRAINT node_events_errors_event_id_fk FOREIGN KEY (event_id) REFERENCES node_events (event_id)
);
CREATE INDEX node_events_errors_idx ON node_events_errors (operation_key, event_category, event_id, event_time);

CREATE TABLE node_event_cursor (
--#if postgresql mysql mssql derby
  operator_id       VARCHAR(255) NOT NULL,
  event_marker      BIGINT       NOT NULL,
  type              VARCHAR(255) NOT NULL,
  status            VARCHAR(255),
  last_updated      BIGINT      ,
--#endif
--#if oracle
  operator_id       VARCHAR2(255)       NOT NULL,
  event_marker      NUMBER(19, 0)       NOT NULL,
  type              VARCHAR2(255)       NOT NULL,
  status            VARCHAR2(255)   DEFAULT NULL,
  last_updated      NUMBER(19, 0)   DEFAULT NULL,
--#endif
  CONSTRAINT operator_id_pk PRIMARY KEY (operator_id)
);

CREATE TABLE node_event_priorities (
--#if postgresql mysql mssql derby
   priority_id      BIGINT        NOT NULL,
   path             VARCHAR(1344) NOT NULL,
   type             VARCHAR(1024) NOT NULL,
   operator_id      VARCHAR(255)  NOT NULL,
   priority         SMALLINT      NOT NULL,
   timestamp        BIGINT        NOT NULL,
   retry_count      SMALLINT      NOT NULL,
--#endif
--#if oracle
  priority_id      NUMBER(19, 0)        NOT NULL,
  path             VARCHAR2(1344)       NOT NULL,
  type             VARCHAR2(1024)       NOT NULL,
  operator_id      VARCHAR2(255)        NOT NULL,
  priority         NUMBER(19, 0)        NOT NULL,
  timestamp        NUMBER(19, 0)        NOT NULL,
  retry_count      NUMBER(1, 0)         NOT NULL,
--#endif
   CONSTRAINT priority_id_pk PRIMARY KEY (priority_id)
);

--#if postgresql mysql mssql oracle
--#include conversion/{db}/{db}_v34_migration_status_table.sql
--#endif
--#if derby
CREATE TABLE migration_status (
  identifier          VARCHAR(255)         NOT NULL,
  started             BIGINT               NOT NULL,
  finished            BIGINT               NOT NULL,
  migration_info_blob BLOB,
  CONSTRAINT identifier_pk PRIMARY KEY (identifier)
);
--#endif

CREATE TABLE schema_change_log (
  version           VARCHAR(32) PRIMARY KEY,
  description       VARCHAR(1024) NOT NULL,
--#if postgresql mysql mssql derby
  start_time        BIGINT NOT NULL,
  update_time       BIGINT NOT NULL,
--#endif
--#if oracle
  start_time      NUMBER(19) NOT NULL,
  update_time     NUMBER(19) NOT NULL,
--#endif
  status            VARCHAR(32) NOT NULL,
  exec_type         VARCHAR(32) NOT NULL,
  product_version   VARCHAR(256),
  initial_version   VARCHAR(256),
  server_id         VARCHAR(256) NOT NULL,
  error_message     VARCHAR(1024)
);

--#if postgresql mysql mssql oracle
--#include conversion/{db}/{db}_v103_binaries_tasks.sql
CREATE INDEX binaries_tasks_count_idx ON binaries_tasks (count);
--#endif
--#if derby
CREATE TABLE binaries_tasks
(
    id              BIGINT      NOT NULL,
    sha1            VARCHAR(40) NOT NULL,
    time            BIGINT      NOT NULL,
    local_repo_key  VARCHAR(64) NOT NULL,
    remote_url_hash INT,
    start_time      BIGINT,
    count           INT    NOT NULL,
    server_id       VARCHAR(128),
    CONSTRAINT binaries_tasks_pk PRIMARY KEY (id)
);
--#endif
CREATE INDEX binaries_tasks_time_idx ON binaries_tasks (time);
CREATE INDEX binaries_tasks_start_time_idx ON binaries_tasks (start_time);
CREATE INDEX binaries_tasks_server_id_idx ON binaries_tasks (server_id);
--#if derby
CREATE INDEX binaries_tasks_count_idx ON binaries_tasks (count);
--#endif
CREATE INDEX binaries_tasks_repo_key_idx ON binaries_tasks (local_repo_key);

--#include conversion/{db}/{db}_v131_heavy_query_cache.sql
CREATE INDEX hqc_key_idx ON heavy_query_cache (cache_key);
CREATE INDEX hqc_expiry_time_idx ON heavy_query_cache (expiry_time);


CREATE TABLE repository_config
(
--#if postgresql mysql mssql derby
    repository_key VARCHAR(64) NOT NULL,
    type           VARCHAR(32) NOT NULL,
    repo_type_v2   VARCHAR(32),
    package_type   VARCHAR(32) NOT NULL,
    revision       BIGINT      NOT NULL,
    created        BIGINT      NOT NULL,
    modified       BIGINT      NOT NULL,
--#endif
--#if postgresql
    config_blob    BYTEA,
--#endif
--#if mysql
    config_blob    LONGBLOB,
--#endif
--#if mssql
    config_blob    VARBINARY(MAX),
--#endif
--#if oracle
    repository_key VARCHAR2(64) NOT NULL,
    type           VARCHAR2(32) NOT NULL,
    repo_type_v2   VARCHAR2(32),
    package_type   VARCHAR2(32) NOT NULL,
    revision       NUMBER(19, 0) NOT NULL,
    created        NUMBER(19, 0) NOT NULL,
    modified       NUMBER(19, 0) NOT NULL,
--#endif
--#if derby oracle
    config_blob    BLOB,
--#endif
    CONSTRAINT repo_key_pk PRIMARY KEY (repository_key)
);

--#include conversion/{db}/{db}_v150_mirrors_metadata_table.sql

CREATE TABLE quartz_task_history
(
--#if postgresql
    run_id             BIGSERIAL,
--#endif
--#if mysql
    run_id       BIGINT       NOT NULL AUTO_INCREMENT,
--#endif
--#if mssql
    run_id             BIGINT IDENTITY (1,1),
--#endif
--#if derby
    run_id             BIGINT GENERATED ALWAYS AS IDENTITY (START WITH 1, INCREMENT BY 1),
--#endif
--#if oracle
    run_id             NUMBER(19, 0) GENERATED ALWAYS AS IDENTITY,
--#endif
    external_id        VARCHAR(255),
    task_type          VARCHAR(255) NOT NULL,
--#if postgresql mysql mssql derby
    started_date       BIGINT,
    finished_date      BIGINT,
    last_modified_date BIGINT       NOT NULL,
--#endif
--#if oracle
    started_date       NUMBER(19, 0),
    finished_date      NUMBER(19, 0),
    last_modified_date NUMBER(19, 0) NOT NULL,
--#endif
    status             VARCHAR(64)  NOT NULL,
    status_message     VARCHAR(1024),
--#if postgresql mysql mssql derby
    deleted            SMALLINT DEFAULT 0,
--#endif
--#if oracle
    deleted            NUMBER(1, 0)  DEFAULT 0,
--#endif
    task_id            VARCHAR(255) NOT NULL,
    server_id          VARCHAR(64)  NOT NULL,
--#if postgresql mysql mssql derby
    manual_trigger     SMALLINT DEFAULT 0,
--#endif
--#if oracle
    manual_trigger     NUMBER(1, 0)  DEFAULT 0,
--#endif
    username           VARCHAR(64)  NOT NULL,
    CONSTRAINT quartz_task_history_pk PRIMARY KEY (run_id)
);
CREATE INDEX external_id_idx ON quartz_task_history (external_id);

--#if postgresql mysql
CREATE TABLE file_list_tasks
(
    repo            VARCHAR(255)    NOT NULL,
    path            VARCHAR(255)    NOT NULL,
    heartbeat       BIGINT,
    CONSTRAINT file_list_tasks_pk PRIMARY KEY (repo)
);
--#endif
--#if mssql derby oracle
--#include conversion/{db}/{db}_v188_file_list_tasks_table.sql
--#endif

CREATE TABLE cleanup_run_summary
(
    policy_key                    VARCHAR(255)       NOT NULL,
--#if postgresql mysql mssql derby
    policy_run_id                 BIGINT             NOT NULL,
    dry_run                       SMALLINT DEFAULT 0 NOT NULL,
    started_date                  BIGINT             NOT NULL,
    finished_date                 BIGINT             NOT NULL,
--#endif
--#if oracle
    policy_run_id                 NUMBER(19, 0) NOT NULL,
    dry_run                       NUMBER(1, 0) DEFAULT 0 NOT NULL,
    started_date                  NUMBER(19, 0) NOT NULL,
    finished_date                 NUMBER(19, 0) NOT NULL,
--#endif
    status                        VARCHAR(64)        NOT NULL,
    type                          VARCHAR(64)        NOT NULL,
--#if postgresql mysql mssql derby
    temp_nodes_cleaned            SMALLINT DEFAULT 0 NOT NULL,
    deleted_packages_count        BIGINT             NOT NULL,
    failed_packages_count         BIGINT             NOT NULL,
    deleted_artifacts_count       BIGINT             NOT NULL,
    failed_artifacts_count        BIGINT             NOT NULL,
    original_binary_size          BIGINT             NOT NULL,
    estimated_deleted_binary_size BIGINT             NOT NULL,
--#endif
--#if oracle
    temp_nodes_cleaned            NUMBER(1, 0) DEFAULT 0 NOT NULL,
    deleted_packages_count        NUMBER(19, 0) NOT NULL,
    failed_packages_count         NUMBER(19, 0) NOT NULL,
    deleted_artifacts_count       NUMBER(19, 0) NOT NULL,
    failed_artifacts_count        NUMBER(19, 0) NOT NULL,
    original_binary_size          NUMBER(19, 0) NOT NULL,
    estimated_deleted_binary_size NUMBER(19, 0) NOT NULL,
--#endif
    triggered_by                  VARCHAR(64)        NOT NULL,
--#if postgresql mysql mssql derby
    total_binary_size             BIGINT DEFAULT 0   NOT NULL,
--#endif
--#if postgresql
    run_config                    BYTEA,
--#endif
--#if mysql
    run_config                    LONGBLOB,
--#endif
--#if mssql
    run_config                    VARBINARY(MAX),
--#endif
--#if oracle
    total_binary_size NUMBER(19, 0) DEFAULT 0 NOT NULL,
--#endif
--#if derby oracle
    run_config                    BLOB,
--#endif
    CONSTRAINT cleanup_run_summary_pk PRIMARY KEY (policy_key, policy_run_id)
);
CREATE INDEX cleanup_run_summary_prun_policy_run_id_idx ON cleanup_run_summary (policy_run_id);
CREATE INDEX cleanup_run_summary_estimated_deleted_binary_size_idx ON cleanup_run_summary (estimated_deleted_binary_size);
CREATE INDEX cleanup_run_summary_status_idx ON cleanup_run_summary (status);
CREATE INDEX cleanup_run_summary_type_idx ON cleanup_run_summary (type);

CREATE TABLE retention_run_summary
(
--#if postgresql
    id                             BIGSERIAL,
--#endif
--#if mysql
    id                             BIGINT             NOT NULL AUTO_INCREMENT,
--#endif
--#if mssql
    id                             BIGINT IDENTITY (1,1),
--#endif
--#if derby
    id                             BIGINT GENERATED ALWAYS AS IDENTITY (START WITH 1, INCREMENT BY 1),
--#endif
--#if oracle
    id                             NUMBER(19, 0) GENERATED ALWAYS AS IDENTITY,
--#endif
    policy_key                     VARCHAR(255)       NOT NULL,
--#if postgresql mysql mssql derby
    run_id                         BIGINT             NOT NULL,
    dry_run                        SMALLINT DEFAULT 0 NOT NULL,
    started_date                   BIGINT             NOT NULL,
    finished_date                  BIGINT             NOT NULL,
--#endif
--#if oracle
    run_id                         NUMBER(19, 0) NOT NULL,
    dry_run                        NUMBER(1, 0) DEFAULT 0 NOT NULL,
    started_date                   NUMBER(19, 0) NOT NULL,
    finished_date                  NUMBER(19, 0) NOT NULL,
--#endif
    retention_type                 VARCHAR(64)        NOT NULL,
    status                         VARCHAR(64)        NOT NULL,
    item_type                      VARCHAR(64)        NOT NULL,
--#if postgresql mysql mssql derby
    temp_nodes_cleaned             SMALLINT DEFAULT 0 NOT NULL,
    processed_items_count          BIGINT   DEFAULT 0 NOT NULL,
    failed_items_count             BIGINT   DEFAULT 0 NOT NULL,
    total_items_count              BIGINT   DEFAULT 0 NOT NULL,
    processed_physical_binary_size BIGINT   DEFAULT 0 NOT NULL,
    processed_virtual_binary_size  BIGINT   DEFAULT 0 NOT NULL,
    total_binary_size              BIGINT   DEFAULT 0 NOT NULL,
--#endif
--#if oracle
    temp_nodes_cleaned             NUMBER(1, 0) DEFAULT 0 NOT NULL,
    processed_items_count          NUMBER(19, 0) NOT NULL,
    failed_items_count             NUMBER(19, 0) NOT NULL,
    total_items_count              NUMBER(19, 0) DEFAULT 0 NOT NULL,
    processed_physical_binary_size NUMBER(19, 0) NOT NULL,
    processed_virtual_binary_size  NUMBER(19, 0) NOT NULL,
    total_binary_size              NUMBER(19, 0) DEFAULT 0 NOT NULL,
--#endif
    triggered_by                   VARCHAR(64)        NOT NULL,
--#if postgresql
    run_config                     BYTEA,
--#endif
--#if mysql
    run_config                     LONGBLOB,
--#endif
--#if mssql
    run_config                     VARBINARY( MAX),
--#endif
--#if derby oracle
    run_config                     BLOB,
--#endif
    CONSTRAINT retention_run_summary_pk PRIMARY KEY (id)
);
CREATE INDEX retention_run_summary_rkey_run_id_idx ON retention_run_summary (policy_key, run_id);
CREATE INDEX retention_run_summary_processed_virtual_binary_size_idx ON retention_run_summary (processed_virtual_binary_size);
CREATE INDEX retention_run_summary_status_idx ON retention_run_summary (status);
CREATE INDEX retention_run_summary_retention_type_idx ON retention_run_summary (retention_type);


CREATE TABLE nodes_cleaned
(
--#if postgresql
    id              BIGSERIAL,
--#endif
--#if mysql
    id              BIGINT             NOT NULL AUTO_INCREMENT,
--#endif
--#if mssql
    id              BIGINT IDENTITY (1,1),
--#endif
--#if derby
    id              BIGINT GENERATED ALWAYS AS IDENTITY (START WITH 1, INCREMENT BY 1),
--#endif
--#if oracle
    id                          NUMBER(19, 0) GENERATED ALWAYS AS IDENTITY,
--#endif
    policy_key      VARCHAR(255)       NOT NULL,
--#if postgresql mysql mssql derby
    policy_run_id   BIGINT             NOT NULL,
--#endif
--#if oracle
    policy_run_id               NUMBER(19, 0)           NOT NULL,
--#endif
    repo            VARCHAR(64)        NOT NULL,
    node_path       VARCHAR(1024)      NOT NULL,
    node_name       VARCHAR(255)       NOT NULL,
--#if postgresql mysql mssql derby
    bin_length      BIGINT             NOT NULL,
    sha1            VARCHAR(40)           NOT NULL,
    status          SMALLINT           NOT NULL,
    lead_artifact   SMALLINT DEFAULT 0 NOT NULL,
--#endif
--#if oracle
    bin_length                  NUMBER(19, 0)           NOT NULL,
    sha1                        VARCHAR2(40)                NOT NULL,
    status                      NUMBER(5, 0)           NOT NULL,
    lead_artifact               NUMBER(1, 0)  DEFAULT 0 NOT NULL,
--#endif
    package_name    VARCHAR(255),
    package_version VARCHAR(255),
    message         VARCHAR(1024),
--#if postgresql
    metadata        BYTEA,
--#endif
--#if mysql
    metadata        LONGBLOB,
--#endif
--#if mssql
    metadata        VARBINARY(MAX),
--#endif
--#if derby oracle
    metadata        BLOB,
--#endif
    CONSTRAINT nodes_cleaned_pk PRIMARY KEY (id)
);
CREATE INDEX nodes_cleaned_pkey_prun_status_sha1_idx ON nodes_cleaned (policy_key, policy_run_id, status, sha1);
CREATE INDEX nodes_cleaned_policy_key_policy_run_id_idx ON nodes_cleaned (policy_key, policy_run_id);

--#include conversion/{db}/{db}_v194_storage_multipart_uploads_table.sql

--#include conversion/{db}/{db}_v198_create_policies_table.sql

--#if postgresql mysql derby oracle
--#include conversion/{db}/{db}_v201_create_config_history_table.sql
--#endif
--#if mssql
CREATE TABLE config_history
(
    id BIGINT IDENTITY(1,1),
    config_data VARBINARY(MAX) NOT NULL,
    repo_config_data VARBINARY(MAX) NOT NULL,
    log_config_data VARBINARY(MAX) NOT NULL,
    CONSTRAINT config_history_pk PRIMARY KEY(id)
    );
--#endif

CREATE TABLE version_history
(
--#if postgresql
    id                  BIGSERIAL,
--#endif
--#if mysql
    id                  BIGINT       NOT NULL AUTO_INCREMENT,
--#endif
--#if mssql
    id                  BIGINT       IDENTITY(1,1),
--#endif
--#if derby
    id                  BIGINT GENERATED ALWAYS AS IDENTITY(START WITH 1, INCREMENT BY 1),
--#endif
--#if oracle
    id                  NUMBER(19, 0)   GENERATED ALWAYS AS IDENTITY,
--#endif
    version             VARCHAR(255) NOT NULL,
--#if postgresql mysql mssql derby
    config_version_id   BIGINT       NOT NULL,
    backward_compatible SMALLINT     DEFAULT 0,
    active              SMALLINT     DEFAULT 1,
    created             BIGINT       NOT NULL,
--#endif
--#if oracle
    config_version_id   NUMBER(19, 0)   NOT NULL,
    backward_compatible NUMBER (1,0)    DEFAULT 0,
    active              NUMBER (1,0)    DEFAULT 1,
    created             NUMBER(19, 0)   NOT NULL,
--#endif
    CONSTRAINT version_history_pk PRIMARY KEY (id),
    CONSTRAINT version_history_config_fk FOREIGN KEY (config_version_id)
    REFERENCES config_history (id)
);

INSERT INTO schema_change_log (version, description, start_time, update_time, status, exec_type, product_version, server_id)
values ('v204', 'v204_metadata_service_rollback_blocker', 0, 0, 'COMPLETED',
        'SEQ_SYNC', '7.90', 'dummy_server');

INSERT INTO schema_change_log (version, description, start_time, update_time, status, exec_type, product_version, server_id)
values ('v217', 'v217_metadata_service_rollback_blocker', 0, 0, 'COMPLETED',
        'SEQ_SYNC', '7.102', 'dummy_server');

INSERT INTO schema_change_log (version, description, start_time, update_time, status, exec_type, product_version, server_id)
values ('v224', 'v224_metadata_service_rollback_blocker', 0, 0, 'COMPLETED',
        'SEQ_SYNC', '7.108', 'dummy_server');

--#include conversion/{db}/{db}_v232_create_repository_stats_table.sql


--#include conversion/{db}/{db}_v233_create_traffic_summary_table.sql


--#include conversion/{db}/{db}_v237_create_distributed_blocking_locks_table.sql

--#include conversion/{db}/{db}_v240_create_project_storage_cache_table.sql

--#include conversion/{db}/{db}_v250_create_remote_repo_stats_hourly_table.sql

--#include conversion/{db}/{db}_v251_create_remote_repo_stats_daily_table.sql

--#include conversion/{db}/{db}_v252_create_remote_repo_stats_status_table.sql

--#if postgresql
CREATE OR REPLACE VIEW nodes_view
            (node_id, repo, node_path, node_name, created, modified, node_type, depth, bin_length,
             sha1_actual, md5_actual, sha256, node_ts_vector, full_path)
AS
SELECT nodes.node_id,
       nodes.repo,
       nodes.node_path,
       nodes.node_name,
       nodes.created,
       nodes.modified,
       nodes.node_type,
       nodes.depth,
       nodes.bin_length,
       nodes.sha1_actual,
       nodes.md5_actual,
       nodes.sha256,
       to_tsvector('simple', translate(repo || ' ' || node_path || ' ' || node_name, '/-_', '   ')) AS search_vector,
       CASE 
           WHEN nodes.node_path = '.' THEN nodes.repo || '/' || nodes.node_name
           ELSE nodes.repo || '/' || nodes.node_path || '/' || nodes.node_name
       END AS full_path
FROM nodes
WHERE nodes.repo::text <> 'auto-trashcan'::text;
--#endif

--#if postgresql
--#include conversion/{db}/{db}_v243_create_repos_view.sql
--#endif

--#include conversion/{db}/{db}_v253_create_repo_traffic_hourly_table.sql

--#include conversion/{db}/{db}_v254_create_repo_traffic_daily_table.sql

--#include conversion/{db}/{db}_v269_create_virtual_repo_deferred_dangling_ref_cleanup_table.sql

--#include conversion/{db}/{db}_v272_create_transparent_repo_config_table.sql

--#include conversion/{db}/{db}_v255_create_repo_migrations_table.sql

--#include conversion/{db}/{db}_v256_create_repo_migrations_history_table.sql

--#if postgresql mysql
CREATE TABLE error_catalog_templates
(
--#endif
--#if postgresql
    id                  BIGSERIAL    NOT NULL,
--#endif
--#if mysql
    id                  BIGINT       AUTO_INCREMENT NOT NULL,
--#endif
--#if postgresql mysql
    signature_hash      VARCHAR(64)     NOT NULL,
    severity            VARCHAR(8)   NOT NULL,
    logger_class        VARCHAR(512) NOT NULL,
    exception_class     VARCHAR(512),
--#endif
--#if postgresql
    template_message    TEXT         NOT NULL,
    message_tsv         TSVECTOR     GENERATED ALWAYS AS (to_tsvector('english', coalesce(template_message, ''))) STORED,
--#endif
--#if mysql
    template_message    LONGTEXT     NOT NULL,
--#endif
--#if postgresql mysql
    first_occurrence_at BIGINT       NOT NULL,
    last_occurrence_at  BIGINT       NOT NULL,
    occurrence_count    BIGINT       DEFAULT 1 NOT NULL,
    created_at          BIGINT       NOT NULL,
    updated_at          BIGINT       NOT NULL,
    CONSTRAINT error_catalog_templates_pk PRIMARY KEY (id),
    CONSTRAINT error_catalog_templates_uk UNIQUE (signature_hash)
);
--#endif

--#if postgresql
CREATE INDEX error_catalog_templates_last_occ_idx ON error_catalog_templates (last_occurrence_at DESC);
CREATE INDEX error_catalog_templates_sev_last_idx ON error_catalog_templates (severity, last_occurrence_at DESC);
CREATE INDEX error_catalog_templates_logger_last_idx ON error_catalog_templates (logger_class, last_occurrence_at DESC);
CREATE INDEX error_catalog_templates_msg_fts_idx ON error_catalog_templates USING GIN (message_tsv);
--#endif
--#if mysql
CREATE INDEX error_catalog_templates_last_occ_idx ON error_catalog_templates (last_occurrence_at);
CREATE INDEX error_catalog_templates_sev_last_idx ON error_catalog_templates (severity, last_occurrence_at);
CREATE INDEX error_catalog_templates_logger_last_idx ON error_catalog_templates (logger_class, last_occurrence_at);
CREATE FULLTEXT INDEX error_catalog_templates_msg_ft_idx ON error_catalog_templates (template_message);
--#endif

--#if postgresql mysql
CREATE TABLE error_catalog
(
--#endif
--#if postgresql
    id          BIGSERIAL NOT NULL,
--#endif
--#if mysql
    id          BIGINT   AUTO_INCREMENT NOT NULL,
--#endif
--#if postgresql mysql
    template_id BIGINT    NOT NULL,
    occurred_at BIGINT    NOT NULL,
--#endif
--#if postgresql
    raw_message TEXT      NOT NULL,
    CONSTRAINT error_catalog_pk PRIMARY KEY (id)
--#endif
--#if mysql
    raw_message LONGTEXT NOT NULL,
    CONSTRAINT error_catalog_pk PRIMARY KEY (id, occurred_at)
) PARTITION BY RANGE (occurred_at) (
    PARTITION p_max VALUES LESS THAN MAXVALUE
--#endif
--#if postgresql mysql
);
--#endif

--#if postgresql
CREATE INDEX error_catalog_template_idx ON error_catalog (template_id, occurred_at DESC);
CREATE INDEX error_catalog_occurred_brin_idx ON error_catalog USING BRIN (occurred_at) WITH (autosummarize = on);
--#endif
--#if mysql
CREATE INDEX error_catalog_template_idx ON error_catalog (template_id, occurred_at);
CREATE INDEX error_catalog_occurred_idx ON error_catalog (occurred_at);
--#endif
--#if mssql derby oracle
--#include conversion/{db}/{db}_v274_create_error_catalog_tables.sql
--#endif
--#include conversion/{db}/{db}_v276_create_request_logs_table.sql
--#if postgresql
CREATE INDEX request_logs_search_vector_idx ON request_logs USING GIN (search_vector);
--#endif
--#if mssql
CREATE INDEX req_logs_duration_time_idx ON request_logs (duration_ms DESC, request_time DESC);
--#endif
--#if derby oracle
CREATE INDEX req_logs_duration_time_idx ON request_logs (duration_ms, request_time);
--#endif

--#include conversion/{db}/{db}_v279_create_outbound_request_logs_table.sql
--#if postgresql
CREATE INDEX outbound_rl_search_vector_idx ON outbound_request_logs USING GIN (search_vector);
--#endif

--#include conversion/{db}/{db}_v285_create_system_states_table.sql

