delete
from node_events_errors
where error_id in (
    1,
    2);

delete
from node_events
where event_id in (
    1,
    2);