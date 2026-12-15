/*
 * Copyright (C) 2026 the fork authors.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.artifactory.fuzz;

import com.code_intelligence.jazzer.api.FuzzedDataProvider;
import com.code_intelligence.jazzer.junit.FuzzTest;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.artifactory.addon.plugin.groovy.ExecutionHook;
import org.artifactory.addon.plugin.groovy.RealmResult;
import org.artifactory.addon.plugin.wasm.AbiCodec;
import org.artifactory.addon.plugin.wasm.Effect;
import org.artifactory.addon.plugin.wasm.GuestResult;
import org.artifactory.addon.plugin.wasm.Hook;
import org.artifactory.addon.plugin.wasm.JsonText;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ABI v1 of the WASM plugin host ({@code plugins/wasm-abi/abi-v1.schema.json}). A module's stdout is untrusted input
 * to {@link AbiCodec#reply}, and the envelope written to a module must always be one strict JSON object.
 */
class AbiCodecFuzzTest {

    /** Reads a reply the way any JSON consumer would, to check what {@link AbiCodec} accepted. */
    private static final ObjectMapper LENIENT = new ObjectMapper();
    /** One JSON value, no duplicate keys, nothing after it: what a module must be able to read. */
    private static final ObjectMapper STRICT = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    /**
     * Oracles: {@code reply} never throws; a reply it accepts is a JSON object whose {@code abi} is exactly 1, with
     * exactly one of {@code result} and {@code effects}; an accepted execution result only carries allowed response
     * headers with clean values, a safe canonical Content-Type and {@code X-Content-Type-Options: nosniff}.
     */
    @FuzzTest
    void reply(byte[] data) throws IOException {
        if (data.length == 0) {
            return;
        }
        Hook hook = Hook.values()[(data[0] & 0xff) % Hook.values().length];
        byte[] stdout = Arrays.copyOfRange(data, 1, data.length);

        AbiCodec.Reply reply = AbiCodec.reply(stdout, hook);
        assertNotNull(reply);
        if (reply instanceof AbiCodec.Malformed malformed) {
            assertNotNull(malformed.reason());
            return;
        }

        JsonNode root = LENIENT.readTree(stdout);
        assertTrue(root.isObject(), "accepted reply is not an object");
        JsonNode abi = root.get("abi");
        assertTrue(abi != null && abi.isIntegralNumber() && BigInteger.ONE.equals(abi.bigIntegerValue()),
                () -> "accepted reply with abi " + abi);
        assertNotEquals(root.has("result"), root.has("effects"));
        Optional<JsonText> state = switch (reply) {
            case AbiCodec.Final done -> {
                checkResult(done.result(), hook);
                yield done.state();
            }
            case AbiCodec.Ask ask -> {
                assertFalse(ask.effects().isEmpty());
                assertTrue(ask.effects().size() <= AbiCodec.MAX_EFFECTS);
                ask.effects().forEach(AbiCodecFuzzTest::checkEffect);
                yield ask.state();
            }
            case AbiCodec.Malformed malformed -> throw new AssertionError(malformed);
        };
        assertEquals(root.has("state"), state.isPresent());
        if (state.isPresent()) {
            assertEquals(root.get("state"), STRICT.readTree(state.get().json()), "state does not round-trip");
        }
    }

