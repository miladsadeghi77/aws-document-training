package com.miladsadeghi.awsdocument.infrastracture.sqs.consumer;

import com.miladsadeghi.awsdocument.common.logging.CorrelationContext;
import com.miladsadeghi.awsdocument.domain.model.DocumentUploadedEvent;
import com.miladsadeghi.awsdocument.domain.service.DocumentProcessor;
import io.awspring.cloud.sqs.annotation.SnsNotificationMessage;
import io.awspring.cloud.sqs.annotation.SqsListener;
import io.awspring.cloud.sqs.annotation.SqsListenerAcknowledgementMode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

@Service
@Slf4j
@RequiredArgsConstructor
public class DocumentProcessingConsumer {

  private final DocumentProcessor documentProcessor;

  @SqsListener(queueNames = "${aws.sqs.queue-name}",
      acknowledgementMode = SqsListenerAcknowledgementMode.ON_SUCCESS)
  public void listen(@SnsNotificationMessage DocumentUploadedEvent event) {
    String correlationId = event.correlationId() != null
        ? event.correlationId()
        : "sqs-" + event.documentKey();
    MDC.put(CorrelationContext.MDC_KEY, correlationId);
    try {
      log.info("Processing message — documentKey: {}", event.documentKey());
      documentProcessor.process(event);
      log.info("Message processed — documentKey: {}", event.documentKey());
    } catch (Exception e) {
      log.error("Failed to process message — documentKey: {}, error: {}",
          event.documentKey(), e.getMessage());
      // Rethrow so acknowledgement mode ON_SUCCESS leaves the message for retry / DLQ
      throw e;
    } finally {
      MDC.remove(CorrelationContext.MDC_KEY);
    }
  }
}
