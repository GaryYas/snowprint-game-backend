package com.snowprint.game.common;

import java.util.UUID;
import java.util.regex.Pattern;

/** Input validation for identifiers taken from URLs and headers. */
public final class Ids {

    private static final Pattern PLAYER_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9_.:-]{1,100}");

    private Ids() {
    }

    public static String playerId(String playerId) {
        if (playerId == null || !PLAYER_ID.matcher(playerId).matches()) {
            throw ApiException.badRequest("INVALID_PLAYER_ID", "playerId must be 1-64 characters of [A-Za-z0-9_-]");
        }
        return playerId;
    }

    public static UUID battleId(String battleId) {
        try {
            return UUID.fromString(battleId);
        } catch (IllegalArgumentException e) {
            throw ApiException.notFound("BATTLE_NOT_FOUND", "battle not found");
        }
    }

    /** Optional header: {@code null} means "no idempotency requested". */
    public static String idempotencyKey(String key) {
        if (key == null) {
            return null;
        }
        if (!IDEMPOTENCY_KEY.matcher(key).matches()) {
            throw ApiException.badRequest("INVALID_IDEMPOTENCY_KEY", "Idempotency-Key must be 1-100 characters of [A-Za-z0-9_.:-]");
        }
        return key;
    }
}
