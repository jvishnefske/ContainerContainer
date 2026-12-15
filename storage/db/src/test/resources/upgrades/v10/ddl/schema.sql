--#if postgresql mysql mssql oracle
create table archive_names
--#endif
--#if derby
create table ARCHIVE_NAMES
--#endif
(
--#if postgresql mysql mssql
    name_id    bigint       not null
--#endif
--#if derby
    NAME_ID BIGINT not null
        constraint ARCHIVE_NAMES_PK
--#endif
--#if oracle
    name_id    number(19)    not null
--#endif
        primary key,
--#if postgresql mysql mssql
    entry_name varchar(255) null,
--#endif
--#if oracle
    entry_name varchar2(255) null,
--#endif
--#if postgresql mysql mssql oracle
    constraint archive_names_name_idx
        unique (entry_name)
--#endif
--#if derby
    ENTRY_NAME VARCHAR(255)
        constraint ARCHIVE_NAMES_NAME_IDX
            unique
--#endif
);

--#if postgresql mysql mssql oracle
create table archive_paths
--#endif
--#if derby
create table ARCHIVE_PATHS
--#endif
(
--#if postgresql mysql mssql
    path_id    bigint        not null
--#endif
--#if derby
    PATH_ID BIGINT not null
        constraint ARCHIVE_PATHS_PK
--#endif
--#if oracle
    path_id    number(19)     not null
--#endif
        primary key,
--#if postgresql mysql mssql
    entry_path varchar(1024) null
--#endif
--#if derby
    ENTRY_PATH VARCHAR(1024)
        constraint ARCHIVE_PATHS_PATH_IDX
            unique
--#endif
--#if oracle
    entry_path varchar2(1024) null
--#endif
);

--#if postgresql mysql mssql oracle
create index archive_paths_path_idx
--#endif
--#if postgresql mssql oracle
    on archive_paths (entry_path);
--#endif
--#if mysql
    on archive_paths (entry_path(255));
--#endif

--#if postgresql mysql mssql oracle
create table artifact_bundles
--#endif
--#if derby
create table ARTIFACTORY_SERVERS
--#endif
(
--#if postgresql mysql mssql
    id           bigint        not null
--#endif
--#if derby
    SERVER_ID VARCHAR(41) not null
        constraint ARTIFACTORY_SERVERS_PK
--#endif
--#if oracle
    id           number(19)     not null
--#endif
        primary key,
--#if postgresql mysql mssql
    name         varchar(255)  not null,
    version      varchar(30)   not null,
    status       varchar(64)   not null,
    date_created bigint        not null,
--#endif
--#if postgresql mssql
    signature    varchar(1024) not null
--#endif
--#if mysql
    signature    varchar(1024) not null,
    constraint name_version_idx
        unique (name, version)
--#endif
--#if derby
    START_TIME BIGINT not null,
    CONTEXT_URL VARCHAR(255),
    MEMBERSHIP_PORT INTEGER,
    SERVER_STATE VARCHAR(12) not null,
    SERVER_ROLE VARCHAR(12) not null,
    LAST_HEARTBEAT BIGINT not null,
    ARTIFACTORY_VERSION VARCHAR(30) not null,
    ARTIFACTORY_REVISION INTEGER,
    ARTIFACTORY_RELEASE BIGINT,
    ARTIFACTORY_RUNNING_MODE VARCHAR(12) not null,
    LICENSE_HASH VARCHAR(41) not null
--#endif
--#if oracle
    name         varchar2(255)  not null,
    version      varchar2(30)   not null,
    status       varchar2(64)   not null,
    date_created number(19)     not null,
    signature    varchar2(1024) not null
--#endif
);

--#if postgresql mssql oracle
create unique index name_version_idx
    on artifact_bundles (name, version);
--#endif
--#if postgresql mysql mssql oracle
create index name_version_status_idx
    on artifact_bundles (name, version, status);
--#endif

--#if postgresql mysql mssql oracle
create table artifactory_servers
--#endif
--#if derby
create table ARTIFACT_BUNDLES
--#endif
(
--#if postgresql mysql
    server_id                varchar(41)  not null
--#endif
--#if derby
    ID BIGINT not null
        constraint BUNDLE_PK
--#endif
--#if oracle
    server_id                varchar2(41)  not null
--#endif
--#if postgresql mysql derby oracle
        primary key,
--#endif
--#if mssql
    server_id                varchar(41)  not null,
--#endif
--#if postgresql mysql mssql
    start_time               bigint       not null,
    context_url              varchar(255) null,
    membership_port          int          null,
    server_state             varchar(12)  not null,
    server_role              varchar(12)  not null,
    last_heartbeat           bigint       not null,
    artifactory_version      varchar(30)  not null,
    artifactory_revision     int          null,
    artifactory_release      bigint       null,
    artifactory_running_mode varchar(12)  not null,
--#endif
--#if postgresql mysql
    license_hash             varchar(41)  not null
--#endif
--#if mssql
    license_hash             varchar(41)  not null,
    constraint artifactory_servers_pk primary key (server_id)
--#endif
--#if derby
    NAME VARCHAR(255) not null,
    VERSION VARCHAR(30) not null,
    STATUS VARCHAR(64) not null,
    DATE_CREATED BIGINT not null,
    SIGNATURE VARCHAR(1024) not null
--#endif
--#if oracle
    start_time               number(19)    not null,
    context_url              varchar2(255) null,
    membership_port          number(10)    null,
    server_state             varchar2(12)  not null,
    server_role              varchar2(12)  not null,
    last_heartbeat           number(19)    not null,
    artifactory_version      varchar2(30)  not null,
    artifactory_revision     number(10)    null,
    artifactory_release      number(19)    null,
    artifactory_running_mode varchar2(12)  not null,
    license_hash             varchar2(41)  not null
--#endif
);

--#if postgresql mysql mssql oracle
create table binaries
--#endif
--#if derby
create index NAME_VERSION_IDX
	on ARTIFACT_BUNDLES (NAME, VERSION);
--#endif

--#if derby
create index NAME_VERSION_STATUS_IDX
	on ARTIFACT_BUNDLES (NAME, VERSION, STATUS);
--#endif

