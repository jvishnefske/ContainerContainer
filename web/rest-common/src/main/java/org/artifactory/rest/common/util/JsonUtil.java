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

package org.artifactory.rest.common.util;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ser.impl.SimpleBeanPropertyFilter;
import com.fasterxml.jackson.databind.ser.impl.SimpleFilterProvider;
import org.artifactory.rest.common.model.RestModel;
import org.artifactory.rest.common.model.RestSpecialFields;
import org.artifactory.rest.common.service.IgnoreSpecialFields;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.HashSet;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * @author Chen Keinan
 */
public class JsonUtil {
    private static final Logger log = LoggerFactory.getLogger(JsonUtil.class);
    private static final ObjectMapper BASE_OBJECT_MAPPER = new ObjectMapper();
    private static final ObjectMapper OBJECT_MAPPER_NO_DEFAULT_MAPPING = createNoDefaultMappingObjectMapper();
    private static final ObjectMapper OBJECT_MAPPER_NO_SPECIAL_EXCLUDED =
            createExcludingObjectMapper(SimpleBeanPropertyFilter.serializeAllExcept(new HashSet<>(0)));

    private static final Map<Class<?>, ObjectMapper> SPECIAL_OBJECT_MAPPERS = new ConcurrentHashMap<>();

    private static ObjectMapper createNoDefaultMappingObjectMapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.setSerializationInclusion(JsonInclude.Include.NON_NULL);
        mapper.deactivateDefaultTyping();
        return mapper;
    }

    private static ObjectMapper createExcludingObjectMapper(SimpleBeanPropertyFilter excludeFieldsFilter) {
        ObjectMapper mapper = new ObjectMapper();
        mapper.setSerializationInclusion(JsonInclude.Include.NON_NULL);
        mapper.setFilters(new SimpleFilterProvider().addFilter("exclude fields", excludeFieldsFilter));
        return mapper;
    }

    private static <T extends RestModel> ObjectMapper getObjectMapper(Class<T> restModelClass) {
        return SPECIAL_OBJECT_MAPPERS.computeIfAbsent(restModelClass, JsonUtil::createSpecialFieldsObjectMapper);
    }

    private static ObjectMapper createSpecialFieldsObjectMapper(Class<?> restModelClass) {
        IgnoreSpecialFields ignoreSpecialFields = restModelClass.getAnnotation(IgnoreSpecialFields.class);
        if (ignoreSpecialFields == null) {
            throw new IllegalStateException(restModelClass.getName() + " is not annotated with @IgnoreSpecialFields");
        }
        return createExcludingObjectMapper(SimpleBeanPropertyFilter.serializeAllExcept(ignoreSpecialFields.value()));
    }

    /**
     * json to String exclude null data
     *
     * @param model - model data to String
     * @return - model data with json format
     */
    public static String jsonToString(RestModel model) {
        String jasonString = null;
        try {
            jasonString = OBJECT_MAPPER_NO_DEFAULT_MAPPING.writeValueAsString(model);
        } catch (IOException e) {
            // TODO: [by fsi] Why ignoring this?
            log.error("JSON write of " + model.getClass() + " due to: " + e.getMessage(), e);
        }
        return jasonString;
    }

    /**
     * jsonToString exclude null data end edit fields
     *
     * @param model - model data to String
     * @return - model data with json format
     */
    public static String jsonToStringIgnoreSpecialFields(RestModel model) {
        if (model instanceof RestSpecialFields) {
            if (!((RestSpecialFields) model).ignoreSpecialFields()) {
                try {
                    return OBJECT_MAPPER_NO_SPECIAL_EXCLUDED.writeValueAsString(model);
                } catch (IOException e) {
                    // TODO: [by fsi] Why ignoring this?
                    log.error("JSON write of " + model.getClass() + " due to: " + e.getMessage(), e);
                    return null;
                }
            }
        }
        try {
            return getObjectMapper(model.getClass()).writeValueAsString(model);
        } catch (IOException e) {
            // TODO: [by fsi] Why ignoring this?
            log.error("JSON write of " + model.getClass() + " due to: " + e.getMessage(), e);
            return null;
        }
    }

    public static <T extends RestModel> T mapDataToModel(String data, Class<T> valueType) throws IOException {
        return BASE_OBJECT_MAPPER.readValue(data, valueType);
    }
}
