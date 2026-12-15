package com.miladsadeghi.awsdocument.infrastracture.cache;

import com.miladsadeghi.awsdocument.domain.model.DocumentMetadata;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import java.time.Duration;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@Component
@Slf4j
public class MetadataCache {

  private final Duration ttl;
  private final StringRedisTemplate redisTemplate;
  private final ObjectMapper objectMapper;

  public MetadataCache(StringRedisTemplate redisTemplate,
      ObjectMapper objectMapper,
      @Value("${cache.metadata-ttl-minutes:5}") long ttl) {
    this.redisTemplate = redisTemplate;
    this.objectMapper = objectMapper;
    this.ttl = Duration.ofMinutes(ttl);
  }

  @CircuitBreaker(name = "redis", fallbackMethod = "readFallback")
  public Optional<DocumentMetadata> read(String cacheKey) {
    try {
      String cached = redisTemplate.opsForValue().get(cacheKey);
      if (cached == null) {
        return Optional.empty();
      }
      return Optional.of(objectMapper.readValue(cached, DocumentMetadata.class));
    } catch (JacksonException e) {
      return readFallback(cacheKey, e);
    }
  }

  @CircuitBreaker(name = "redis", fallbackMethod = "writeFallback")
  public void write(String cacheKey, DocumentMetadata metadata) {
    try {
      redisTemplate.opsForValue().set(cacheKey, objectMapper.writeValueAsString(metadata), ttl);
    } catch (JacksonException e) {
      writeFallback(cacheKey, metadata, e);
    }
  }

  private Optional<DocumentMetadata> readFallback(String cacheKey, Throwable t) {
    if (t instanceof CallNotPermittedException) {
      log.debug("Circuit open, skipping cache — key: {}", cacheKey);
    } else {
      log.warn("Cache read failed — key: {}, reason: {}", cacheKey, t.getMessage());
    }
    return Optional.empty();
  }

  private void writeFallback(String cacheKey, DocumentMetadata metadata, Throwable t) {
    if (t instanceof CallNotPermittedException) {
      log.debug("Circuit open, skipping cache — key: {}", cacheKey);
    } else {
      log.warn("Cache write failed — key: {}, reason: {}", cacheKey, t.getMessage());
    }
  }
}