--#if derby
create table BINARIES
--#endif
(
--#if postgresql mysql mssql
    sha1       varchar(40) not null
--#endif
--#if derby
    SHA1 VARCHAR(40) not null
        constraint BINARIES_PK
--#endif
--#if oracle
    sha1       varchar2(40)   not null
--#endif
        primary key,
--#if postgresql mysql mssql
    md5        varchar(32) not null,
    bin_length bigint   not null,
    sha256     varchar(64) not null,
--#endif
--#if oracle
    md5        varchar2(32)   not null,
    bin_length number(19) not null,
    sha256     varchar2(64)   not null,
--#endif
--#if postgresql mysql mssql oracle
    constraint binaries_md5_idx
        unique (md5)
--#endif
--#if derby
    MD5 VARCHAR(32) not null
        constraint BINARIES_MD5_IDX
            unique,
    BIN_LENGTH BIGINT not null,
    SHA256 VARCHAR(64) not null
--#endif
);

--#if postgresql mysql mssql oracle
create index binaries_sha256_idx
    on binaries (sha256);
--#endif
--#if derby
create index BINARIES_SHA256_IDX
	on BINARIES (SHA256);
--#endif

--#if postgresql mysql mssql oracle
create table binary_blobs
--#endif
--#if derby
create table BINARY_BLOBS
--#endif
(
--#if postgresql mysql mssql
    sha1 varchar(40) not null
--#endif
--#if derby
    SHA1 VARCHAR(40) not null
        constraint BINARY_BLOBS_PK
--#endif
--#if oracle
    sha1 varchar2(40) not null
--#endif
        primary key,
--#if postgresql
    data bytea    null
--#endif
--#if mysql
    data longblob null
--#endif
--#if mssql
    data varbinary(max) null
--#endif
--#if derby
    DATA BLOB
--#endif
--#if oracle
    data blob     null
--#endif
);

--#if postgresql mysql mssql oracle
create table build_jsons
--#endif
--#if derby
create table BUILDS
--#endif
(
--#if postgresql mysql mssql
    build_id        bigint not null
--#endif
--#if derby
    BUILD_ID BIGINT not null
        constraint BUILDS_PK
--#endif
--#if oracle
    build_id        number(19) not null
--#endif
        primary key,
--#if postgresql
    build_info_json bytea  null
--#endif
--#if mysql
    build_info_json longblob null
--#endif
--#if mssql
    build_info_json varbinary(max) null
--#endif
--#if derby
    BUILD_NAME VARCHAR(255) not null,
    BUILD_NUMBER VARCHAR(255) not null,
    BUILD_DATE BIGINT not null,
    CI_URL VARCHAR(1024),
    CREATED BIGINT not null,
    CREATED_BY VARCHAR(64),
    MODIFIED BIGINT,
    MODIFIED_BY VARCHAR(64)
--#endif
--#if oracle
    build_info_json blob       null
--#endif
);

--#if postgresql mysql mssql oracle
create table builds
--#endif
--#if derby
create unique index BUILDS_NAME_NUMBER_DATE_IDX
	on BUILDS (BUILD_NAME, BUILD_NUMBER, BUILD_DATE);
--#endif

--#if derby
create table BUILD_MODULES
--#endif
(
--#if postgresql mysql mssql
    build_id     bigint        not null
--#endif
--#if derby
    MODULE_ID BIGINT not null
        constraint BUILD_MODULES_PK
--#endif
--#if oracle
    build_id     number(19)     not null
--#endif
        primary key,
--#if postgresql mysql mssql
    build_name   varchar(255)  not null,
    build_number varchar(255)  not null,
    build_date   bigint        not null,
    ci_url       varchar(1024) null,
    created      bigint        not null,
    created_by   varchar(64)   null,
    modified     bigint        null,
--#endif
--#if postgresql mssql
    modified_by  varchar(64)   null
--#endif
--#if mysql
    modified_by  varchar(64)   null,
    constraint builds_name_number_date_idx
        unique (build_name, build_number, build_date)
--#endif
--#if derby
    BUILD_ID BIGINT not null
        constraint BUILD_MODULES_BUILDS_FK
            references BUILDS,
    MODULE_NAME_ID VARCHAR(1024) not null
--#endif
--#if oracle
    build_name   varchar2(255)  not null,
    build_number varchar2(255)  not null,
    build_date   number(19)     not null,
    ci_url       varchar2(1024) null,
    created      number(19)     not null,
    created_by   varchar2(64)   null,
    modified     number(19)     null,
    modified_by  varchar2(64)   null
--#endif
);

--#if postgresql mssql oracle
create unique index builds_name_number_date_idx
    on builds (build_name, build_number, build_date);
--#endif

--#if postgresql mysql mssql oracle
create table build_modules
--#endif
--#if derby
create table BUILD_ARTIFACTS
--#endif
(
--#if postgresql mysql mssql
    module_id      bigint        not null
--#endif
--#if derby
    ARTIFACT_ID BIGINT not null
        constraint BUILD_ARTIFACTS_PK
--#endif
--#if oracle
    module_id      number(19)     not null
--#endif
        primary key,
--#if postgresql mysql mssql
    build_id       bigint        not null,
    module_name_id varchar(1024) not null,
--#endif
--#if oracle
    build_id       number(19)     not null,
    module_name_id varchar2(1024) not null,
--#endif
--#if postgresql mysql mssql oracle
    constraint build_modules_builds_fk
        foreign key (build_id) references builds (build_id)
--#endif
--#if derby
    MODULE_ID BIGINT not null
        constraint BUILD_ARTIFACTS_MODULES_FK
            references BUILD_MODULES,
    ARTIFACT_NAME VARCHAR(1024) not null,
    ARTIFACT_TYPE VARCHAR(64),
    SHA1 VARCHAR(40),
    MD5 VARCHAR(32)
--#endif
);

--#if postgresql mysql mssql oracle
create table build_artifacts
--#endif
--#if derby
create index BUILD_ARTIFACTS_MD5_IDX
	on BUILD_ARTIFACTS (MD5);
--#endif

--#if derby
create index BUILD_ARTIFACTS_SHA1_IDX
	on BUILD_ARTIFACTS (SHA1);
--#endif

