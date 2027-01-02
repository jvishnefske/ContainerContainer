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

package org.artifactory.ui.rest.model.admin.security.ldap;

import org.artifactory.descriptor.security.ldap.group.LdapGroupSetting;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests {@link LdapGroupModel} equality and its special-fields JSON serialization.
 */
class LdapGroupModelTest {

    private static LdapGroupSetting setting(String name) {
        LdapGroupSetting setting = new LdapGroupSetting();
        setting.setName(name);
        setting.setGroupBaseDn("ou=groups");
        setting.setFilter("(objectClass=group)");
        return setting;
    }

    @Test
    void equalsTheDescriptorOfTheSameName() {
        LdapGroupModel model = new LdapGroupModel(setting("devs"), false);
        assertEquals(model, setting("devs"));
        assertNotEquals(model, setting("ops"));
        assertEquals(setting("devs").getName().hashCode(), model.hashCode());
    }

    @Test
    void doesNotEqualAnotherModelInstance() {
        LdapGroupModel model = new LdapGroupModel(setting("devs"), false);
        assertNotEquals(model, new LdapGroupModel(setting("devs"), false));
    }

    @Test
    void viewModeHidesTheSpecialFields() {
        String json = new LdapGroupModel(setting("devs"), true).toString();
        assertTrue(json.contains("\"name\":\"devs\""), json);
        assertFalse(json.contains("groupBaseDn"), json);
        assertFalse(json.contains("filter"), json);
    }

    @Test
    void editModeKeepsTheSpecialFields() {
        String json = new LdapGroupModel(setting("devs"), false).toString();
        assertTrue(json.contains("\"groupBaseDn\":\"ou=groups\""), json);
        assertTrue(json.contains("\"filter\":\"(objectClass=group)\""), json);
    }
}
