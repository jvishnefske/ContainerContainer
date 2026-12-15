delete
from node_event_cursor
where operator_id in (
    'test1-repo-federated_replicationhttp://docker.for.mac.localhost:10102/artifactory/test1-repo-cursor',
    'test2-repo-federated_replicationhttp://docker.for.mac.localhost:10102/artifactory/test2-repo-cursor',
    'test3-repo-federated_replicationhttp://docker.for.mac.localhost:10102/artifactory/test3-repo-cursor',
    'test4-repo-federated_replicationhttp://docker.for.mac.localhost:10102/artifactory/test4-repo-cursor',
    'non-federated-repohttp://docker.for.mac.localhost:10102/artifactory/non-federated-repo-cursor');


delete
from node_events
where event_id in (
    22,
    23,
    24,
    25,
    26,
    27,
    28,
    29,
    30,
    31);