--#if derby
create table BUILD_DEPENDENCIES
--#endif
(
--#if postgresql mysql mssql
    artifact_id   bigint        not null
--#endif
--#if derby
    DEPENDENCY_ID BIGINT not null
        constraint BUILD_DEPENDENCIES_PK
--#endif
--#if oracle
    artifact_id   number(19)     not null
--#endif
        primary key,
--#if postgresql mysql mssql
    module_id     bigint        not null,
    artifact_name varchar(1024) not null,
    artifact_type varchar(64)   null,
    sha1          varchar(40)      null,
    md5           varchar(32)      null,
--#endif
--#if oracle
    module_id     number(19)     not null,
    artifact_name varchar2(1024) not null,
    artifact_type varchar2(64)   null,
    sha1          varchar2(40)       null,
    md5           varchar2(32)       null,
--#endif
--#if postgresql mysql mssql oracle
    constraint build_artifacts_modules_fk
        foreign key (module_id) references build_modules (module_id)
--#endif
--#if derby
    MODULE_ID BIGINT not null
        constraint BUILD_DEPENDENCIES_MODULES_FK
            references BUILD_MODULES,
    DEPENDENCY_NAME_ID VARCHAR(1024) not null,
    DEPENDENCY_SCOPES VARCHAR(1024),
    DEPENDENCY_TYPE VARCHAR(64),
    SHA1 VARCHAR(40),
    MD5 VARCHAR(32)
--#endif
);

--#if postgresql mysql mssql oracle
create index build_artifacts_md5_idx
    on build_artifacts (md5);
--#endif
--#if derby
create index BUILD_DEPENDENCIES_MD5_IDX
	on BUILD_DEPENDENCIES (MD5);
--#endif

--#if postgresql mysql mssql oracle
create index build_artifacts_module_id_idx
    on build_artifacts (module_id);
--#endif
--#if derby
create index BUILD_DEPENDENCIES_SHA1_IDX
	on BUILD_DEPENDENCIES (SHA1);
--#endif

--#if postgresql mysql mssql oracle
create index build_artifacts_sha1_idx
    on build_artifacts (sha1);
--#endif

--#if postgresql mysql mssql oracle
create table build_dependencies
--#endif
--#if derby
create table BUILD_PROMOTIONS
--#endif
(
--#if postgresql mysql mssql
    dependency_id      bigint        not null
--#endif
--#if oracle
    dependency_id      number(19)     not null
--#endif
--#if postgresql mysql mssql oracle
        primary key,
--#endif
--#if postgresql mysql mssql
    module_id          bigint        not null,
    dependency_name_id varchar(1024) not null,
    dependency_scopes  varchar(1024) null,
    dependency_type    varchar(64)   null,
    sha1               varchar(40)      null,
    md5                varchar(32)      null,
--#endif
--#if oracle
    module_id          number(19)     not null,
    dependency_name_id varchar2(1024) not null,
    dependency_scopes  varchar2(1024) null,
    dependency_type    varchar2(64)   null,
    sha1               varchar2(40)       null,
    md5                varchar2(32)       null,
--#endif
--#if postgresql mysql mssql oracle
    constraint build_dependencies_modules_fk
        foreign key (module_id) references build_modules (module_id)
--#endif
--#if derby
    BUILD_ID BIGINT not null
        constraint BUILD_PROMOTIONS_BUILDS_FK
            references BUILDS,
    CREATED BIGINT not null,
    CREATED_BY VARCHAR(64),
    STATUS VARCHAR(64) not null,
    REPO VARCHAR(64),
    PROMOTION_COMMENT VARCHAR(1024),
    CI_USER VARCHAR(64)
--#endif
);

--#if postgresql mysql mssql oracle
create index build_dependencies_md5_idx
    on build_dependencies (md5);
--#endif
--#if derby
create unique index BUILD_PROMOTIONS_CREATED_IDX
    on BUILD_PROMOTIONS (BUILD_ID, CREATED);
--#endif

--#if postgresql mysql mssql oracle
create index build_dependencies_module_idx
    on build_dependencies (module_id);
--#endif
--#if derby
create index BUILD_PROMOTIONS_STATUS_IDX
	on BUILD_PROMOTIONS (STATUS);
--#endif

--#if postgresql mysql mssql oracle
create index build_dependencies_sha1_idx
    on build_dependencies (sha1);
--#endif

--#if postgresql mysql mssql oracle
create index build_modules_build_id_idx
    on build_modules (build_id);
--#endif

--#if postgresql mysql mssql oracle
create table build_promotions
--#endif
--#if derby
create table BUILD_PROPS
--#endif
(
--#if postgresql mysql mssql
    build_id          bigint        not null,
    created           bigint        not null,
    created_by        varchar(64)   null,
    status            varchar(64)   not null,
    repo              varchar(64)   null,
    promotion_comment varchar(1024) null,
    ci_user           varchar(64)   null,
--#endif
--#if oracle
    build_id          number(19)     not null,
    created           number(19)     not null,
    created_by        varchar2(64)   null,
    status            varchar2(64)   not null,
    repo              varchar2(64)   null,
    promotion_comment varchar2(1024) null,
    ci_user           varchar2(64)   null,
--#endif
--#if postgresql mysql mssql oracle
    constraint build_promotions_builds_fk
        foreign key (build_id) references builds (build_id)
);
create unique index build_promotions_created_idx
    on build_promotions (build_id, created);
--#endif

--#if postgresql mysql mssql oracle
create index build_promotions_status_idx
    on build_promotions (status);
--#endif

--#if postgresql mysql mssql oracle
create table build_props
(
--#endif
--#if postgresql mysql mssql
    prop_id    bigint        not null
--#endif
--#if derby
    PROP_ID BIGINT not null
        constraint BUILD_PROPS_PK
--#endif
--#if oracle
    prop_id    number(19)     not null
--#endif
        primary key,
--#if postgresql mysql mssql
    build_id   bigint        not null,
    prop_key   varchar(255)  null,
    prop_value varchar(2048) null,
--#endif
--#if oracle
    build_id   number(19)     not null,
    prop_key   varchar2(255)  null,
    prop_value varchar2(2048) null,
--#endif
--#if postgresql mysql mssql oracle
    constraint build_props_builds_fk
        foreign key (build_id) references builds (build_id)
--#endif
--#if derby
    BUILD_ID BIGINT not null
        constraint BUILD_PROPS_BUILDS_FK
            references BUILDS,
    PROP_KEY VARCHAR(255),
    PROP_VALUE VARCHAR(2048)
--#endif
);

--#if postgresql mysql mssql oracle
create index build_props_build_id_idx
    on build_props (build_id);
--#endif
--#if derby
create index BUILD_PROPS_PROP_KEY_IDX
	on BUILD_PROPS (PROP_KEY);
--#endif

