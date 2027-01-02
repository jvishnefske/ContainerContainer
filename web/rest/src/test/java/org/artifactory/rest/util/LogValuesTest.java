package org.artifactory.rest.util;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LogValuesTest {

    @Test
    void lineBreaksAndTabsCantStartAForgedEntry() {
        assertThat(LogValues.oneLine("repo\r\n2027-01-01 INFO [admin] forged\tentry"))
                .isEqualTo("repo__2027-01-01 INFO [admin] forged_entry");
    }

    @Test
    void ordinaryValuesAndNullPassUnchanged() {
        assertThat(LogValues.oneLine("https://peer.example/artifactory/libs-local")).isEqualTo(
                "https://peer.example/artifactory/libs-local");
        assertThat(LogValues.oneLine(null)).isNull();
    }
}