    private static void checkResult(GuestResult result, Hook hook) {
        if (hook.isRealm()) {
            RealmResult realm = assertInstanceOf(GuestResult.Realm.class, result).result();
            if (realm instanceof RealmResult.Authenticated authenticated) {
                assertFalse(authenticated.username().isEmpty());
                assertTrue(authenticated.groups().size() <= AbiCodec.MAX_GROUPS);
            }
            return;
        }
        ExecutionHook.Response response = assertInstanceOf(GuestResult.Execution.class, result).response();
        assertTrue(response.status() >= 100 && response.status() <= 599);
        Map<String, List<String>> headers = response.headers();
        assertEquals(List.of("nosniff"), headers.get("x-content-type-options"));
        headers.forEach((name, values) -> {
            assertTrue(name.equals("x-content-type-options") || AbiCodec.ALLOWED_RESPONSE_HEADERS.contains(name)
                    || (name.startsWith(AbiCodec.PLUGIN_HEADER_PREFIX)
                    && name.length() > AbiCodec.PLUGIN_HEADER_PREFIX.length()), () -> "header " + name);
            assertTrue(name.chars().allMatch(c -> c > 0x20 && c < 0x7f && c != ':' && (c < 'A' || c > 'Z')),
                    () -> "header name " + name);
            for (String value : values) {
                assertTrue(value.chars().noneMatch(c -> (c < 0x20 && c != '\t') || c == 0x7f),
                        () -> "header " + name + " value " + value);
            }
        });
        List<String> contentType = headers.get("content-type");
        if (contentType != null) {
            assertEquals(1, contentType.size());
            String value = contentType.get(0);
            String type = value.contains(";") ? value.substring(0, value.indexOf(';')) : value;
            assertTrue(AbiCodec.SAFE_CONTENT_TYPES.contains(type), () -> "content-type " + value);
            assertTrue(value.equals(type) || value.matches("[^;]+; charset=[a-z0-9._-]{1,40}"),
                    () -> "content-type " + value);
        }
    }

    private static void checkEffect(Effect effect) {
        switch (effect) {
            case Effect.HttpGet get -> assertNotNull(get.url());
            case Effect.MintAccessToken mint -> assertNotNull(mint.notAfter());
        }
    }

    /**
     * Oracle: whatever strings and JSON values the host puts in an envelope, the bytes are one strict JSON object
     * that gives back exactly those values.
     */
    @FuzzTest
    void envelope(FuzzedDataProvider data) throws IOException {
        Hook hook = data.pickValue(Hook.values());
        String realm = wellFormed(data.consumeString(64));
        String user = wellFormed(data.consumeString(128));
        String secret = wellFormed(data.consumeString(128));
        JsonNode request = hook == Hook.REALM_BEARER ? AbiCodec.realmBearer(realm, user)
                : AbiCodec.realmAuthenticate(realm, user, secret);
        JsonText config = jsonText(data.consumeString(256));
        Optional<JsonText> state = data.consumeBoolean() ? Optional.of(jsonText(data.consumeString(256)))
                : Optional.empty();
        long now = data.consumeLong();
        int step = data.consumeInt();

        byte[] bytes = AbiCodec.envelope(hook, request, config, state, now, step, List.of());

        JsonNode envelope = STRICT.readTree(bytes);
        assertTrue(envelope.isObject());
        assertEquals(1, envelope.get("abi").intValue());
        assertEquals(hook.wireName(), envelope.get("hook").textValue());
        assertEquals(request, envelope.get("request"));
        assertEquals(STRICT.readTree(config.json()), envelope.get("config"));
        assertEquals(STRICT.readTree(state.orElse(JsonText.NULL).json()), envelope.get("state"));
        assertEquals(now, envelope.get("now").longValue());
        assertEquals(step, envelope.get("step").intValue());
        assertTrue(envelope.get("effects").isArray() && envelope.get("effects").isEmpty());
    }

    /**
     * The host only ever builds requests from decoded HTTP input (credentials, headers, parameters), which holds no
     * unpaired surrogates; keep the fuzzer's strings in that domain.
     */
    private static String wellFormed(String text) {
        return new String(text.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
    }

    /**
     * A config or state value as the host holds it: parsed JSON kept as {@link JsonText}, else JSON null. The host
     * never holds a number beyond the range of a double (JsonText refuses one, and so the manifest and the reply that
     * carried it are refused), so such input counts as unusable here too.
     */
    private static JsonText jsonText(String text) {
        try {
            return JsonText.of(STRICT.readTree(wellFormed(text)));
        } catch (IOException | IllegalArgumentException e) {
            return JsonText.NULL;
        }
    }
}