--#if postgresql mysql mssql oracle
create index build_props_prop_key_idx
    on build_props (prop_key);
--#endif
--#if derby
create index BUILD_PROPS_PROP_VALUE_IDX
	on BUILD_PROPS (PROP_VALUE);
--#endif

--#if postgresql mysql mssql oracle
create index build_props_prop_value_idx
--#endif
--#if postgresql mssql oracle
    on build_props (prop_value);
--#endif
--#if mysql
    on build_props (prop_value(255));
--#endif

--#if postgresql mysql mssql oracle
create table bundle_blobs
--#endif
--#if derby
create table BUNDLE_BLOBS
--#endif
(
--#if postgresql mysql mssql
    id        bigint not null
--#endif
--#if derby
    ID BIGINT not null
        constraint BUNDLE_BLOBS_PK
--#endif
--#if oracle
    id        number(19) not null
--#endif
        primary key,
--#if postgresql
    data      bytea  not null,
--#endif
--#if mysql
    data      longblob not null,
--#endif
--#if mssql
    data      varbinary(max) not null,
--#endif
--#if postgresql mysql mssql
    bundle_id bigint not null,
--#endif
--#if oracle
    data      blob       not null,
    bundle_id number(19) not null,
--#endif
--#if postgresql mysql mssql oracle
    constraint bundle_id_idx
        unique (bundle_id),
    constraint bundle_id_bundle_blobs_fk
        foreign key (bundle_id) references artifact_bundles (id)
--#endif
--#if derby
    DATA BLOB not null,
    BUNDLE_ID BIGINT not null
        constraint BUNDLE_ID_IDX
            unique
        constraint BUNDLE_ID_BUNDLE_BLOBS_FK
            references ARTIFACT_BUNDLES
--#endif
);

--#if postgresql mysql mssql oracle
create table configs
--#endif
--#if derby
create table CONFIGS
--#endif
(
--#if postgresql mysql mssql
    config_name   varchar(255) not null
--#endif
--#if derby
    CONFIG_NAME VARCHAR(255) not null
        constraint CONFIGS_PK
--#endif
--#if oracle
    config_name   varchar2(255) not null
--#endif
        primary key,
--#if postgresql mysql mssql
    last_modified bigint       not null,
--#endif
--#if postgresql
    data          bytea        not null
--#endif
--#if mysql
    data          longblob     not null
--#endif
--#if mssql
    data          varbinary(max) not null
--#endif
--#if derby
    LAST_MODIFIED BIGINT not null,
    DATA BLOB not null
--#endif
--#if oracle
    last_modified number(19)    not null,
    data          blob          not null
--#endif
);

--#if postgresql mysql mssql oracle
create table db_properties
--#endif
--#if derby
create table DB_PROPERTIES
--#endif
(
--#if postgresql mysql mssql
    installation_date    bigint      not null
--#endif
--#if derby
    INSTALLATION_DATE BIGINT not null
        constraint DB_PROPERTIES_PK
--#endif
--#if oracle
    installation_date    number(19)   not null
--#endif
        primary key,
--#if postgresql mysql mssql
    artifactory_version  varchar(30) not null,
    artifactory_revision int         null,
    artifactory_release  bigint      null
--#endif
--#if derby
    ARTIFACTORY_VERSION VARCHAR(30) not null,
    ARTIFACTORY_REVISION INTEGER,
    ARTIFACTORY_RELEASE BIGINT
--#endif
--#if oracle
    artifactory_version  varchar2(30) not null,
    artifactory_revision number(10)   null,
    artifactory_release  number(19)   null
--#endif
);

--#if postgresql mysql mssql oracle
create table distributed_locks
--#endif
--#if derby
create table DISTRIBUTED_LOCKS
--#endif
(
--#if postgresql mysql mssql
    category          varchar(64)  not null,
    lock_key          varchar(255) not null,
    owner             varchar(64)  not null,
    owner_thread      bigint       not null,
    owner_thread_name varchar(64)  not null,
    acquire_time      bigint       not null,
--#endif
--#if oracle
    category          varchar2(64)  not null,
    lock_key          varchar2(255) not null,
    owner             varchar2(64)  not null,
    owner_thread      number(19)    not null,
    owner_thread_name varchar2(64)  not null,
    acquire_time      number(19)    not null,
--#endif
--#if postgresql mysql oracle
    primary key (category, lock_key)
--#endif
--#if mssql
    CONSTRAINT locks_pk PRIMARY KEY (category, lock_key)
--#endif
--#if derby
    CATEGORY VARCHAR(64) not null,
    LOCK_KEY VARCHAR(255) not null,
    OWNER VARCHAR(64) not null,
    OWNER_THREAD BIGINT not null,
    OWNER_THREAD_NAME VARCHAR(64) not null,
    ACQUIRE_TIME BIGINT not null,
    constraint LOCKS_PK
        primary key (CATEGORY, LOCK_KEY)
--#endif
);

--#if postgresql mysql mssql oracle
create index distributed_locks_owner
    on distributed_locks (owner);
--#endif
--#if derby
create index DISTRIBUTED_LOCKS_OWNER
	on DISTRIBUTED_LOCKS (OWNER);
--#endif

--#if postgresql mysql mssql oracle
create index distributed_locks_owner_thread
    on distributed_locks (owner_thread);
--#endif
--#if derby
create index DISTRIBUTED_LOCKS_OWNER_THREAD
	on DISTRIBUTED_LOCKS (OWNER_THREAD);
--#endif

--#if postgresql mysql mssql oracle
create table indexed_archives
--#endif
--#if derby
create table INDEXED_ARCHIVES
--#endif
(
--#if postgresql mysql mssql
    archive_sha1        varchar(40) not null
--#endif
--#if oracle
    archive_sha1        varchar2(40)   not null
--#endif
--#if postgresql mysql mssql oracle
        primary key,
--#endif
--#if postgresql mysql mssql
    indexed_archives_id bigint   not null,
--#endif
--#if oracle
    indexed_archives_id number(19) not null,
--#endif
--#if postgresql mysql mssql oracle
    constraint indexed_archives_id_uq
        unique (indexed_archives_id),
    constraint indexed_archives_binaries_fk
        foreign key (archive_sha1) references binaries (sha1)
--#endif
--#if derby
    ARCHIVE_SHA1 VARCHAR(40) not null
        constraint INDEXED_ARCHIVES_PK
            primary key
        constraint INDEXED_ARCHIVES_BINARIES_FK
            references BINARIES,
    INDEXED_ARCHIVES_ID BIGINT not null
        unique
--#endif
);

