/*
 * Artifactory is a binaries repository manager.
 * Copyright (C) 2019 JFrog Ltd.
 * Modifications copyright (C) 2026 the fork authors.
 *
 * Artifactory is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.artifactory.addon.plugin.wasm;

import com.fasterxml.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;

/**
 * An immutable JSON value, kept as its compact text. The manifest {@code config} and plugin {@code state} are held
 * this way, so no mutable Jackson tree is ever shared between calls or threads; the envelope embeds the text as is.
 *
 * @param json compact JSON text of one value (object, array, string, number, boolean or {@code null})
 */
public record JsonText(String json) {

    /** The JSON {@code null} value. */
    public static final JsonText NULL = new JsonText("null");

    public JsonText {
        Objects.requireNonNull(json, "json");
    }

    /**
     * @return the compact text of {@code node}; {@link #NULL} for a missing node
     * @throws IllegalArgumentException if {@code node} holds a number that is not finite. JSON has no text for
     *                                  infinity or NaN: Jackson would write the string {@code "Infinity"}, so a number
     *                                  that overflowed a double (such as {@code 1e999}) would come back as a string.
     *                                  Also thrown if a string or field name holds an unpaired surrogate (such as
     *                                  the escape {@code \\ud800}): it has no UTF-8 encoding, so the envelope could
     *                                  not be written.
     */
    public static JsonText of(JsonNode node) {
        if (node == null || node.isMissingNode()) {
            return NULL;
        }
        requireEncodable(node);
        return new JsonText(node.toString());
    }

    /** Walks the tree without recursion, so its depth cannot overflow the stack. */
    private static void requireEncodable(JsonNode root) {
        Deque<JsonNode> pending = new ArrayDeque<>();
        pending.push(root);
        while (!pending.isEmpty()) {
            JsonNode node = pending.pop();
            if (node.isFloatingPointNumber() && !Double.isFinite(node.doubleValue())) {
                throw new IllegalArgumentException("number " + node.doubleValue() + " has no JSON text (a number "
                        + "must be finite, within the range of a double)");
            }
            if (node.isTextual() && hasUnpairedSurrogate(node.textValue())) {
                throw new IllegalArgumentException("string holds an unpaired surrogate, which has no UTF-8 encoding");
            }
            if (node.isObject()) {
                for (String name : (Iterable<String>) node::fieldNames) {
                    if (hasUnpairedSurrogate(name)) {
                        throw new IllegalArgumentException(
                                "field name holds an unpaired surrogate, which has no UTF-8 encoding");
                    }
                }
            }
            if (node.isContainerNode()) {
                node.forEach(pending::push);
            }
        }
    }

    private static boolean hasUnpairedSurrogate(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c) && i + 1 < text.length() && Character.isLowSurrogate(text.charAt(i + 1))) {
                i++;
            } else if (Character.isSurrogate(c)) {
                return true;
            }
        }
        return false;
    }

    /** @return the size of the UTF-8 encoding, the measure of the state cap */
    public int utf8Length() {
        return json.getBytes(StandardCharsets.UTF_8).length;
    }
}
