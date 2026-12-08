package com.miladsadeghi.awsdocument.infrastracture.dynamodb;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbPartitionKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSortKey;

@Data
@NoArgsConstructor
@AllArgsConstructor
@DynamoDbBean
public class ProcessingStepEntity {

  private String documentKey;
  private String step;
  private String status;
  private String updatedAt;

  @DynamoDbPartitionKey
  public String getDocumentKey() {
    return documentKey;
  }

  @DynamoDbSortKey
  public String getStep() {
    return step;
  }
}