--#if postgresql mysql mssql oracle
create table indexed_archives_entries
--#endif
--#if derby
create table INDEXED_ARCHIVES_ENTRIES
--#endif
(
--#if postgresql mysql mssql
    indexed_archives_id bigint not null,
    entry_path_id       bigint not null,
    entry_name_id       bigint not null,
--#endif
--#if oracle
    indexed_archives_id number(19) not null,
    entry_path_id       number(19) not null,
    entry_name_id       number(19) not null,
--#endif
--#if postgresql mysql mssql oracle
    primary key (indexed_archives_id, entry_path_id, entry_name_id),
    constraint entry_name_id_fk
        foreign key (entry_name_id) references archive_names (name_id),
    constraint entry_path_id_fk
        foreign key (entry_path_id) references archive_paths (path_id),
    constraint indexed_archives_id_fk
        foreign key (indexed_archives_id) references indexed_archives (indexed_archives_id)
--#endif
--#if derby
    INDEXED_ARCHIVES_ID BIGINT not null
        constraint INDEXED_ARCHIVES_ID_FK
            references INDEXED_ARCHIVES (INDEXED_ARCHIVES_ID),
    ENTRY_PATH_ID BIGINT not null
        constraint ENTRY_PATH_ID_FK
            references ARCHIVE_PATHS,
    ENTRY_NAME_ID BIGINT not null
        constraint ENTRY_NAME_ID_FK
            references ARCHIVE_NAMES,
    constraint INDEXED_ARCHIVES_ENTRIES_PK
        primary key (INDEXED_ARCHIVES_ID, ENTRY_PATH_ID, ENTRY_NAME_ID)
--#endif
);

--#if postgresql mysql mssql oracle
create index indexed_entries_name_idx
    on indexed_archives_entries (entry_name_id);
--#endif

--#if postgresql mysql mssql oracle
create index indexed_entries_path_idx
    on indexed_archives_entries (entry_path_id);
--#endif

--#if postgresql mysql mssql oracle
create table master_key_status
--#endif
--#if derby
create table MASTER_KEY_STATUS
--#endif
(
--#if postgresql
    is_unique_key  boolean     not null,
--#endif
--#if mysql mssql
    is_unique_key  bit         not null,
--#endif
--#if postgresql mysql mssql
    status         varchar(16) not null,
    set_by_node_id varchar(64) not null,
    kid            varchar(64)    not null
--#endif
--#if derby
    IS_UNIQUE_KEY SMALLINT not null
        unique,
    STATUS VARCHAR(16) not null,
    SET_BY_NODE_ID VARCHAR(64) not null,
    KID VARCHAR(64) not null
        constraint KID_PK
--#endif
--#if oracle
    is_unique_key  varchar2(1)      not null,
    status         varchar2(16) not null,
    set_by_node_id varchar2(64) not null,
    kid            varchar2(64)     not null
--#endif
        primary key,
--#if postgresql mysql mssql
    expires        bigint      not null,
--#endif
--#if oracle
    expires        number(19)   not null,
--#endif
--#if postgresql mysql mssql oracle
    constraint unique_key
        unique (is_unique_key)
--#endif
--#if derby
    EXPIRES BIGINT not null
--#endif
);

--#if postgresql mysql mssql oracle
create table module_props
--#endif
--#if derby
create table MODULE_PROPS
--#endif
(
--#if postgresql mysql mssql
    prop_id    bigint        not null
--#endif
--#if derby
    PROP_ID BIGINT not null
        constraint MODULE_PROPS_PK
--#endif
--#if oracle
    prop_id    number(19)     not null
--#endif
        primary key,
--#if postgresql mysql mssql
    module_id  bigint        not null,
    prop_key   varchar(255)  null,
    prop_value varchar(2048) null,
--#endif
--#if oracle
    module_id  number(19)     not null,
    prop_key   varchar2(255)  null,
    prop_value varchar2(2048) null,
--#endif
--#if postgresql mysql mssql oracle
    constraint module_props_modules_fk
        foreign key (module_id) references build_modules (module_id)
--#endif
--#if derby
    MODULE_ID BIGINT not null
        constraint MODULE_PROPS_MODULES_FK
            references BUILD_MODULES,
    PROP_KEY VARCHAR(255),
    PROP_VALUE VARCHAR(2048)
--#endif
);

--#if postgresql mysql mssql oracle
create index module_props_module_id_idx
    on module_props (module_id);
--#endif
--#if derby
create index MODULE_PROPS_PROP_KEY_IDX
	on MODULE_PROPS (PROP_KEY);
--#endif

--#if postgresql mysql mssql oracle
create index module_props_prop_key_idx
    on module_props (prop_key);
--#endif
--#if derby
create index MODULE_PROPS_PROP_VALUE_IDX
	on MODULE_PROPS (PROP_VALUE);
--#endif

--#if postgresql mysql mssql oracle
create index module_props_prop_value_idx
--#endif
--#if postgresql mssql oracle
    on module_props (prop_value);
--#endif
--#if mysql
    on module_props (prop_value(255));
--#endif

--#if postgresql mysql mssql oracle
create table node_events
--#endif
--#if derby
create table NODES
--#endif
(
--#if postgresql mysql mssql
    event_id   bigint        not null
--#endif
--#if derby
    NODE_ID BIGINT not null
        constraint NODES_PK
--#endif
--#if oracle
    event_id   number(19)     not null
--#endif
        primary key,
--#if postgresql mysql mssql
    timestamp  bigint        not null,
    event_type smallint      not null,
    path       varchar(1344) not null
--#endif
--#if oracle
    timestamp  number(19)     not null,
    event_type number(5)      not null,
    path       varchar2(1344) not null
--#endif
--#if postgresql mysql mssql oracle
);
create index node_events_full_idx
--#endif
--#if postgresql mssql oracle
    on node_events (timestamp, event_id, event_type, path);
--#endif
--#if mysql
    on node_events (timestamp, event_id, event_type, path(255));
--#endif

