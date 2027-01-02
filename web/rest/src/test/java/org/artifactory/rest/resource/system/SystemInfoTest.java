/*
 *
 * Artifactory is a binaries repository manager.
 * Copyright (C) 2018 JFrog Ltd.
 *
 * Artifactory is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 * Artifactory is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with Artifactory.  If not, see <http://www.gnu.org/licenses/>.
 *
 */

package org.artifactory.rest.resource.system;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Tests {@link SystemInfo} CPU load rounding.
 */
class SystemInfoTest {

    @Test
    void cpuLoadsAreFlooredToThreeDecimalsOfTheirDecimalValue() {
        SystemInfo info = new SystemInfo();
        // 0.3 is 0.29999999999999998889... in binary; new BigDecimal(double) used to floor it to 0.299
        info.setProcessCpuLoad(0.3);
        info.setSystemCpuLoad(0.1239);
        assertEquals(0.3, info.getProcessCpuLoad());
        assertEquals(0.123, info.getSystemCpuLoad());
    }
}
