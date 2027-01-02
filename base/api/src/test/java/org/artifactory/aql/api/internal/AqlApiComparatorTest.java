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

package org.artifactory.aql.api.internal;

import org.artifactory.aql.api.domain.sensitive.AqlApiItem;
import org.artifactory.aql.model.AqlComparatorEnum;
import org.artifactory.aql.model.AqlPhysicalFieldEnum;
import org.joda.time.DateTime;
import org.testng.annotations.Test;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotEquals;

/**
 * Tests {@link AqlApiDynamicFieldsDomains.AqlApiComparator} equality and its "$eq" criteria builders.
 */
@Test
public class AqlApiComparatorTest {

    public void comparatorsOnSameFieldAreEqual() {
        AqlApiDynamicFieldsDomains.AqlApiComparator<AqlApiItem> first = AqlApiItem.name();
        AqlApiDynamicFieldsDomains.AqlApiComparator<AqlApiItem> second = AqlApiItem.name();
        assertEquals(first, second);
        assertEquals(first.hashCode(), second.hashCode());
        assertNotEquals(first, AqlApiItem.repo());
    }

    public void eqBuildersStillBuildEqualsCriteria() {
        AqlBase.CriteriaClause<AqlApiItem> byInt = AqlApiItem.depth().equals(5);
        assertEquals(byInt.getComparator(), AqlComparatorEnum.equals);
        assertEquals(byInt.getFieldEnum(), AqlPhysicalFieldEnum.itemDepth);
        assertEquals(byInt.getValue(), "5");

        AqlBase.CriteriaClause<AqlApiItem> byLong = AqlApiItem.depth().equals(7L);
        assertEquals(byLong.getComparator(), AqlComparatorEnum.equals);
        assertEquals(byLong.getValue(), "7");

        AqlBase.CriteriaClause<AqlApiItem> byDate = AqlApiItem.created().equals(new DateTime(0L));
        assertEquals(byDate.getComparator(), AqlComparatorEnum.equals);

        AqlBase.CriteriaClause<AqlApiItem> byString = AqlApiItem.name().equal("a.jar");
        assertEquals(byString.getComparator(), AqlComparatorEnum.equals);
        assertEquals(byString.getValue(), "a.jar");
    }
}
