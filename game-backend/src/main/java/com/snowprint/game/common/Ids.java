package com.snowprint.game.common;

import java.util.UUID;
import java.util.regex.Pattern;

/** Input validation for identifiers taken from URLs and headers. */
public final class Ids {

    private static final Pattern PLAYER_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9_.:-]{1,100}");

    private Ids() {
    }

    /**
     * Checks a player id taken from the URL.
     *
     * @param playerId the raw player id
     * @return the same player id, if it is 1-64 characters of {@code [A-Za-z0-9_-]}
     * @throws ApiException 400 {@code INVALID_PLAYER_ID} otherwise
     */
    public static String validPlayerId(String playerId) {
        if (playerId == null || !PLAYER_ID.matcher(playerId).matches()) {
            throw ApiException.badRequest("INVALID_PLAYER_ID", "playerId must be 1-64 characters of [A-Za-z0-9_-]");
        }
        return playerId;
    }

    /**
     * Parses a battle id taken from the URL.
     *
     * @param battleId the raw battle id
     * @return the battle id as a UUID
     * @throws ApiException 404 {@code BATTLE_NOT_FOUND} if it isn't a UUID (no such battle can exist)
     */
    public static UUID parseBattleId(String battleId) {
        try {
            return UUID.fromString(battleId);
        } catch (IllegalArgumentException e) {
            throw ApiException.notFound("BATTLE_NOT_FOUND", "battle not found");
        }
    }

    /**
     * Checks the optional Idempotency-Key header.
     *
     * @param key the raw header value, or {@code null} if the header wasn't sent
     * @return the same key, or {@code null} if none was sent ("no idempotency requested")
     * @throws ApiException 400 {@code INVALID_IDEMPOTENCY_KEY} if it isn't 1-100 characters of
     *         {@code [A-Za-z0-9_.:-]}
     */
    public static String validIdempotencyKey(String key) {
        if (key == null) {
            return null;
        }
        if (!IDEMPOTENCY_KEY.matcher(key).matches()) {
            throw ApiException.badRequest("INVALID_IDEMPOTENCY_KEY", "Idempotency-Key must be 1-100 characters of [A-Za-z0-9_.:-]");
        }
        return key;
    }
}
