package com.miladsadeghi.awsdocument.infrastracture;

import com.miladsadeghi.awsdocument.domain.model.ProcessingStep;
import com.miladsadeghi.awsdocument.infrastracture.dynamodb.ProcessingStepEntity;
import java.util.ArrayList;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbEnhancedClient;
import software.amazon.awssdk.enhanced.dynamodb.DynamoDbTable;
import software.amazon.awssdk.enhanced.dynamodb.Expression;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.enhanced.dynamodb.model.PutItemEnhancedRequest;
import software.amazon.awssdk.enhanced.dynamodb.model.QueryConditional;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;

@Repository
@Slf4j
public class ProcessingStepRepository {

  private final DynamoDbTable<ProcessingStepEntity> table;

  public ProcessingStepRepository(DynamoDbEnhancedClient enhancedClient,
      @Value("${aws.dynamodb.table-name}") String tableName) {
    this.table = enhancedClient.table(tableName, TableSchema.fromBean(ProcessingStepEntity.class));
  }

  /** Returns true if saved, false if this step already existed. */
  public boolean saveIfNotExists(ProcessingStep step) {
    ProcessingStepEntity entity = toEntity(step);
    PutItemEnhancedRequest<ProcessingStepEntity> request = PutItemEnhancedRequest.builder(
            ProcessingStepEntity.class)
        .item(entity)
        .conditionExpression(Expression.builder()
            .expression("attribute_not_exists(documentKey)")
            .build())
        .build();

    try {
      table.putItem(request);
      return true;
    } catch (ConditionalCheckFailedException e) {
      log.info("Step already exists — key: {}, step: {}", step.documentKey(), step.step());
      return false;
    }
  }

  public List<ProcessingStep> findByDocumentKey(String documentKey) {
    List<ProcessingStep> steps = new ArrayList<>();
    table.query(QueryConditional.keyEqualTo(
            Key.builder().partitionValue(documentKey).build()))
        .items()
        .forEach(entity -> steps.add(toDomain(entity)));
    return steps;
  }

  private ProcessingStepEntity toEntity(ProcessingStep step) {
    return new ProcessingStepEntity(
        step.documentKey(),
        step.step(),
        step.status(),
        step.updatedAt());
  }

  private ProcessingStep toDomain(ProcessingStepEntity entity) {
    return new ProcessingStep(
        entity.getDocumentKey(),
        entity.getStep(),
        entity.getStatus(),
        entity.getUpdatedAt());
  }
}
