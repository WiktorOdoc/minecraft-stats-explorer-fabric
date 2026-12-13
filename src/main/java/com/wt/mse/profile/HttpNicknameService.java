package com.wt.mse.profile;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;

/** Asks Mojang's session server for a player's name. */
public class HttpNicknameService implements NicknameService
{
    private static final Logger LOGGER = LoggerFactory.getLogger("stats-explorer");
    private static final String PROFILE_URL = "https://sessionserver.mojang.com/session/minecraft/profile/";

    private final HttpClient client;

    public HttpNicknameService()
    {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
    }

    public HttpNicknameService(HttpClient client)
    {
        this.client = client;
    }

    @Override
    public Result lookup(UUID uuid)
    {
        String compactUuid = uuid.toString().replace("-", "");
        HttpRequest request = HttpRequest.newBuilder(URI.create(PROFILE_URL + compactUuid))
                .GET()
                .timeout(Duration.ofSeconds(5))
                .build();

        try
        {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            int statusCode = response.statusCode();

            if(statusCode == 429)
            {
                return new Failed(true);
            }
            if(statusCode == 404 || statusCode == 204)
            {
                return new NotFound();
            }
            if(statusCode != 200)
            {
                return new Failed(false);
            }

            return parseName(response.body());
        }
        catch(InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return new Failed(false);
        }
        catch(IOException e)
        {
            LOGGER.debug("Mojang API request for {} failed", uuid, e);
            return new Failed(false);
        }
    }

    static Result parseName(String responseBody)
    {
        if(responseBody == null || responseBody.isBlank())
        {
            return new NotFound();
        }

        try
        {
            JsonElement root = JsonParser.parseString(responseBody);
            if(root instanceof JsonObject object && object.get("name") instanceof JsonElement name && name.isJsonPrimitive())
            {
                return new Found(name.getAsString());
            }
            // A 200 response that is not a profile (an error page from a proxy, ...) says nothing about the player.
            return new Failed(false);
        }
        catch(JsonParseException e)
        {
            return new Failed(false);
        }
    }
}
