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

package org.artifactory.ui.rest.service.artifacts.search.packagesearch.strategy;

import org.artifactory.aql.model.AqlComparatorEnum;
import org.artifactory.aql.model.AqlDomainEnum;
import org.artifactory.aql.model.AqlPhysicalFieldEnum;
import org.artifactory.ui.rest.model.artifacts.search.packagesearch.search.AqlUISearchModel;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * Tests equals/hashCode of the package search strategies and search model.
 */
class AqlUISearchStrategyEqualityTest {

    private static final AqlDomainEnum[] ITEMS = {AqlDomainEnum.items};

    private static AqlUIFieldSearchStrategy fieldStrategy(String value) {
        return new AqlUIFieldSearchStrategy(AqlPhysicalFieldEnum.itemName, ITEMS)
                .values(value)
                .comparator(AqlComparatorEnum.matches);
    }

    private static AqlUIPropertySearchStrategy propertyStrategy(String value) {
        return new AqlUIPropertySearchStrategy("npm.name", ITEMS)
                .values(value)
                .comparator(AqlComparatorEnum.equals);
    }

    @Test
    void fieldStrategiesWithTheSameCriteriaAreEqual() {
        assertEquals(fieldStrategy("a*"), fieldStrategy("a*"));
        assertEquals(fieldStrategy("a*").hashCode(), fieldStrategy("a*").hashCode());
        assertNotEquals(fieldStrategy("a*"), fieldStrategy("b*"));
    }

    @Test
    void fieldStrategyIsNotEqualToAnotherStrategyType() {
        // used to throw ClassCastException
        AqlUISearchStrategy other = propertyStrategy("a*");
        assertNotEquals(fieldStrategy("a*"), other);
    }

    @Test
    void propertyStrategiesWithTheSameCriteriaAreEqual() {
        assertEquals(propertyStrategy("x"), propertyStrategy("x"));
        assertEquals(propertyStrategy("x").hashCode(), propertyStrategy("x").hashCode());
        assertNotEquals(propertyStrategy("x"), propertyStrategy("y"));
    }

    @Test
    void searchModelsWithTheSameContentAreEqual() {
        AqlComparatorEnum[] comparators = {AqlComparatorEnum.equals, AqlComparatorEnum.matches};
        AqlUISearchModel first = new AqlUISearchModel("npmName", "Name", "npmName", "Npm Name", true, comparators);
        AqlUISearchModel second = new AqlUISearchModel("npmName", "Name", "npmName", "Npm Name", true,
                comparators.clone());
        assertEquals(first, second);
        assertEquals(first.hashCode(), second.hashCode());
        assertNotEquals(first, new AqlUISearchModel("npmVersion", "Version", "npmVersion", "Npm Version", true,
                comparators));
    }
}
