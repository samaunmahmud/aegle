-- Two gaps in the loops, both of which left the patients who get lost outside the net.
--
-- First: a loop only opened for a critical or urgent finding. That is right for the escalating
-- clock those loops run, which would be noise for something nobody needs to ring about today. But
-- an incidental finding is exactly a routine one that still wants a scan in six or twelve months,
-- and the published figures put more than a third of those with no follow-up imaging within a
-- year. So a routine prediction can now have a loop too -- not on creation, which would open
-- thousands of them, but when somebody actually recommends a follow-up on it.
--
-- Second: a loop recorded when a follow-up was due and had nowhere to say what it was for. Without
-- that, nothing can look at the imaging record and ask whether a study of the right kind arrived,
-- and the only evidence of a follow-up is somebody remembering to tick a box months later.
ALTER TABLE finding_loops
    ADD COLUMN follow_up_modality  text,
    ADD COLUMN follow_up_body_part text;

COMMENT ON COLUMN finding_loops.follow_up_modality IS
    'The kind of study wanted. Null means any kind counts, which is loose, but a recommendation '
    'that vague cannot be held to anything tighter.';

COMMENT ON COLUMN finding_loops.follow_up_body_part IS
    'The region wanted. Null means any region counts, for the same reason.';

-- Loops opened for a routine finding have no escalating clock to serve, so the partial index that
-- drives the chase list should not pick them up until they are actually late. It already keys on
-- unacknowledged, unstood-down loops; a routine one is acknowledged at the moment it is opened,
-- which keeps it out of that list and in the follow-up list where it belongs.
