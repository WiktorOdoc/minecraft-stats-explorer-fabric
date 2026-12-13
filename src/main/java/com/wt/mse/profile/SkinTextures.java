package com.wt.mse.profile;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Reads a player's skin from the {@code textures} property of their game profile. The online server gets that property
 * from Mojang at login, and the session server API returns the same one. Its value is base64 JSON:
 * <pre>{"textures":{"SKIN":{"url":"http://textures.minecraft.net/texture/&lt;hash&gt;","metadata":{"model":"slim"}}}}</pre>
 */
public final class SkinTextures
{
    /** The texture server's address for a skin, by its hash. */
    public static final String TEXTURE_URL = "https://textures.minecraft.net/texture/";

    private static final String TEXTURE_HOST = "textures.minecraft.net";
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{16,128}");

    /**
     * @param hash the skin's texture hash, the last part of its URL on textures.minecraft.net. Null when the player
     *             uses a default skin (no SKIN entry in the property).
     * @param slim the skin is for the slim (3-pixel arm) model
     */
    public record Skin(String hash, boolean slim)
    {
        public static final Skin DEFAULT = new Skin(null, false);
    }

    private SkinTextures()
    {
    }

    /**
     * Parses a {@code textures} property value. Empty if it is not a valid property (or its skin is not on Mojang's
     * texture server), so nothing is learned from it; {@link Skin#DEFAULT} if it is valid but has no skin.
     */
    public static Optional<Skin> parse(String base64Value)
    {
        if(base64Value == null || base64Value.isBlank())
        {
            return Optional.empty();
        }

        try
        {
            String json = new String(Base64.getDecoder().decode(base64Value.strip()), StandardCharsets.UTF_8);
            if(!(JsonParser.parseString(json) instanceof JsonObject root) || !(root.get("textures") instanceof JsonObject textures))
            {
                return Optional.empty();
            }
            if(!(textures.get("SKIN") instanceof JsonObject skin))
            {
                return Optional.of(Skin.DEFAULT);
            }

            String hash = hashFromUrl(stringField(skin, "url"));
            if(hash == null)
            {
                return Optional.empty();
            }
            boolean slim = skin.get("metadata") instanceof JsonObject metadata && "slim".equals(stringField(metadata, "model"));
            return Optional.of(new Skin(hash, slim));
        }
        catch(IllegalArgumentException | JsonParseException e)
        {
            return Optional.empty();
        }
    }

    /** The texture hash from a textures.minecraft.net URL, or null for any other URL. */
    static String hashFromUrl(String url)
    {
        if(url == null)
        {
            return null;
        }
        try
        {
            URI uri = new URI(url);
            String path = uri.getPath();
            if(!TEXTURE_HOST.equalsIgnoreCase(uri.getHost()) || path == null || !path.startsWith("/texture/"))
            {
                return null;
            }
            String hash = path.substring("/texture/".length()).toLowerCase();
            return isValidHash(hash) ? hash : null;
        }
        catch(Exception e)
        {
            return null;
        }
    }

    public static boolean isValidHash(String hash)
    {
        return hash != null && HASH.matcher(hash).matches();
    }

    private static String stringField(JsonObject object, String key)
    {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : null;
    }
}
