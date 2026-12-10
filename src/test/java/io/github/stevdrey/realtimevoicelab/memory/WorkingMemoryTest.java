package io.github.stevdrey.realtimevoicelab.memory;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.github.stevdrey.realtimevoicelab.memory.MemoryScope.Audience;
import io.github.stevdrey.realtimevoicelab.memory.WorkingMemory.Speaker;
import io.github.stevdrey.realtimevoicelab.memory.WorkingMemory.Turn;
import io.github.stevdrey.realtimevoicelab.realtime.RoleDefinition;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class WorkingMemoryTest {
    @Test
    void boundsHistoryAndClearsTheBufferOnClose() {
        var scope = new MemoryScope(UUID.randomUUID(), RoleDefinition.COMIC_CREATOR_COACH,
                Optional.empty(), Audience.CHILD);
        var previous = new WorkingMemory(scope, UUID.randomUUID(), 2);
        var next = new WorkingMemory(scope, UUID.randomUUID(), 2);
        try (previous; next) {
            var last = new Turn(Speaker.USER, "The paper fox");
            var reply = new Turn(Speaker.ASSISTANT, "What happens next?");
            previous.append(new Turn(Speaker.USER, "A moon garden"));
            previous.append(reply);
            previous.append(last);
            var callerSnapshot = previous.snapshot();
            assertEquals(List.of(reply, last), callerSnapshot);
            assertEquals(scope, previous.scope());
            assertNotEquals(previous.sessionId(), next.sessionId());
            assertTrue(next.snapshot().isEmpty());
            previous.close();
            assertTrue(previous.snapshot().isEmpty());
            assertEquals(List.of(reply, last), callerSnapshot);
            assertThrows(UnsupportedOperationException.class, callerSnapshot::clear);
            assertThrows(IllegalStateException.class, () -> previous.append(last));
            assertFalse(last.toString().contains(last.text()));
        }
    }
}
