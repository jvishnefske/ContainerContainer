package org.artifactory.descriptor.repo;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.InvalidTypeIdException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Repository descriptors keep their "@class" type ids, but JSON can name only the descriptor classes. */
class RepoBaseDescriptorJsonTypeTest {

    private final ObjectMapper mapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @Test
    void readsADescriptorClass() throws Exception {
        RepoBaseDescriptor descriptor = mapper.readValue(
                "{\"@class\":\"org.artifactory.descriptor.repo.HttpRepoDescriptor\",\"key\":\"remote\"}",
                RepoBaseDescriptor.class);

        assertThat(descriptor).isInstanceOf(HttpRepoDescriptor.class);
        assertThat(descriptor.getKey()).isEqualTo("remote");
    }

    @Test
    void refusesAnyOtherClass() {
        assertThatThrownBy(() -> mapper.readValue("{\"@class\":\"java.util.concurrent.atomic.AtomicBoolean\"}",
                RepoBaseDescriptor.class))
                .isInstanceOf(InvalidTypeIdException.class);
    }

    @Test
    void everyTypeIdIsTheClassName() {
        JsonSubTypes subTypes = RepoBaseDescriptor.class.getAnnotation(JsonSubTypes.class);

        assertThat(subTypes.value()).hasSize(8);
        for (JsonSubTypes.Type type : subTypes.value()) {
            assertThat(type.name()).isEqualTo(type.value().getName());
        }
    }
}
