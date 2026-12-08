package com.miladsadeghi.awsdocument.infrastracture.sns.publisher;

import io.awspring.cloud.sns.core.SnsTemplate;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Slf4j
@Service
public class SnsMessagePublisher {

  private final SnsTemplate snsTemplate;
  private final String topicArn;

  public SnsMessagePublisher(SnsTemplate snsTemplate,
      @Value("${aws.sns.topic-arn}") String topicArn) {
    this.snsTemplate = snsTemplate;
    this.topicArn = topicArn;
  }

  public void publishRawMessage(String payload) {
    // String payload is sent as-is (not JSON-wrapped) via StringMessageConverter
    snsTemplate.sendNotification(topicArn, payload, "DocumentUploaded");
    log.info("Raw message published to SNS — topic: {}", topicArn);
  }
}
