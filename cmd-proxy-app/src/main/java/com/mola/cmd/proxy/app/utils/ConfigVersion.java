package com.mola.cmd.proxy.app.utils;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.serializer.SerializerFeature;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/** Opaque version of a saved snapshot. The key stays on the owning process. */
public final class ConfigVersion {
    private static final byte[] KEY = new byte[32];

    static {
        new SecureRandom().nextBytes(KEY);
    }

    private ConfigVersion() { }

    public static String of(Object snapshot) {
        String json = JSON.toJSONString(snapshot, SerializerFeature.MapSortField,
                SerializerFeature.WriteMapNullValue);
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(KEY, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                    mac.doFinal(json.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot calculate configuration version", e);
        }
    }

    public static void require(String expected, String current) {
        if (!current.equals(expected)) throw new Conflict();
    }

    public static final class Conflict extends RuntimeException {
        public Conflict() {
            super("配置版本已变化，请重新加载最新配置后再提交");
        }
    }
}
