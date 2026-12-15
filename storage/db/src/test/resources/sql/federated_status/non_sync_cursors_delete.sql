delete
from node_event_cursor
where operator_id in (
    't1-repo-federated_replicationhttp://docker.for.mac.localhost:10102/artifactory/t1-repo-cursor',
    't2-repo-federated_replicationhttp://docker.for.mac.localhost:10102/artifactory/t2-repo-cursor',
    't3-repo-federated_replicationhttp://docker.for.mac.localhost:10102/artifactory/t3-repo-cursor',
    't4-repo-federated_replicationhttp://docker.for.mac.localhost:10102/artifactory/t4-repo-cursor',
    'non-federated-repohttp://docker.for.mac.localhost:10102/artifactory/non-federated-repo-cursor');
