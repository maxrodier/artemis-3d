package ca.artemis.vulkan.api.lifecycle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class NativeResourceTest {

    @Test
    void closeIsIdempotent() {
        TestResource resource = new TestResource();

        resource.close();
        resource.close();

        assertEquals(1, resource.closeCount);
        assertTrue(resource.isClosed());
    }

    @Test
    void failedCloseCanBeRetried() {
        TestResource resource = new TestResource();
        resource.failClose = true;

        assertThrows(IllegalStateException.class, resource::close);
        assertFalse(resource.isClosed());
        assertEquals(1, resource.closeCount);

        resource.failClose = false;
        resource.close();

        assertTrue(resource.isClosed());
        assertEquals(2, resource.closeCount);
    }


    @Test
    void requireOpenRejectsUseAfterClose() {
        TestResource resource = new TestResource();

        resource.requireOpenForTest();
        resource.close();

        assertThrows(IllegalStateException.class, resource::requireOpenForTest);
    }

    private static final class TestResource extends NativeResource {

        private int closeCount;
        private boolean failClose;

        private void requireOpenForTest() {
            requireOpen();
        }

        @Override
        protected void closeResource() {
            closeCount++;
            if(failClose) {
                throw new IllegalStateException("simulated close failure");
            }
        }
    }
}