--#if postgresql mysql mssql oracle
create table nodes
(
--#endif
--#if postgresql mysql mssql
    node_id            bigint        not null
--#endif
--#if oracle
    node_id            number(19)     not null
--#endif
--#if postgresql mysql mssql oracle
        primary key,
--#endif
--#if postgresql mssql
    node_type          smallint      not null,
--#endif
--#if mysql
    node_type          tinyint       not null,
--#endif
--#if postgresql mysql mssql
    repo               varchar(64)   not null,
    node_path          varchar(1024) not null,
    node_name          varchar(255)  not null,
--#endif
--#if postgresql mssql
    depth              smallint      not null,
--#endif
--#if mysql
    depth              tinyint       not null,
--#endif
--#if postgresql mysql mssql
    created            bigint        not null,
    created_by         varchar(64)   null,
    modified           bigint        not null,
    modified_by        varchar(64)   null,
    updated            bigint        null,
    bin_length         bigint        null,
    sha1_actual        varchar(40)      null,
    sha1_original      varchar(1024) null,
    md5_actual         varchar(32)      null,
    md5_original       varchar(1024) null,
    sha256             varchar(64)      null,
    repo_path_checksum varchar(40)      null,
--#endif
--#if oracle
    node_type          number(5)      not null,
    repo               varchar2(64)   not null,
    node_path          varchar2(1024) not null,
    node_name          varchar2(255)  not null,
    depth              number(5)      not null,
    created            number(19)     not null,
    created_by         varchar2(64)   null,
    modified           number(19)     not null,
    modified_by        varchar2(64)   null,
    updated            number(19)     null,
    bin_length         number(19)     null,
    sha1_actual        varchar2(40)       null,
    sha1_original      varchar2(1024) null,
    md5_actual         varchar2(32)       null,
    md5_original       varchar2(1024) null,
    sha256             varchar2(64)       null,
    repo_path_checksum varchar2(40)       null,
--#endif
--#if postgresql mysql mssql oracle
    constraint nodes_binaries_fk
        foreign key (sha1_actual) references binaries (sha1)
--#endif
--#if derby
    NODE_TYPE SMALLINT not null,
    REPO VARCHAR(64) not null,
    NODE_PATH VARCHAR(1024) not null,
    NODE_NAME VARCHAR(255) not null,
    DEPTH SMALLINT not null,
    CREATED BIGINT not null,
    CREATED_BY VARCHAR(64),
    MODIFIED BIGINT not null,
    MODIFIED_BY VARCHAR(64),
    UPDATED BIGINT,
    BIN_LENGTH BIGINT,
    SHA1_ACTUAL VARCHAR(40)
        constraint NODES_BINARIES_FK
            references BINARIES,
    SHA1_ORIGINAL VARCHAR(1024),
    MD5_ACTUAL VARCHAR(32),
    MD5_ORIGINAL VARCHAR(1024),
    SHA256 VARCHAR(64),
    REPO_PATH_CHECKSUM VARCHAR(40),
    constraint NODES_REPO_PATH_NAME_IDX
        unique (REPO, NODE_PATH, NODE_NAME)
--#endif
);

--#if postgresql mysql mssql oracle
create table bundle_files
--#endif
--#if derby
create table BUNDLE_FILES
--#endif
(
--#if postgresql mysql mssql
    id        bigint        not null
--#endif
--#if derby
    ID BIGINT not null
        constraint BUNDLE_NODE_PK
--#endif
--#if oracle
    id        number(19)     not null
--#endif
        primary key,
--#if postgresql mysql mssql
    node_id   bigint        not null,
    bundle_id bigint        not null,
    repo_path varchar(1090) not null,
--#endif
--#if oracle
    node_id   number(19)     not null,
    bundle_id number(19)     not null,
    repo_path varchar2(1090) not null,
--#endif
--#if postgresql mysql mssql oracle
    constraint bundle_id_bundle_files_fk
        foreign key (bundle_id) references artifact_bundles (id),
    constraint node_id_nodes_fk
        foreign key (node_id) references nodes (node_id)
--#endif
--#if derby
    NODE_ID BIGINT not null
        constraint NODE_ID_NODES_FK
            references NODES,
    BUNDLE_ID BIGINT not null
        constraint BUNDLE_ID_BUNDLE_FILES_FK
            references ARTIFACT_BUNDLES,
    REPO_PATH VARCHAR(1090) not null
--#endif
);

--#if postgresql mysql mssql oracle
create table node_meta_infos
--#endif
--#if derby
create index NODES_MD5_ACTUAL_IDX
	on NODES (MD5_ACTUAL);
--#endif

--#if derby
create index NODES_NODE_NAME_IDX
	on NODES (NODE_NAME);
--#endif

--#if derby
create index NODES_NODE_PATH_IDX
	on NODES (NODE_PATH);
--#endif

--#if derby
create index NODES_SHA256_IDX
	on NODES (SHA256);
--#endif

--#if derby
create table NODE_EVENTS
--#endif
(
--#if postgresql mysql mssql
    node_id           bigint      not null
--#endif
--#if derby
    EVENT_ID BIGINT not null
        constraint NODE_EVENTS_PK
--#endif
--#if oracle
    node_id           number(19)   not null
--#endif
        primary key,
--#if postgresql mysql mssql
    props_modified    bigint      null,
    props_modified_by varchar(64) null,
--#endif
--#if oracle
    props_modified    number(19)   null,
    props_modified_by varchar2(64) null,
--#endif
--#if postgresql mysql mssql oracle
    constraint node_meta_infos_nodes_fk
        foreign key (node_id) references nodes (node_id)
--#endif
--#if derby
    TIMESTAMP BIGINT not null,
    EVENT_TYPE SMALLINT not null,
    PATH VARCHAR(1344) not null
--#endif
);

--#if postgresql mysql mssql oracle
create table node_props
--#endif
--#if derby
create index NODE_EVENTS_FULL_IDX
	on NODE_EVENTS (TIMESTAMP, EVENT_ID, EVENT_TYPE, PATH);
--#endif

--#if derby
create table NODE_META_INFOS
--#endif
(
--#if postgresql mysql mssql
    prop_id    bigint        not null
--#endif
--#if oracle
    prop_id    number(19)     not null
--#endif
--#if postgresql mysql mssql oracle
        primary key,
--#endif
--#if postgresql mysql mssql
    node_id    bigint        not null,
    prop_key   varchar(255)  null,
    prop_value varchar(2400) null,
--#endif
--#if oracle
    node_id    number(19)     not null,
    prop_key   varchar2(255)  null,
    prop_value varchar2(2400) null,
--#endif
--#if postgresql mysql oracle
    constraint node_props_nodes_fk
        foreign key (node_id) references nodes (node_id)
--#endif
--#if derby
    NODE_ID BIGINT not null
        constraint NODE_META_INFOS_PK
            primary key
        constraint NODE_META_INFOS_NODES_FK
            references NODES,
    PROPS_MODIFIED BIGINT,
    PROPS_MODIFIED_BY VARCHAR(64)
--#endif
);

