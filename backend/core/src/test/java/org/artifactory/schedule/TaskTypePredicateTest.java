package org.artifactory.schedule;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

class TaskTypePredicateTest {

    @Test
    void matchesTasksOfTheGivenTypes() {
        Task task = mock(Task.class);
        doReturn(DummyQuartzCommandA.class).when(task).getType();
        assertTrue(new TaskTypePredicate(DummyQuartzCommandA.class).test(task));
        assertFalse(new TaskTypePredicate(DummyQuartzCommandB.class).test(task));
    }

    @Test
    void noTaskMatchesNoType() {
        assertFalse(new TaskTypePredicate(DummyQuartzCommandA.class).test(null));
    }

    @Test
    void subPredicateStillDecidesForNoTask() {
        TaskTypePredicate predicate = new TaskTypePredicate(DummyQuartzCommandA.class);
        predicate.addSubPredicate(task -> task == null);
        assertTrue(predicate.test(null));
    }
}
