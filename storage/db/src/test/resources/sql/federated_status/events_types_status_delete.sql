delete
from node_event_cursor
where operator_id in (
    'fed1-federated_replicationhttp://docker.for.mac.localhost:10102/artifactory/fed1-cursor',
    'fed1-federated_replicationhttp://docker.for.mac.localhost:10103/artifactory/fed1-cursor',
    'fed1-federated_replicationhttp://docker.for.mac.localhost:10104/artifactory/fed1-cursor',
    'out-of-sync-federated_replicationhttp://docker.for.mac.localhost:10102/artifactory/out-of-sync-cursor',
    'non-federated-federated_replicationhttp://docker.for.mac.localhost:10102/artifactory/non-federated-cursor',
    'hint-not-null-federated_replicationhttp://docker.for.mac.localhost:10102/artifactory/hint-not-null-cursor',
    'no-match-federated_replicationhttp://docker.for.mac.localhost:10102/artifactory/no-match-cursor',
    'events-after-federated_replicationhttp://docker.for.mac.localhost:10102/artifactory/events-after-cursor',
    'out-of-sync-federated_replicationhttp://docker.for.mac.localhost:10103/artifactory/out-of-sync-cursor',
    'fed2-federated_replicationhttp://docker.for.mac.localhost:10105/artifactory/fed2-cursor');


delete
from node_events
where event_id in (
    1,
    2,
    3,
    4,
    5,
    6,
    7,
    8,
    9,
    10,
    11,
    12,
    13,
    14,
    15,
    16);