--#if postgresql mysql oracle
create index node_props_node_prop_value_idx
--#endif
--#if postgresql oracle
    on node_props (node_id, prop_key, prop_value);
--#endif
--#if mysql
    on node_props (node_id, prop_key, prop_value(255));
--#endif

--#if postgresql mysql oracle
create index node_props_prop_key_value_idx
--#endif
--#if postgresql oracle
    on node_props (prop_key, prop_value);
--#endif
--#if mysql
    on node_props (prop_key, prop_value(255));
--#endif
--#if mssql
create index node_props_prop_key_value_idx on node_props (prop_key) include (prop_value);
create index node_props_prop_value_key_idx on node_props (prop_value) include (prop_key);
create index node_props_node_prop_value_idx on node_props (node_id) include (prop_key, prop_value);
--#endif

--#if postgresql mysql mssql oracle
create index nodes_md5_actual_idx
    on nodes (md5_actual);
--#endif

--#if postgresql mysql mssql oracle
create index nodes_node_name_idx
--#endif
--#if postgresql
    on nodes (node_name varchar_pattern_ops);
--#endif
--#if mysql mssql oracle
    on nodes (node_name);
--#endif

--#if postgresql mysql mssql oracle
create index nodes_node_path_idx
--#endif
--#if postgresql mssql oracle
    on nodes (node_path);
--#endif
--#if mysql
    on nodes (node_path(255));
--#endif

--#if postgresql mysql mssql oracle
create index nodes_repo_path_checksum
    on nodes (repo_path_checksum);
--#endif

--#if postgresql mysql mssql oracle
create index nodes_repo_path_name_idx
--#endif
--#if postgresql mssql oracle
    on nodes (repo, node_path, node_name);
--#endif
--#if mysql
    on nodes (repo, node_path(255), node_name);
--#endif

--#if postgresql mysql mssql oracle
create index nodes_sha1_actual_idx
    on nodes (sha1_actual);
--#endif

--#if postgresql mysql mssql oracle
create index nodes_sha256_idx
    on nodes (sha256);
--#endif

--#if postgresql mysql mssql oracle
create table permission_targets
--#endif
--#if derby
create table NODE_PROPS
--#endif
(
--#if postgresql mysql mssql
    perm_target_id   bigint        not null
--#endif
--#if derby
    PROP_ID BIGINT not null
        constraint NODE_PROPS_PK
--#endif
--#if oracle
    perm_target_id   number(19)     not null
--#endif
        primary key,
--#if postgresql mysql mssql
    perm_target_name varchar(64)   not null,
    includes         varchar(1024) null,
    excludes         varchar(1024) null,
--#endif
--#if oracle
    perm_target_name varchar2(64)   not null,
    includes         varchar2(1024) null,
    excludes         varchar2(1024) null,
--#endif
--#if postgresql mysql mssql oracle
    constraint permission_targets_name_idx
        unique (perm_target_name)
--#endif
--#if derby
    NODE_ID BIGINT not null
        constraint NODE_PROPS_NODES_FK
            references NODES,
    PROP_KEY VARCHAR(255),
    PROP_VALUE VARCHAR(2400)
--#endif
);

--#if postgresql mssql oracle
create table acls
--#endif
--#if derby
create index NODE_PROPS_PROP_KEY_IDX
	on NODE_PROPS (PROP_KEY);
--#endif

--#if derby
create index NODE_PROPS_PROP_VALUE_IDX
	on NODE_PROPS (PROP_VALUE);
--#endif

--#if derby
create table PERMISSION_TARGETS
--#endif
--#if postgresql mssql derby oracle
(
--#endif
--#if postgresql mssql
    acl_id         bigint      not null
--#endif
--#if derby
    PERM_TARGET_ID BIGINT not null
        constraint PERMISSION_TARGETS_PK
--#endif
--#if oracle
    acl_id         number(19)   not null
--#endif
--#if postgresql mssql derby oracle
        primary key,
--#endif
--#if postgresql mssql
    perm_target_id bigint      null,
    modified       bigint      null,
    modified_by    varchar(64) null,
--#endif
--#if oracle
    perm_target_id number(19)   null,
    modified       number(19)   null,
    modified_by    varchar2(64) null,
--#endif
--#if postgresql mssql oracle
    constraint acls_permission_targets_fk
        foreign key (perm_target_id) references permission_targets (perm_target_id)
--#endif
--#if derby
    PERM_TARGET_NAME VARCHAR(64) not null
        constraint PERMISSION_TARGETS_NAME_IDX
            unique,
    INCLUDES VARCHAR(1024),
    EXCLUDES VARCHAR(1024)
--#endif
--#if postgresql mssql derby oracle
);
--#endif

--#if postgresql mssql oracle
create index acls_perm_target_id_idx
    on acls (perm_target_id);
--#endif

--#if postgresql mysql mssql oracle
create table permission_target_repos
--#endif
--#if derby
create table ACLS
--#endif
(
--#if postgresql mysql mssql
    perm_target_id bigint      not null,
    repo_key       varchar(64) not null,
--#endif
--#if oracle
    perm_target_id number(19)   not null,
    repo_key       varchar2(64) not null,
--#endif
--#if postgresql mysql mssql oracle
    constraint permission_target_repos_fk
        foreign key (perm_target_id) references permission_targets (perm_target_id)
--#endif
--#if derby
    ACL_ID BIGINT not null
        constraint ACLS_PK
            primary key,
    PERM_TARGET_ID BIGINT
        constraint ACLS_PERMISSION_TARGETS_FK
            references PERMISSION_TARGETS,
    MODIFIED BIGINT,
    MODIFIED_BY VARCHAR(64)
--#endif
);

