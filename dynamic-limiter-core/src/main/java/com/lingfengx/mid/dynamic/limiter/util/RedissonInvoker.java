package com.lingfengx.mid.dynamic.limiter.util;

import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Redisson 执行器，替代 JedisInvoker
 */
@Slf4j
public class RedissonInvoker {

    private static final Map<String, String> SCRIPT_CONTENT_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, String> SCRIPT_SHA_ALIAS = new ConcurrentHashMap<>();

    private final RedissonClient redissonClient;

    public RedissonInvoker(RedissonClient redissonClient) {
        this.redissonClient = redissonClient;
    }

    public RedissonClient getClient() {
        return redissonClient;
    }

    /**
     * 执行 Lua 脚本
     *
     * @param scriptSha 脚本 SHA
     * @param keys      键列表
     * @param args      参数列表
     * @return 执行结果
     */
    public Object evalSha(String scriptSha, List<Object> keys, Object... args) {
        String realSha = SCRIPT_SHA_ALIAS.getOrDefault(scriptSha, scriptSha);
        try {
            RScript script = redissonClient.getScript(StringCodec.INSTANCE);
            return script.evalSha(RScript.Mode.READ_WRITE, realSha, RScript.ReturnType.VALUE, keys, args);
        } catch (Exception e) {
            log.warn("evalSha error, fallback to eval. sha:{} realSha:{} err:{}",
                    scriptSha, realSha, e.getMessage());
            String scriptContent = SCRIPT_CONTENT_CACHE.get(realSha);
            if (scriptContent == null) {
                scriptContent = SCRIPT_CONTENT_CACHE.get(scriptSha);
            }
            if (scriptContent == null) {
                log.error("evalSha fallback failed, script content not found. sha:{} realSha:{}",
                        scriptSha, realSha, e);
                throw new RuntimeException(e);
            }

            RScript script = redissonClient.getScript(StringCodec.INSTANCE);
            try {
                Object evalResult = script.eval(RScript.Mode.READ_WRITE, scriptContent, RScript.ReturnType.VALUE, keys, args);
                String newSha = script.scriptLoad(scriptContent);
                SCRIPT_CONTENT_CACHE.put(newSha, scriptContent);
                SCRIPT_SHA_ALIAS.put(scriptSha, newSha);
                SCRIPT_SHA_ALIAS.put(realSha, newSha);
                try {
                    return script.evalSha(RScript.Mode.READ_WRITE, newSha, RScript.ReturnType.VALUE, keys, args);
                } catch (Exception retryEx) {
                    log.warn("evalSha retry after scriptLoad failed, use eval result instead. newSha:{} err:{}",
                            newSha, retryEx.getMessage());
                    return evalResult;
                }
            } catch (Exception fallbackEx) {
                log.error("evalSha fallback error: {} {}", fallbackEx.getMessage(), ExceptionUtil.getMessage(fallbackEx, 10));
                throw new RuntimeException(fallbackEx);
            }
        }
    }

    /**
     * 加载 Lua 脚本
     *
     * @param path 脚本路径
     * @return 脚本 SHA
     */
    public String loadScript(String path) {
        try {
            ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
            URL url = classLoader.getResource(path);
            if (url != null) {
                try (InputStream inputStream = url.openStream()) {
                    byte[] buffer = new byte[1024];
                    int read;
                    StringBuilder builder = new StringBuilder();
                    while ((read = inputStream.read(buffer)) > 0) {
                        builder.append(new String(buffer, 0, read, StandardCharsets.UTF_8));
                    }
                    RScript script = redissonClient.getScript(StringCodec.INSTANCE);
                    String scriptContent = builder.toString();
                    String sha = script.scriptLoad(scriptContent);
                    SCRIPT_CONTENT_CACHE.put(sha, scriptContent);
                    SCRIPT_SHA_ALIAS.put(sha, sha);
                    return sha;
                }
            }
        } catch (Exception e) {
            log.error("loadScript error: {} {}", e.getMessage(), ExceptionUtil.getMessage(e, 10));
        }
        return null;
    }
}
