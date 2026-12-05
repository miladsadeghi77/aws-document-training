package com.miladsadeghi.awsdocument.infrastracture.cache;

import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Component
@Slf4j
public class CircuitBreakerLogger {
  public CircuitBreakerLogger(CircuitBreakerRegistry registry) {
    registry.circuitBreaker("redis").getEventPublisher()
        .onStateTransition(e -> log.warn("Circuit breaker '{}': {}",
            e.getCircuitBreakerName(), e.getStateTransition()));
  }
}