--#if postgresql mysql mssql oracle
create table stats
--#endif
--#if derby
create table PERMISSION_TARGET_REPOS
--#endif
(
--#if postgresql mysql mssql
    node_id            bigint      not null
--#endif
--#if oracle
    node_id            number(19)   not null
--#endif
--#if postgresql mysql mssql oracle
        primary key,
--#endif
--#if postgresql mysql mssql
    download_count     bigint      null,
    last_downloaded    bigint      null,
    last_downloaded_by varchar(64) null,
--#endif
--#if oracle
    download_count     number(19)   null,
    last_downloaded    number(19)   null,
    last_downloaded_by varchar2(64) null,
--#endif
--#if postgresql mysql mssql oracle
    constraint stats_nodes_fk
        foreign key (node_id) references nodes (node_id)
--#endif
--#if derby
    PERM_TARGET_ID BIGINT not null
        constraint PERMISSION_TARGET_REPOS_FK
            references PERMISSION_TARGETS,
    REPO_KEY VARCHAR(64) not null
--#endif
);

--#if postgresql mysql mssql oracle
create table stats_remote
--#endif
--#if derby
create table STATS
--#endif
(
--#if postgresql mysql mssql
    node_id            bigint        not null,
    origin             varchar(64)   not null,
    download_count     bigint        null,
    last_downloaded    bigint        null,
    last_downloaded_by varchar(64)   null,
    path               varchar(1024) null,
--#endif
--#if oracle
    node_id            number(19)     not null,
    origin             varchar2(64)   not null,
    download_count     number(19)     null,
    last_downloaded    number(19)     null,
    last_downloaded_by varchar2(64)   null,
    path               varchar2(1024) null,
--#endif
--#if postgresql mysql mssql oracle
    primary key (node_id, origin),
    constraint stats_remote_nodes_fk
        foreign key (node_id) references nodes (node_id)
--#endif
--#if derby
    NODE_ID BIGINT not null
        constraint STATS_PK
            primary key
        constraint STATS_NODES_FK
            references NODES,
    DOWNLOAD_COUNT BIGINT,
    LAST_DOWNLOADED BIGINT,
    LAST_DOWNLOADED_BY VARCHAR(64)
--#endif
);

--#if postgresql mysql mssql oracle
create table tasks
--#endif
--#if derby
create table STATS_REMOTE
--#endif
(
--#if postgresql mysql mssql
    task_type    varchar(32)   not null,
    task_context varchar(1024) not null,
    created      bigint        null
--#endif
--#if derby
    NODE_ID BIGINT not null
        constraint STATS_REMOTE_NODES_FK
            references NODES,
    ORIGIN VARCHAR(64) not null,
    DOWNLOAD_COUNT BIGINT,
    LAST_DOWNLOADED BIGINT,
    LAST_DOWNLOADED_BY VARCHAR(64),
    PATH VARCHAR(1024),
    constraint STATS_REMOTE_PK
        primary key (NODE_ID, ORIGIN)
--#endif
--#if oracle
    task_type    varchar2(32)   not null,
    task_context varchar2(1024) not null,
    created      number(19)     null
--#endif
);

--#if postgresql mysql mssql oracle
create index tasks_type_context_idx
--#endif
--#if postgresql mssql oracle
    on tasks (task_type, task_context);
--#endif
--#if mysql
    on tasks (task_type, task_context(255));
--#endif

--#if postgresql mysql mssql oracle
create table trusted_keys
--#endif
--#if derby
create table TASKS
--#endif
(
--#if postgresql mysql mssql
    kid         varchar(6)    not null
--#endif
--#if oracle
    kid         varchar2(6)    not null
--#endif
--#if postgresql mysql mssql oracle
        primary key,
--#endif
--#if postgresql mysql mssql
    trusted_key varchar(4000) not null,
    fingerprint varchar(255)  not null,
    alias       varchar(255)  null,
    issued      bigint        null,
    issued_by   varchar(255)  null,
    expiry      bigint        null
--#endif
--#if derby
    TASK_TYPE VARCHAR(32) not null,
    TASK_CONTEXT VARCHAR(1024) not null,
    CREATED BIGINT
--#endif
--#if oracle
    trusted_key varchar2(4000) not null,
    fingerprint varchar2(255)  not null,
    alias       varchar2(255)  null,
    issued      number(19)     null,
    issued_by   varchar2(255)  null,
    expiry      number(19)     null
--#endif
);

--#if postgresql mysql mssql oracle
create table unique_ids
--#endif
--#if derby
create index TASKS_TYPE_CONTEXT_IDX
	on TASKS (TASK_TYPE, TASK_CONTEXT);
--#endif

--#if derby
create table TRUSTED_KEYS
--#endif
(
--#if postgresql mysql mssql
    index_type varchar(32) not null
--#endif
--#if derby
    KID VARCHAR(6) not null
        constraint TRUSTED_KEYS_PK
--#endif
--#if oracle
    index_type varchar2(32) not null
--#endif
        primary key,
--#if postgresql mysql mssql
    current_id bigint      not null
--#endif
--#if derby
    TRUSTED_KEY VARCHAR(4000) not null,
    FINGERPRINT VARCHAR(255) not null,
    ALIAS VARCHAR(255),
    ISSUED BIGINT,
    ISSUED_BY VARCHAR(255),
    EXPIRY BIGINT
--#endif
--#if oracle
    current_id number(19)   not null
--#endif
);

--#if postgresql mysql mssql oracle
create table watches
--#endif
--#if derby
create table UNIQUE_IDS
--#endif
(
--#if postgresql mysql mssql
    watch_id bigint      not null
--#endif
--#if derby
    INDEX_TYPE VARCHAR(32) not null
        constraint UNIQUE_IDS_PK
--#endif
--#if oracle
    watch_id number(19)   not null
--#endif
        primary key,
--#if postgresql mysql mssql
    node_id  bigint      not null,
    username varchar(64) not null,
    since    bigint      not null,
--#endif
--#if oracle
    node_id  number(19)   not null,
    username varchar2(64) not null,
    since    number(19)   not null,
--#endif
--#if postgresql mysql mssql oracle
    constraint watches_nodes_fk
        foreign key (node_id) references nodes (node_id)
--#endif
--#if derby
    CURRENT_ID BIGINT not null
--#endif
);

--#if postgresql mysql mssql oracle
create index watches_node_id_idx
    on watches (node_id);
--#endif
--#if derby
create table WATCHES
(
    WATCH_ID BIGINT not null
        constraint WATCHES_PK
            primary key,
    NODE_ID BIGINT not null
        constraint WATCHES_NODES_FK
            references NODES,
    USERNAME VARCHAR(64) not null,
    SINCE BIGINT not null
);
--#endif
