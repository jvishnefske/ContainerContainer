package org.artifactory.dapr.jobs;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/** S12.1: Quartz cron expressions translate to the six-field cron Dapr's scheduler accepts, or to nothing. */
class QuartzCronTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            // Artifactory's default GC cron: a bare "/4" starts at 0
            "0 0 /4 * * ?         | 0 0 0/4 * * *",
            "0 0 2 ? * *          | 0 0 2 * * *",
            "0 15 10 ? * MON-FRI  | 0 15 10 * * MON-FRI",
            "0 0 4 ? * sun        | 0 0 4 * * SUN",
            "0 0 4 ? * 1          | 0 0 4 * * 0",
            "0 0 4 ? * 2-6        | 0 0 4 * * 1-5",
            "0 0 4 ? * 1,7        | 0 0 4 * * 0,6",
            "0 0 4 ? * 2/2        | 0 0 4 * * 1/2",
            "0 0 4 ? * /2         | 0 0 4 * * 0/2",
            "0 0 4 ? * 2-6/2      | 0 0 4 * * 1-5/2",
            "0 0 4 ? * */2        | 0 0 4 * * */2",
            "0 0 12 1 JAN,JUL ?   | 0 0 12 1 JAN,JUL *",
            "0 0 12 1 * ? *       | 0 0 12 1 * *",
            "0 0 12 1 * ? ?       | 0 0 12 1 * *",
            "0 0/30 8-18 * * ?    | 0 0/30 8-18 * * *",
            "'  0 0 3 * * ?  '    | 0 0 3 * * *",
    })
    void translates(String quartz, String dapr) {
        assertThat(QuartzCron.toDapr(quartz)).contains(dapr);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "0 0 4 L * ?",          // last day of month
            "0 0 4 15W * ?",        // nearest weekday
            "0 0 4 LW * ?",
            "0 0 4 ? * 6L",         // last Friday
            "0 0 4 ? * L",
            "0 0 4 ? * 2#1",        // first Monday
            "0 0 4 * * ? 2030",     // a year
            "0 0 4 * *",            // five fields
            "0 0 4 * * ? * extra",
            "0 0 4 ? * 0",          // Quartz days of week are 1-7
            "0 0 4 ? * 8",
    })
    void refusesWhatDaprCannotExpress(String quartz) {
        assertThat(QuartzCron.toDapr(quartz)).isEmpty();
    }
}
